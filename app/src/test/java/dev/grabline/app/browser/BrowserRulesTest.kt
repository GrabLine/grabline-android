package dev.grabline.app.browser

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserRulesTest {
    // ---- which page is one video ----

    @Test fun videoPages() {
        listOf(
            "https://www.youtube.com/watch?v=abc", "https://m.youtube.com/watch?app=desktop&v=abc&t=5s", "https://youtube.com/shorts/xyz",
            "https://youtu.be/abc?si=1", "https://vimeo.com/123456", "https://www.tiktok.com/@name/video/7123", "https://vm.tiktok.com/ZMabcdef/",
            "https://www.instagram.com/reel/Cabc/", "https://www.instagram.com/name/p/Cabc/", "https://x.com/name/status/12345",
            "https://www.reddit.com/r/videos/comments/abc/title/", "https://v.redd.it/abc", "https://www.dailymotion.com/video/x8abc",
            "https://clips.twitch.tv/Funny", "https://www.twitch.tv/videos/123", "https://soundcloud.com/artist/track-name",
            "https://streamable.com/abcd1", "https://rumble.com/v4abc-title.html", "https://odysee.com/@chan:1/video:2",
            "https://www.facebook.com/watch/?v=1", "https://archive.org/details/film",
        ).forEach { assertTrue(it, VideoPages.isVideoPage(it)) }
    }

    @Test fun pagesThatOnlyListVideos() {
        listOf(
            "https://www.youtube.com/", "https://m.youtube.com", "https://www.youtube.com/results?search_query=v", "https://www.youtube.com/@name",
            "https://www.youtube.com/watch", "https://vimeo.com/", "https://vimeo.com/watch", "https://www.tiktok.com/", "https://www.tiktok.com/@name",
            "https://www.tiktok.com/foryou", "https://www.instagram.com/", "https://www.instagram.com/name/", "https://x.com/home", "https://www.reddit.com/",
            "https://www.reddit.com/r/videos/", "https://www.twitch.tv/name", "https://soundcloud.com/discover", "https://soundcloud.com/artist",
            "https://soundcloud.com/artist/tracks", "https://streamable.com/", "https://rumble.com/", "https://odysee.com/", "https://kick.com/name",
            "https://example.com/watch?v=1", "https://www.netflix.com/watch/801", "https://notyoutube.com/watch?v=1", "about:blank", "",
        ).forEach { assertFalse(it, VideoPages.isVideoPage(it)) }
    }

    // ---- media a page loads ----

    @Test fun mediaIsFoundOnceAndPiecesAreNot() {
        val f = MediaFinder()
        assertTrue(f.onRequest("https://cdn.site.com/movie.mp4?token=1"))
        assertFalse("same file again", f.onRequest("https://cdn.site.com/movie.mp4?token=2"))
        listOf(
            "https://cdn.site.com/style.css", "https://cdn.site.com/seg-12.mp4", "https://cdn.site.com/v/init.mp4", "https://cdn.site.com/chunk_3.webm",
            "https://cdn.site.com/a.mp4?bytestart=0&byteend=99", "https://cdn.site.com/12.ts", "https://cdn.site.com/12.m4s",
            "https://site.com/sounds/notification.mp3", "blob:https://site.com/abc", "data:video/mp4;base64,AA",
        ).forEach { assertFalse(it, f.onRequest(it)) }
        assertEquals(listOf("movie.mp4"), f.found.map { it.name })
        f.reset()
        assertTrue(f.found.isEmpty())
    }

    @Test fun streamsComeFirstAndTheirVariantsAreLeftOut() {
        val f = MediaFinder()
        f.onRequest("https://cdn.com/v/preview-thumb.mp4")
        f.onRequest("https://cdn.com/v/clip.mp4")
        f.onRequest("https://cdn.com/hls/master.m3u8")
        assertFalse(f.onRequest("https://cdn.com/hls/720p/index.m3u8"))
        assertTrue("another video", f.onRequest("https://cdn.com/other/master.m3u8"))
        assertEquals(listOf("master.m3u8", "master.m3u8", "clip.mp4", "preview-thumb.mp4"), f.found.map { it.name })
    }

    @Test fun elementsCountWithoutAFileEnding() {
        val f = MediaFinder()
        assertTrue(f.onElement("https://site.com/stream?id=5", audio = false))
        assertTrue(f.onElement("https://site.com/listen?id=6", audio = true))
        assertFalse(f.onElement("blob:https://site.com/x", audio = false))
        assertEquals(listOf(MediaKind.VIDEO, MediaKind.AUDIO), f.found.map { it.kind })
    }

    // ---- players of video sites inside a page ----

    @Test fun embeddedPlayersLeadToTheirVideo() {
        mapOf(
            "https://www.youtube.com/embed/aqz-KE-bpKQ?autoplay=1&rel=0" to "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
            "https://www.youtube-nocookie.com/embed/aqz-KE-bpKQ" to "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
            "//youtube.com/embed/aqz-KE-bpKQ/" to "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
            "https://player.vimeo.com/video/76979871?h=8272103f6e&title=0" to "https://player.vimeo.com/video/76979871?h=8272103f6e",
            "https://player.vimeo.com/video/76979871" to "https://player.vimeo.com/video/76979871",
            "https://www.dailymotion.com/embed/video/x84sh87?mute=1" to "https://www.dailymotion.com/video/x84sh87",
            "https://geo.dailymotion.com/player/xabc.html?video=x84sh87" to "https://www.dailymotion.com/video/x84sh87",
        ).forEach { (player, video) -> assertEquals(player, video, EmbeddedPlayers.videoOf(player)) }
    }

    @Test fun otherFramesAreNoPlayers() {
        listOf(
            "https://www.youtube.com/embed/?enablejsapi=1", "https://www.youtube.com/embed/videoseries?list=PL1", "https://www.youtube.com/embed/live_stream?channel=UC1",
            "https://www.youtube.com/watch?v=aqz-KE-bpKQ", "https://www.youtube.com/iframe_api", "https://notyoutube.com/embed/aqz-KE-bpKQ",
            "https://player.vimeo.com/api/player.js", "https://geo.dailymotion.com/player.html?video=", "https://ads.example.com/embed/aqz-KE-bpKQ",
            "about:blank", "",
        ).forEach { assertNull(it, EmbeddedPlayers.videoOf(it)) }
    }

    @Test fun aPageWithPlayersOffersEachVideoOnce() {
        val f = MediaFinder()
        assertTrue(f.onRequest("https://www.youtube.com/embed/aqz-KE-bpKQ?autoplay=1"))
        assertFalse("seen again in the page", f.onPlayer("https://www.youtube-nocookie.com/embed/aqz-KE-bpKQ"))
        assertTrue("another video", f.onPlayer("https://www.youtube.com/embed/eRsGyueVLvQ"))
        assertFalse(f.onPlayer("https://example.com/map"))
        assertEquals(listOf("aqz-KE-bpKQ", "eRsGyueVLvQ"), f.found.map { it.url.substringAfter("v=") })
        assertTrue(f.found.all { it.player })
        assertEquals("told apart in the list", listOf("youtube.com (1)", "youtube.com (2)"), f.found.map { it.name })
        f.onRequest("https://cdn.site.com/playlist.mpd")
        assertEquals("the stream a player loads comes after it", "playlist.mpd", f.found.last().name)
        f.reset()
        assertTrue(f.found.isEmpty())
    }

    // ---- ad blocking ----

    private val bundled = AdBlocker { AdBlocker.read { File("src/main/assets/ad_hosts.bin").inputStream() } }

    @Test fun bundledListBlocksAdHostsAndNothingPeopleUse() {
        listOf("ad.doubleclick.net", "pagead2.googlesyndication.com", "popads.net", "www.google-analytics.com")
            .forEach { assertTrue(it, bundled.isAdHost(it)) }
        listOf(
            "www.youtube.com", "r1---sn.googlevideo.com", "i.ytimg.com", "www.google.com", "accounts.google.com", "duckduckgo.com", "www.bing.com",
            "www.instagram.com", "scontent.cdninstagram.com", "video.twimg.com", "v.redd.it", "player.vimeo.com", "www.tiktok.com", "archive.org",
            "cdn.jsdelivr.net", "cdnjs.cloudflare.com", "challenges.cloudflare.com", "www.mediafire.com", "drive.google.com", "github.com",
        ).forEach { assertFalse(it, bundled.isAdHost(it)) }
    }

    @Test fun onlyOtherSitesOnAPageAreBlocked() {
        val b = AdBlocker { longArrayOf(AdBlocker.hash("ads.com"), AdBlocker.hash("shop.co.uk")).apply { sort() } }
        assertTrue(b.shouldBlock("https://x.ads.com/a.js", "https://news.com/", false))
        assertFalse("the page itself", b.shouldBlock("https://ads.com/", "https://news.com/", true))
        assertFalse("its own site", b.shouldBlock("https://cdn.ads.com/a.js", "https://www.ads.com/", false))
        assertFalse(b.shouldBlock("https://img.shop.co.uk/a.png", "https://www.shop.co.uk/", false))
        assertTrue("another .co.uk", b.shouldBlock("https://img.shop.co.uk/a.png", "https://www.news.co.uk/", false))
        assertFalse("only the end of a name matches", b.shouldBlock("https://ads.com.example.org/", "https://news.com/", false))
        assertFalse(b.shouldBlock("https://ads.com/x", "about:blank", false))
    }

    @Test fun anUnreadableListBlocksNothing() {
        assertFalse(AdBlocker { AdBlocker.read { error("gone") } }.isAdHost("popads.net"))
    }

    // ---- cookies for yt-dlp ----

    @Test fun cookieFileFollowsTheNetscapeFormat() {
        val text = CookieFile.fromSetCookies(
            "https://www.site.com/x",
            listOf("sid=a=b; domain=.site.com; path=/; secure; httponly", "own=1; path=/x", "bad\tname=1", "=empty"),
            now = 0,
        )!!
        assertEquals("# Netscape HTTP Cookie File\n.site.com\tTRUE\t/\tTRUE\t86400\tsid\ta=b\nwww.site.com\tFALSE\t/x\tFALSE\t86400\town\t1\n", text)
        assertNull(CookieFile.fromSetCookies("https://a.com", emptyList()))
        assertNull(CookieFile.fromHeader("https://a.com", null))
        assertEquals("# Netscape HTTP Cookie File\na.com\tFALSE\t/\tTRUE\t86400\tk\tv\n", CookieFile.fromHeader("https://a.com/", "k=v", now = 0))
    }

    @Test fun aCookieCannotWriteAnotherLine() {
        assertNull(CookieFile.fromHeader("https://a.com/", "k=v\n.bank.com\tTRUE\t/\tTRUE\t1\tx\ty"))
        assertNull(CookieFile.fromSetCookies("https://a.com/", listOf("k=v; domain=a.com\n.bank.com")))
    }

    // ---- the browser's name and referrer ----

    @Test fun userAgents() {
        val wv = "Mozilla/5.0 (Linux; Android 14; Redmi 12 Build/UP1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/140.0.0.0 Mobile Safari/537.36"
        assertEquals(
            "Mozilla/5.0 (Linux; Android 14; Redmi 12 Build/UP1A) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36",
            WebViewSession.plain(wv),
        )
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36", WebViewSession.desktop(wv))
    }

    @Test fun referrerIsTrimmedForOtherSites() {
        val page = "https://user:pw@Site.com/a/b?secret=1#frag"
        assertEquals("https://site.com/a/b?secret=1", BrowserVisitInterceptor.referer(page, "https://site.com/f.zip"))
        assertEquals("https://site.com/", BrowserVisitInterceptor.referer(page, "https://cdn.other.com/f.zip"))
        assertEquals("https://site.com/", BrowserVisitInterceptor.referer(page, "https://site.com:8443/f.zip"))
        assertNull(BrowserVisitInterceptor.referer(page, "http://site.com/f.zip"))
        assertNull(BrowserVisitInterceptor.referer("about:blank", "https://site.com/"))
        assertEquals("https://site.com/", BrowserVisitInterceptor.referer("https://site.com/ü", "https://site.com/x"))
    }

    @Test fun whatPlaysIsTheMainStreamAndNeverAPlayer() {
        val f = MediaFinder()
        assertEquals(null, f.playing)
        f.onPlayer("https://www.youtube.com/embed/abcdefghijk")
        assertEquals(null, f.playing)
        listOf("one", "two", "preview").forEach { f.onRequest("https://site.com/$it.mp4") }
        assertEquals("https://site.com/two.mp4", f.playing?.url)
        // Vimeo: the main playlist, then one with only the sound in another folder.
        f.onRequest("https://site.com/v/primary/playlist.m3u8")
        f.onRequest("https://site.com/v/avf/media.m3u8?st=audio")
        f.onRequest("https://site.com/three.mp4")
        assertEquals("https://site.com/v/primary/playlist.m3u8", f.playing?.url)
    }
}
