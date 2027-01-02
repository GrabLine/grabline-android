package dev.grabline.app.ui.browser

import android.os.SystemClock
import android.view.MotionEvent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.grabline.app.GrabLineApp
import dev.grabline.app.browser.AdBlocker
import dev.grabline.app.browser.WebViewSession
import dev.grabline.app.data.AppDatabase
import dev.grabline.app.engine.betterFileName
import dev.grabline.app.engine.fileNameFor
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Files that only exist inside a page, or only as the answer to a form, in the real web engine. */
class PageFilesTest {
    private val app = ApplicationProvider.getApplicationContext<GrabLineApp>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val kept = ConcurrentHashMap<String, ByteArray>()
    private val server = MockWebServer()
    private val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
    private lateinit var browser: BrowserController

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/export" && request.method == "POST" ->
                    MockResponse().setHeader("Content-Type", "text/csv").setHeader("Content-Disposition", "attachment; filename=\"report.csv\"")
                        .setBody("got " + request.body.readUtf8())
                request.path == "/plain.bin" -> MockResponse().setHeader("Content-Type", "application/octet-stream").setBody("x")
                request.path == "/export" -> MockResponse().setHeader("Content-Type", "text/html").setBody("<html>a page</html>")
                else -> MockResponse().setHeader("Content-Type", "text/html").setBody(PAGE)
            }
        }
        server.start()
        browser = BrowserController(app, db.browser(), app.container.settings, WebViewSession(app), AdBlocker { LongArray(0) }, scope) { name, type, file, _ ->
            betterFileName(fileNameFor(name, ""), null, type, null).also { kept[it] = file.readBytes() }
        }
    }

    @After fun tearDown() = runBlocking {
        withContext(Dispatchers.Main) { browser.tabs.map { it.id }.forEach(browser::close) }
        scope.cancel()
        server.shutdown()
        db.close()
    }

    /** Opens the page, runs [script] in it as its button would, and waits for what the browser makes of it. */
    private fun press(script: String, touch: Boolean = true): BrowserEvent = runBlocking {
        val address = server.url("/").toString()
        withTimeout(40_000) {
            val tab = withContext(Dispatchers.Main) {
                browser.setVisible(true)
                browser.restore()
                browser.newTab(address)
            }
            // The web engine loads in the background first; a visible browser then opens the page.
            while (withContext(Dispatchers.Main) { tab.title } != "Maker") delay(200)
            delay(300)
            withContext(Dispatchers.Main) {
                val now = SystemClock.uptimeMillis()
                if (touch) for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    tab.view!!.dispatchTouchEvent(MotionEvent.obtain(now, now, action, 1f, 1f, 0))
                }
                tab.view!!.evaluateJavascript(script, null)
            }
            browser.events.first()
        }
    }

    @Test fun aBlobIsSavedEvenWhenThePageDropsItAtOnce() {
        assertEquals(BrowserEvent.Saved("big.bin"), press("make(2000000,'big.bin')"))
        val data = kept.getValue("big.bin")
        assertEquals(2_000_000, data.size)
        assertTrue(data.withIndex().all { (i, b) -> b == (i % 251).toByte() })
    }

    @Test fun aDataAddressIsSaved() {
        assertEquals(BrowserEvent.Saved("note.txt"), press("link('data:text/plain;base64,aGVsbG8=','note.txt')"))
        assertEquals("hello", String(kept.getValue("note.txt")))
    }

    @Test fun aPageCannotSaveFilesByItself() {
        // The link to a real file is only there so that something arrives: the blob before it must not.
        val event = press("make(2000,'a.bin');setTimeout(function(){link('/plain.bin','')},1500)", touch = false)
        assertTrue(event is BrowserEvent.Download)
        assertTrue(kept.isEmpty())
    }

    @Test fun theAnswerToAFormIsSavedOnceThePersonAgrees() {
        val ask = press("document.forms[0].submit()") as BrowserEvent.AskResend
        assertTrue(kept.isEmpty())
        runBlocking {
            withContext(Dispatchers.Main) { ask.onYes() }
            assertEquals(BrowserEvent.Saved("report.csv"), withTimeout(20_000) { browser.events.first() })
        }
        assertEquals("got year=2026&kind=a+b", String(kept.getValue("report.csv")))
    }

    @Test fun anOrdinaryLinkStillOpensTheAddSheet() {
        val event = press("link('/plain.bin','')")
        assertEquals(listOf(server.url("/plain.bin").toString()), (event as BrowserEvent.Download).links)
        assertTrue(kept.isEmpty())
    }

    private companion object {
        const val PAGE = """<html><head><title>Maker</title></head><body>
<form method="post" action="/export"><input name="year" value="2026"><input name="kind" value="a b"></form>
<script>
function link(u,n){var a=document.createElement('a');a.href=u;a.download=n;a.click()}
function make(n,name){var d=new Uint8Array(n);for(var i=0;i<n;i++)d[i]=i%251;
var u=URL.createObjectURL(new Blob([d],{type:'application/octet-stream'}));link(u,name);URL.revokeObjectURL(u)}
</script></body></html>"""
    }
}
