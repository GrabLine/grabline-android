package dev.grabline.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** A page the user saved in the built-in browser (schema 9). */
@Entity(tableName = "browser_bookmarks", indices = [Index("url", unique = true)])
data class BrowserBookmark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String,
    val createdAt: Long,
)

/** A page visited in the built-in browser; one row per address. */
@Entity(tableName = "browser_history", indices = [Index("visitedAt")])
data class BrowserHistoryEntry(
    @PrimaryKey val url: String,
    val title: String,
    val visitedAt: Long,
)

/** An open tab, so the browser comes back as it was left. Page contents are not kept. */
@Entity(tableName = "browser_tabs")
data class BrowserTabRow(
    @PrimaryKey val id: Long,
    val position: Int,
    val url: String,
    val title: String,
    val desktop: Boolean = false,
    val active: Boolean = false,
)

@Dao
interface BrowserDao {
    @Query("SELECT * FROM browser_bookmarks ORDER BY createdAt DESC")
    fun observeBookmarks(): Flow<List<BrowserBookmark>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addBookmark(bookmark: BrowserBookmark): Long

    @Query("DELETE FROM browser_bookmarks WHERE url = :url")
    suspend fun removeBookmark(url: String)

    @Query("SELECT * FROM browser_history ORDER BY visitedAt DESC LIMIT :limit")
    fun observeHistory(limit: Int): Flow<List<BrowserHistoryEntry>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addVisit(entry: BrowserHistoryEntry)

    @Query("DELETE FROM browser_history WHERE url = :url")
    suspend fun removeVisit(url: String)

    @Query("DELETE FROM browser_history")
    suspend fun clearHistory()

    @Query("DELETE FROM browser_history WHERE visitedAt < :before OR url NOT IN (SELECT url FROM browser_history ORDER BY visitedAt DESC LIMIT :keep)")
    suspend fun trimHistory(before: Long, keep: Int)

    @Query("SELECT * FROM browser_tabs ORDER BY position")
    suspend fun tabs(): List<BrowserTabRow>

    @Query("DELETE FROM browser_tabs")
    suspend fun clearTabs()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTabs(tabs: List<BrowserTabRow>)

    @Transaction
    suspend fun replaceTabs(tabs: List<BrowserTabRow>) {
        clearTabs()
        insertTabs(tabs)
    }
}
