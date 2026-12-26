package dev.grabline.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Schema 8 -> 9 (built-in browser): builds a real version 8 database from the exported schema, then lets Room open it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Migration89Test {
    private val schemaDir = File("schemas/dev.grabline.app.data.AppDatabase")

    private fun createVersion8(file: File) {
        val db = json(8)["database"]!!.jsonObject
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        for (entity in db["entities"]!!.jsonArray) {
            val e = entity.jsonObject
            raw.execSQL(e["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", e["tableName"]!!.jsonPrimitive.content))
            for (index in e["indices"]?.jsonArray.orEmpty()) {
                raw.execSQL(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", e["tableName"]!!.jsonPrimitive.content))
            }
        }
        for (q in db["setupQueries"]!!.jsonArray) raw.execSQL(q.jsonPrimitive.content)
        raw.execSQL(
            "INSERT INTO phone_jobs (url, name, status, downloaded, connections, acceptRanges, mobileOverride, createdAt, kind, peers, uploaded, sequential, seeding) " +
                "VALUES ('https://example.com/a.zip', 'a.zip', 'COMPLETED', 10, 0, 1, 0, 5, 'file', 0, 0, 0, 0)",
        )
        raw.version = 8
        raw.close()
    }

    private fun json(version: Int) = Json.parseToJsonElement(File(schemaDir, "$version.json").readText()).jsonObject

    @Test fun version8OpensAsVersion9WithBrowserTablesAndKeepsItsRows() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = "migrate-8-9-${System.nanoTime()}.db"
        val path = ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }
        createVersion8(path)

        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, name).addMigrations(MIGRATION_8_9).allowMainThreadQueries().build()
        try {
            val old = db.phoneJobs().all().single()
            assertEquals("a.zip", old.name)
            assertNull(old.pageUrl)
            assertNull(old.expectedType)

            val dao = db.browser()
            dao.addBookmark(BrowserBookmark(url = "https://a.com", title = "A", createdAt = 1))
            dao.addBookmark(BrowserBookmark(url = "https://a.com", title = "A again", createdAt = 2))
            assertEquals(listOf("A again"), dao.observeBookmarks().first().map { it.title })
            for (i in 1..5L) dao.addVisit(BrowserHistoryEntry("https://a.com/$i", "p$i", i))
            dao.trimHistory(before = 2, keep = 3)
            assertEquals(listOf("p5", "p4", "p3"), dao.observeHistory(10).first().map { it.title })
            dao.replaceTabs(listOf(BrowserTabRow(1, 1, "u", "t"), BrowserTabRow(2, 0, "u", "first", active = true)))
            dao.replaceTabs(dao.tabs())
            assertEquals(listOf(2L, 1L), dao.tabs().map { it.id })
            assertTrue(dao.tabs().first().active)
        } finally {
            db.close()
        }
    }
}
