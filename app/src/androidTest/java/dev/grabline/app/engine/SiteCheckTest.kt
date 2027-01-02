package dev.grabline.app.engine

import android.net.Uri
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.grabline.app.GrabLineApp
import dev.grabline.app.ui.entry.HttpLinkProbe
import dev.grabline.app.ui.entry.LinkKind
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Downloads from real sites, one for each way sites hand out files. The list is the PC app's scripts/site_check_links.json.
 * It needs the internet and is skipped unless asked for:
 * adb shell am instrument -w -e class dev.grabline.app.engine.SiteCheckTest -e sites all (or: -e sites youtube,sftp)
 * Every result is logged under the tag SiteCheck. Only files this test downloaded are deleted.
 */
class SiteCheckTest {
    private val app = ApplicationProvider.getApplicationContext<GrabLineApp>()
    private val phone get() = app.container.phone
    private val probe = HttpLinkProbe()

    @Test
    fun sitesHandOverTheirFiles() {
        val args = InstrumentationRegistry.getArguments()
        val wanted = args.getString("sites")
        assumeTrue("needs -e sites", wanted != null)
        val seconds = args.getString("seconds")?.toLong() ?: 120
        val text = InstrumentationRegistry.getInstrumentation().context.assets.open("site_check_links.json").reader().readText()
        val all = JSONArray(text).let { a -> List(a.length()) { a.getJSONObject(it) } }
        val links = if (wanted == "all") all else all.filter { it.getString("id") in wanted!!.split(',') }
        val good = AtomicInteger()
        val gate = Semaphore(args.getString("jobs")?.toInt() ?: 4)
        runBlocking(Dispatchers.IO) {
            // Left over from a run that was stopped.
            val ours = all.map { it.getString("url") }.toSet()
            phone.jobs.first().filter { it.url in ours }.forEach { phone.cancel(it.id); phone.remove(it.id) }
            links.map { link ->
                async {
                    gate.withPermit {
                        val started = System.nanoTime()
                        val problem = runCatching { check(link, seconds) }.getOrElse { it.toString() }
                        if (problem.startsWith("ok")) good.incrementAndGet()
                        Log.i("SiteCheck", "${link.getString("id")} ${(System.nanoTime() - started) / 1_000_000_000}s $problem")
                    }
                }
            }.awaitAll()
        }
        Log.i("SiteCheck", "done: ${good.get()} of ${links.size} work")
        assertEquals(links.size, good.get())
    }

    /** What the add screen does with a pasted link: its rules, then a question to the server, then the video engine. */
    private suspend fun check(link: JSONObject, seconds: Long): String {
        val url = link.getString("url")
        var kind = LinkKind.classify(url)
        if (kind == LinkKind.PAGE) kind = if (probe.isFile(url)) LinkKind.FILE else LinkKind.VIDEO
        val job = phone.add(PhoneAddRequest(url, quality = if (kind == LinkKind.VIDEO) "360p" else null))
        var file: Uri? = null
        try {
            val end = withTimeoutOrNull(seconds * 1000) {
                phone.jobs.first { list ->
                    val now = list.firstOrNull { it.id == job.id }
                    now != null && (
                        now.status in setOf(PhoneJobStatus.COMPLETED, PhoneJobStatus.FAILED) ||
                            (link.optBoolean("partial") || now.isVideo) && now.downloaded > 4_000_000 ||
                            link.optBoolean("torrent") && now.downloaded > 0
                        )
                }
            }?.first { it.id == job.id }
                ?: return "TIMEOUT $kind ${phone.jobs.first().firstOrNull { it.id == job.id }?.let { "${it.status} ${it.downloaded}/${it.total} ${it.notice}" }}"
            file = end.fileUri?.let(Uri::parse)
            if (end.status == PhoneJobStatus.FAILED) return "FAILED $kind ${end.error}"
            if (end.status != PhoneJobStatus.COMPLETED) return "ok $kind ${end.name} is arriving"
            if (link.optBoolean("torrent")) return "ok $kind ${end.name}"
            return wrongFile(link, end.name, file!!)?.let { "WRONG $kind $it" } ?: "ok $kind ${end.name} ${end.total}"
        } finally {
            phone.cancel(job.id)
            phone.remove(job.id)
            file?.let { runCatching { app.contentResolver.delete(it, null, null) } }
        }
    }

    private fun wrongFile(link: JSONObject, name: String, file: Uri): String? {
        val data = app.contentResolver.openInputStream(file)!!.use { it.readBytes() }
        val head = data.take(200).map { it.toInt().toChar() }.joinToString("").trimStart().lowercase()
        val magic = link.optString("magic").chunked(2).filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }
        return when {
            link.has("size") && data.size != link.getInt("size") -> "$name size ${data.size}"
            data.size < link.optInt("min", 1) -> "$name only ${data.size} bytes"
            data.take(magic.size) != magic -> "$name starts with ${data.take(8)}"
            link.has("contains") && link.getString("contains") !in String(data).lowercase() -> "$name: the text is not in the file"
            !link.has("contains") && (head.startsWith("<!doctype html") || head.startsWith("<html")) -> "$name is a web page"
            link.has("name") && name != link.getString("name") -> "is named $name"
            else -> null
        }
    }
}
