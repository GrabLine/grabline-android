package dev.grabline.app.engine.video

import dev.grabline.app.browser.BrowserSession
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A download starts from the analysis the Add sheet already made, and YouTube is asked the quick way first. */
class VideoSpeedTest {
    @get:Rule val tmp = TemporaryFolder()

    private val video = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    private val json = """{"title":"Clip","formats":[{"format_id":"137","ext":"mp4","height":1080,"vcodec":"avc1","acodec":"none"}]}"""
    private val low = """{"title":"Clip","formats":[{"format_id":"18","ext":"mp4","height":360,"vcodec":"avc1","acodec":"mp4a"}]}"""

    /** Writes a file for downloads; [answer] can refuse a call by its arguments. */
    private inner class Backend(val gate: CountDownLatch? = null, val reply: (List<String>) -> String = { json }, val answer: (List<String>) -> String? = { null }) : YtDlpBackend {
        val calls = CopyOnWriteArrayList<List<String>>()
        val savedInfo = CopyOnWriteArrayList<String>()
        val analyses get() = calls.count { "--dump-single-json" in it }
        override fun init() = Unit
        override fun version() = "1"
        override fun run(url: String, args: List<String>, processId: String?, onProgress: ((Float, Long, String) -> Unit)?): String {
            calls += args
            args.indexOf("--load-info-json").takeIf { it >= 0 }?.let { savedInfo += File(args[it + 1]).readText() }
            val analysis = "--dump-single-json" in args
            if (analysis) gate?.await(10, TimeUnit.SECONDS)
            answer(args)?.let { throw YtDlpFailed(it) }
            if (!analysis) File(args[args.indexOf("-o") + 1].substringBeforeLast('/'), "Clip.mp4").writeText("video")
            return reply(args)
        }
        override fun cancel(processId: String) = Unit
        override fun update() = false
    }

    private fun request(url: String = video, page: String? = null) = VideoDownload(url, "best", tmp.newFolder(), "job-1", 3, pageUrl = page)
    private fun List<String>.saved() = "--load-info-json" in this
    private fun List<String>.quick() = "--no-js-runtimes" in this

    @Test fun theDownloadStartsFromTheAnalysis() = runBlocking<Unit> {
        val backend = Backend()
        val engine = YoutubeDlVideoEngine(backend)
        assertEquals(null, engine.titleOf(video, null))
        engine.analyze(video)
        assertEquals("Clip", engine.titleOf(video, null))
        val request = request()
        val files = engine.download(request) { }
        assertEquals(listOf("Clip.mp4"), files.map { it.name })
        assertEquals(listOf(json), backend.savedInfo)
        assertEquals(2, backend.calls.size)
        assertEquals("the saved answer is deleted", listOf("Clip.mp4"), request.dir.list()!!.toList())
    }

    @Test fun anOldAnalysisIsNotUsed() = runBlocking<Unit> {
        var now = 0L
        val backend = Backend()
        val engine = YoutubeDlVideoEngine(backend, clock = { now })
        engine.analyze(video)
        now = 11 * 60_000L
        engine.download(request()) { }
        assertEquals("asked again first", 2, backend.analyses)
        assertTrue(backend.calls.last().saved())
    }

    @Test fun aLowQualityAnswerFromYouTubeIsAskedForProperly() = runBlocking<Unit> {
        val wary = Backend(reply = { if (it.quick()) low else json })
        val engine = YoutubeDlVideoEngine(wary)
        assertTrue("1080p" in engine.analyze(video).qualities.map { it.wire })
        assertEquals(listOf(true, false), wary.calls.map { it.quick() })

        val stuck = Backend(reply = { low }, answer = { if (it.quick()) null else "ERROR: [youtube] x: Sign in to confirm you're not a bot" })
        assertTrue("360p" in YoutubeDlVideoEngine(stuck).analyze(video).qualities.map { it.wire })
    }

