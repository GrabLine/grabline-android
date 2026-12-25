package dev.grabline.app.browser

import dev.grabline.app.engine.video.DrmGuard
import dev.grabline.app.ui.entry.LinkKind

/**
 * Is the page on screen one video? [LinkKind] answers a different question (which tool takes a link that was shared),
 * and calls every YouTube address a video, the home page included. The Download button needs the stricter answer.
 */
object VideoPages {
    private class Rule(val host: String, val page: Regex)

    /** Sites where only some pages hold a video. A site that is not here is decided by [LinkKind]. */
    private val rules = listOf(
        Rule("youtube.com", Regex("""/(watch\?(.*&)?v=[^&]+.*|(shorts|live|embed|v|clip)/[^/?]+.*)""")),
        Rule("youtube-nocookie.com", Regex("""/embed/[^/?]+.*""")),
        Rule("youtu.be", Regex("""/[^/?]+.*""")),
        Rule("vimeo.com", Regex("""/(\d+|(video|channels/[^/]+|groups/[^/]+/videos|showcase/\d+/video|ondemand/[^/]+)/\d+).*""")),
        Rule("tiktok.com", Regex("""/(@[^/]*/(video|photo)/\d+|t/[^/]+|v/\d+).*""")),
        Rule("vm.tiktok.com", Regex("""/[^/?]+.*""")),
        Rule("vt.tiktok.com", Regex("""/[^/?]+.*""")),
        Rule("reddit.com", Regex("""/((r|user|u)/[^/]+/(comments|s)/.+|comments/.+|video/.+)""")),
        Rule("redd.it", Regex("""/[^/?]+.*""")),
        Rule("dailymotion.com", Regex("""/(video|embed/video)/[^/?]+.*""")),
        Rule("dai.ly", Regex("""/[^/?]+.*""")),
        Rule("clips.twitch.tv", Regex("""/[^/?]+.*""")),
        Rule("soundcloud.com", Regex("""/(?!(discover|search|stream|upload|you|pages|charts|settings|messages|notifications|jobs|terms-of-use)(/|\?|$))[^/?]+/(?!(tracks|albums|sets|reposts|likes|followers|following|popular-tracks|comments)/?(\?|$))[^/?]+.*""")),
        Rule("mixcloud.com", Regex("""/(?!(discover|search|upload|settings|dashboard|genres)(/|$))[^/?]+/(?!(uploads|favorites|listens|playlists|followers|following|stream)/?(\?|$))[^/?]+.*""")),
        Rule("audiomack.com", Regex("""/([^/]+/(song|album|playlist)/.+|(song|album|playlist)/.+)""")),
        Rule("streamable.com", Regex("""/([oes]/)?[a-z0-9]{4,}/?(\?.*)?""")),
        Rule("rumble.com", Regex("""/(v[a-z0-9]+(-.*)?(\.html)?|embed/.+|shorts/.+)(\?.*)?""")),
        Rule("odysee.com", Regex("""/(@[^/]+/[^/?]+|\$/embed/.+|[^/@$?]+:[0-9a-f]+).*""")),
        Rule("lbry.tv", Regex("""/@[^/]+/[^/?]+.*""")),
        Rule("kick.com", Regex("""/([^/]+/(videos|clips)/.+|video/.+|[^/]+\?clip=.+)""")),
        Rule("vevo.com", Regex("""/watch/.+""")),
        Rule("t.co", Regex("""(?!)""")),
        Rule("b23.tv", Regex("""/[^/?]+.*""")),
        Rule("pin.it", Regex("""/[^/?]+.*""")),
        Rule("fb.watch", Regex("""/[^/?]+.*""")),
    )

    private val parts = Regex("""^https?://(?:[^/?#@]*@)?([^/?#:]+)(?::\d+)?([^#]*)""", RegexOption.IGNORE_CASE)

    fun isVideoPage(url: String): Boolean {
        val m = parts.find(url.trim()) ?: return false
        if (DrmGuard.refusal(url) != null) return false
        val host = m.groupValues[1].lowercase().removeSuffix(".")
        val page = m.groupValues[2].ifEmpty { "/" }
        // The longest matching host wins: clips.twitch.tv before twitch.tv.
        val rule = rules.filter { host == it.host || host.endsWith("." + it.host) }.maxByOrNull { it.host.length }
        if (rule != null) return rule.page.matches(page)
        return LinkKind.classify(url) == LinkKind.VIDEO
    }
}
