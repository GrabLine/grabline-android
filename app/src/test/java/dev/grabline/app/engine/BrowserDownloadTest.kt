package dev.grabline.app.engine

import dev.grabline.app.browser.BrowserSession
import dev.grabline.app.engine.video.EngineUpdateState
import dev.grabline.app.engine.video.VideoAnalysis
import dev.grabline.app.engine.video.VideoDownload
import dev.grabline.app.engine.video.VideoEngine
import dev.grabline.app.engine.video.VideoProgress
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cookies per host, like a browser keeps them. */
private class FakeSession(vararg cookies: Pair<String, String>) : BrowserSession {
    val jar = cookies.toMap().toMutableMap()
    val saved = CopyOnWriteArrayList<Pair<String, String>>()
    private fun host(url: String) = url.substringAfter("://").substringBefore('/')
    override fun cookiesFor(url: String) = jar[host(url)]
    override fun save(url: String, setCookie: String) { saved += host(url) to setCookie }
    override fun cookieFile(url: String): String? = null
    override val userAgent = "TheBrowser/1.0"
}

/** Downloads started in the built-in browser: they carry its sign-in, and only to the site it belongs to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserDownloadTest {
    private val body = content(300_000)

    private fun MockWebServer.other(path: String) = url(path).newBuilder().host("127.0.0.1").build()
    private fun host(url: String) = url.substringAfter("://").substringBefore('/')

    private fun rig(session: BrowserSession, block: suspend Rig.() -> Unit) {
        val r = Rig(session = session)
        try {
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(60_000) { r.block() } }
        } finally {
            r.close()
        }
    }

    private suspend fun Rig.fetch(url: String, page: String?, type: String? = null, asFile: Boolean = false): PhoneJob {
        val job = engine.add(PhoneAddRequest(url, pageUrl = page, expectedType = type, asFile = asFile))
        engine.runUntilIdle()
        return job(job.id)
    }

    @Test fun signedInFileDownloads() {
        val session = FakeSession()
        rig(session) {
            val d = serve(Misbehaving { r -> if (r.getHeader("Cookie") == "sid=1") ranged(r, body) else MockResponse().setResponseCode(403) })
            session.jar[host(url())] = "sid=1"
            val job = fetch(url("/file.zip"), url("/downloads"))
            assertEquals(job.error, PhoneJobStatus.COMPLETED, job.status)
            assertArrayEquals(body, storage.published["file.zip"])
            assertTrue(d.log.all { it.getHeader("User-Agent") == "TheBrowser/1.0" && it.getHeader("Referer") == url("/downloads") })
            assertEquals(url("/downloads"), job.pageUrl)
        }
    }

    @Test fun otherDownloadsNeverCarryCookies() {
        val session = FakeSession()
        rig(session) {
            val d = serve(Misbehaving { r -> ranged(r, body) })
            session.jar[host(url())] = "sid=1"
            assertEquals(PhoneJobStatus.COMPLETED, fetch(url("/file.zip"), null).status)
            assertTrue(d.log.isNotEmpty())
            assertTrue(d.log.all { it.getHeader("Cookie") == null && it.getHeader("Referer") == null })
        }
    }

    @Test fun aRedirectToAnotherSiteDoesNotGetTheSignIn() {
        val session = FakeSession()
        val cdn = MockWebServer()
        val cdnLog = Misbehaving { r -> ranged(r, body) }
        cdn.dispatcher = cdnLog
        cdn.start()
        try {
            rig(session) {
                val target = cdn.other("/real.zip")
                val site = serve(Misbehaving { MockResponse().setResponseCode(302).setHeader("Location", target.toString()).addHeader("Set-Cookie", "seen=1; Path=/") })
                session.jar[host(url())] = "sid=secret"
                session.jar["127.0.0.1:${cdn.port}"] = "cdn=own"
                val job = fetch(url("/file.zip"), url("/private?token=abc"))
                assertEquals(job.error, PhoneJobStatus.COMPLETED, job.status)
                assertTrue(site.log.all { it.getHeader("Cookie") == "sid=secret" })
                assertTrue(cdnLog.log.isNotEmpty())
                assertTrue("only its own cookie", cdnLog.log.all { it.getHeader("Cookie") == "cdn=own" })
                assertTrue("only the origin", cdnLog.log.all { it.getHeader("Referer") == url("/") })
                assertTrue("kept for the site that set it", session.saved.isNotEmpty() && session.saved.all { it.first == host(url()) })
            }
        } finally {
            cdn.shutdown()
        }
    }

    @Test fun aRedirectToASiteWithoutCookiesSendsNone() {
        val session = FakeSession()
        val cdn = MockWebServer()
        val cdnLog = Misbehaving { r -> ranged(r, body) }
        cdn.dispatcher = cdnLog
        cdn.start()
        try {
            rig(session) {
                serve(Misbehaving { MockResponse().setResponseCode(302).setHeader("Location", cdn.other("/real.zip").toString()) })
                session.jar[host(url())] = "sid=secret"
                assertEquals(PhoneJobStatus.COMPLETED, fetch(url("/file.zip"), url("/")).status)
                assertTrue(cdnLog.log.isNotEmpty() && cdnLog.log.all { it.getHeader("Cookie") == null })
            }
        } finally {
            cdn.shutdown()
        }
    }

    @Test fun cookiesAreNotInTheDatabase() {
        val session = FakeSession()
        rig(session) {
            serve(Misbehaving { r -> ranged(r, body) })
            session.jar[host(url())] = "sid=topsecret"
            fetch(url("/file.zip"), url("/"))
            assertFalse(dao.all().toString().contains("topsecret"))
        }
    }

    private fun page() = MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody("<html>Please sign in</html>")

    @Test fun aSignInPageIsNotSavedAsTheFile() = rig(FakeSession()) {
        serve(Misbehaving { page() })
        for (job in listOf(fetch(url("/file.zip"), null), fetch(url("/get?id=1"), url("/"), "application/zip", asFile = true))) {
            assertEquals(PhoneJobStatus.FAILED, job.status)
            assertEquals(EngineText.PAGE_INSTEAD, job.error)
            assertTrue(job.needsBrowser)
        }
        assertTrue(storage.published.isEmpty())
    }

    @Test fun aRealWebPageFileStillDownloads() = rig(FakeSession()) {
        serve(Misbehaving { r -> if (r.path!!.startsWith("/att")) page().setHeader("Content-Disposition", "attachment; filename=\"report.html\"") else page() })
        assertEquals(PhoneJobStatus.COMPLETED, fetch(url("/att.zip"), null).status)
        assertEquals(PhoneJobStatus.COMPLETED, fetch(url("/saved"), url("/"), "text/html", asFile = true).status)
    }

    @Test fun refusedJobsPointToTheBrowser() = rig(FakeSession()) {
        serve(Misbehaving { MockResponse().setResponseCode(403) })
        val job = fetch(url("/file.zip"), null)
        assertTrue(job.needsBrowser)
        assertNull(job.pageUrl)
    }

    /** Saves "master.mp4", as yt-dlp does for a bare stream address. */
    private class StreamEngine : VideoEngine {
        override suspend fun ensureReady() = Unit
        override suspend fun analyze(url: String) = VideoAnalysis("master", null, null, emptyList())
        override suspend fun download(request: VideoDownload, onProgress: (VideoProgress) -> Unit) =
            listOf(File(request.dir, "master.mp4").apply { writeText("film") })
        override suspend fun version(): String? = null
        override val updateState = MutableStateFlow<EngineUpdateState>(EngineUpdateState.Idle)
        override suspend fun update() = Unit
    }

    @Test fun aRowNamedAfterItsLinkGetsTheTitleWhileDownloading() {
        lateinit var r: Rig
        val names = mutableListOf<String>()
        val video = object : VideoEngine by StreamEngine() {
            override suspend fun titleOf(url: String, pageUrl: String?) = "A clip"
            override suspend fun download(request: VideoDownload, onProgress: (VideoProgress) -> Unit): List<File> {
                names += r.engine.jobs.first().single().name
                onProgress(VideoProgress(1, 10, 1, null))
                names += kotlinx.coroutines.withTimeout(5_000) { r.engine.jobs.first { it.single().name != names[0] }.single().name }
                return listOf(File(request.dir, "A clip.mp4").apply { writeText("film") })
            }
        }
        r = Rig(video = video)
        try {
            kotlinx.coroutines.runBlocking {
                r.engine.add(PhoneAddRequest("https://www.youtube.com/watch?v=x", quality = "best"))
                r.engine.runUntilIdle()
                assertEquals(listOf("watch", "A clip"), names)
            }
        } finally {
            r.close()
        }
    }

    @Test fun aNewSpeedLimitReachesARunningVideo() = speedLimitChange { it }

    /** The run must not end in the moment between stopping the video and queueing it again. */
    @Test fun aNewSpeedLimitKeepsTheRunGoing() = speedLimitChange { dao ->
        object : dev.grabline.app.data.PhoneJobDao by dao {
            override suspend fun setStatusIf(id: Long, from: List<String>, to: String): Int {
                if (to == "QUEUED" && from.size > 1) kotlinx.coroutines.delay(300)
                return dao.setStatusIf(id, from, to)
            }
        }
    }

    private fun speedLimitChange(engineDao: (dev.grabline.app.data.PhoneJobDao) -> dev.grabline.app.data.PhoneJobDao) {
        val limits = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val video = object : VideoEngine by StreamEngine() {
            override suspend fun download(request: VideoDownload, onProgress: (VideoProgress) -> Unit): List<File> {
                limits += request.speedLimit
                if (limits.size == 1) kotlinx.coroutines.awaitCancellation()
                return listOf(File(request.dir, "Clip.mp4").apply { writeText("film") })
            }
        }
        val r = Rig(config = EngineConfig(speedLimitKbps = 256), video = video, engineDao = engineDao)
        try {
            kotlinx.coroutines.runBlocking {
                val added = r.engine.add(PhoneAddRequest("https://www.youtube.com/watch?v=x", quality = "best"))
                val run = r.scope.launch { r.engine.runUntilIdle() }
                r.awaitUntil("the video runs") { limits.size == 1 }
                // Another setting leaves it alone.
                r.settings.config = r.settings.config.copy(autoRetry = 9)
                r.engine.settingsChanged()
                kotlinx.coroutines.delay(200)
                assertEquals(listOf(256L * 1024), limits.toList())
                r.settings.config = r.settings.config.copy(speedLimitKbps = 0)
                r.engine.settingsChanged()
                run.join()
                assertEquals(listOf(256L * 1024, 0L), limits.toList())
                assertEquals(PhoneJobStatus.COMPLETED, r.job(added.id).status)
            }
        } finally {
            r.close()
        }
    }

    @Test fun streamIsNamedAfterItsPage() {
        val r = Rig(video = StreamEngine())
        try {
            kotlinx.coroutines.runBlocking {
                val stream = "https://cdn.example/hls/master.m3u8"
                r.engine.add(PhoneAddRequest(stream, title = "Stream night", quality = "best", pageUrl = "https://site.example/live"))
                r.engine.runUntilIdle()
                r.engine.add(PhoneAddRequest(stream, quality = "best", pageUrl = "https://site.example/live"))
                r.engine.runUntilIdle()
                assertEquals(setOf("Stream night.mp4", "master.mp4"), r.storage.published.keys.toSet())
            }
        } finally {
            r.close()
        }
    }
}