    @Test fun aSlowConnectionGetsTheUsualTimeAfterTheShortOne() = runBlocking<Unit> {
        fun List<String>.timeout() = this[lastIndexOf("--socket-timeout") + 1]
        val slow = Backend { if (it.timeout() == "4") "ERROR: Unable to download webpage: The read operation timed out" else null }
        assertEquals("Clip", YoutubeDlVideoEngine(slow).analyze(video).title)
        assertEquals(listOf("4", "20"), slow.calls.map { it.timeout() })
    }

    @Test fun aLinkWithoutAnAnalysisGetsOneFirst() = runBlocking<Unit> {
        val backend = Backend()
        YoutubeDlVideoEngine(backend).download(request()) { }
        assertEquals(1, backend.analyses)
        assertTrue(backend.calls.last().saved())
    }

    @Test fun addressesThatRanOutAreAskedForAgain() = runBlocking<Unit> {
        val backend = Backend { if (it.saved()) "ERROR: unable to download video data: HTTP Error 403: Forbidden" else null }
        val engine = YoutubeDlVideoEngine(backend)
        engine.analyze(video)
        assertEquals(1, engine.download(request()) { }.size)
        assertEquals(listOf(false, true, false), backend.calls.map { it.saved() })
    }

    @Test fun pressingDownloadTakesOverTheRunningAnalysis() = runBlocking<Unit> {
        val gate = CountDownLatch(1)
        val backend = Backend(gate)
        val engine = YoutubeDlVideoEngine(backend)
        val sheet = launch(Dispatchers.IO) { engine.analyze(video) }
        while (backend.calls.isEmpty()) Thread.sleep(5)
        sheet.cancelAndJoin() // the sheet closed
        val download = async(Dispatchers.IO) { engine.download(request()) { } }
        Thread.sleep(100)
        gate.countDown()
        assertEquals(1, download.await().size)
        assertEquals("the site was asked once", 1, backend.analyses)
        assertTrue(backend.calls.last().saved())
    }

    @Test fun youTubeIsAskedTheQuickWayFirst() = runBlocking<Unit> {
        val open = Backend()
        YoutubeDlVideoEngine(open).analyze(video)
        assertEquals(listOf(true), open.calls.map { it.quick() })

        val strict = Backend { if (it.quick()) "ERROR: [youtube] x: Sign in to confirm you're not a bot" else null }
        assertEquals("Clip", YoutubeDlVideoEngine(strict).analyze(video).title)
        assertEquals(listOf(true, false), strict.calls.map { it.quick() })

        val gone = Backend { "ERROR: [youtube] x: This video is unavailable" }
        runCatching { YoutubeDlVideoEngine(gone).analyze(video) }
        assertEquals("a missing video is not asked for twice", 1, gone.calls.size)

        val other = Backend()
        YoutubeDlVideoEngine(other).analyze("https://vimeo.com/1")
        assertFalse(other.calls.single().quick())
    }

    @Test fun anAnswerThatNeededASignInIsNeverKept() = runBlocking<Unit> {
        val page = "https://www.instagram.com/reel/x/"
        val session = object : BrowserSession {
            override fun cookiesFor(url: String): String? = null
            override fun save(url: String, setCookie: String) = Unit
            override fun cookieFile(url: String) = "jar"
            override val userAgent = "TheBrowser/1.0"
        }
        val backend = Backend { if ("--cookies" in it) null else "ERROR: [Instagram] x: login required" }
        val engine = YoutubeDlVideoEngine(backend, session = session, cookieDir = tmp.newFolder())
        engine.analyze(page, page)
        engine.download(request(page, page)) { }
        assertTrue(backend.savedInfo.isEmpty())
    }

    @Test fun youTubeAddressesAreRecognised() {
        listOf("https://youtu.be/x", "https://m.youtube.com/watch?v=x", "https://YouTube.com/shorts/x", "https://www.youtube-nocookie.com/embed/x")
            .forEach { assertTrue(it, VideoArgs.isYouTube(it)) }
        listOf("https://notyoutube.com/x", "https://youtube.com.evil.example/x", "not a url").forEach { assertFalse(it, VideoArgs.isYouTube(it)) }
    }
}
