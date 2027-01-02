package dev.grabline.app.engine

import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LandingPageTest {
    private fun links(page: String, url: String) = LandingPage.links(page, url.toHttpUrl())

    @Test fun aMirrorPageLeadsToTheFileThatWasAskedFor() {
        val page = """<!-- <a href="/old/vlc.zip">vlc</a> -->
            <meta http-equiv="refresh" content="5;URL='https://mirror.example/a/vlc.zip'" />
            <a href="https://other.example/b/vlc.zip">mirror</a><a href="https://other.example/news">news</a>"""
        assertEquals(listOf("https://mirror.example/a/vlc.zip", "https://other.example/b/vlc.zip"), links(page, "https://get.example/vlc.zip"))
    }

    @Test fun aPicturePageLeadsToItsPicture() {
        val preview = """<meta property="og:image" content="https://i.imgur.com/21y.png?fb">"""
        assertEquals(listOf("https://i.imgur.com/21y.png"), links(preview, "https://imgur.com/21y"))
        assertTrue(links(preview, "https://blog.example/post").isEmpty())
        assertTrue("a video's preview is not the video", links("$preview<meta property='og:video' content='x'>", "https://imgur.com/21y").isEmpty())
        val full = """<meta property="og:image" content="https://i.ibb.co/s/a.jpg"><a href="https://i.ibb.co/l/a.jpg?a=1&amp;b=2" download="a.jpg">"""
        assertEquals("https://i.ibb.co/l/a.jpg?a=1&b=2", links(full, "https://ibb.co/abc").first())
    }

    @Test fun oneSongOfTheFreeMusicArchive() {
        val page = """data-track-info='{"fileUrl":"https:\/\/files.freemusicarchive.org\/a.mp3"}'"""
        assertEquals(listOf("https://files.freemusicarchive.org/a.mp3"), links(page, "https://freemusicarchive.org/music/a/b/"))
    }

    @Test fun aDownloadButtonAndAScriptThatGoesToTheFile() {
        val url = "https://files.example/downloading/"
        assertEquals(listOf("https://files.example/f/1"), links("""<a href="/f/1" download>Save</a>""", url))
        assertTrue(links("""<a href="/f/1" download>One</a><a href="/f/2" download>Two</a>""", url).isEmpty())
        val script = """Your download starts soon <script>window.location = "/redir/?a=1";location.href="https://adverts.example/x.exe"</script>"""
        assertEquals(listOf("https://files.example/redir/?a=1"), links(script, url))
    }

    @Test(timeout = 20_000) fun aBrokenPageIsReadQuickly() {
        for (page in listOf("<!--".repeat(200_000), "<a ".repeat(300_000), "<a href=\"".repeat(100_000))) links(page + "download", "https://files.example/a.zip")
    }

    @Test fun stepsAreFollowedToTheFile() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val page = mapOf(
                        "/tool.zip" to """<meta http-equiv="refresh" content="0; url=/step">""",
                        "/step" to """<meta http-equiv="refresh" content="0; url=/files/tool.zip">""",
                        "/news" to """<meta http-equiv="refresh" content="300; url=/news2">""", "/news2" to "<p>News</p>",
                    )[request.path]
                    return if (page != null) MockResponse().setHeader("Content-Type", "text/html").setBody(page)
                    else MockResponse().setHeader("Content-Type", "application/zip").setBody("PK")
                }
            }
            server.start()
            val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
            assertEquals(server.url("/files/tool.zip").toString(), LandingPage.follow(client, server.url("/tool.zip").toString()))
            assertNull(LandingPage.follow(client, server.url("/news").toString()))
        }
    }
}
