package dev.grabline.app.browser

/**
 * Players of video sites placed inside another site's page. Their video data has no telling file ending, so the page
 * looks empty to [MediaFinder] unless the player itself is recognised.
 */
object EmbeddedPlayers {
    private val parts = Regex("""^(?:https?:)?//([^/?#:@]+)(?::\d+)?(/[^?#]*)?(?:\?([^#]*))?""", RegexOption.IGNORE_CASE)
    /** The two words are as long as a video's id, but stand for a playlist and for whatever a channel sends live. */
    private val youTube = Regex("""/(?:embed|v)/(?!(?:videoseries|live_stream)/?$)([A-Za-z0-9_-]{11})/?""")
    private val vimeo = Regex("""/video/\d+/?""")
    private val dailymotion = Regex("""/embed/video/([A-Za-z0-9]+)/?""")
    private val dailymotionId = Regex("""[A-Za-z0-9]+""")

    /** The address to download for the player at [url], or null when it is no player or plays no single video. */
    fun videoOf(url: String): String? {
        val m = parts.find(url.trim()) ?: return null
        val host = m.groupValues[1].lowercase().removeSuffix(".")
        val path = m.groupValues[2]
        val query = m.groupValues[3]
        return when {
            isOn(host, "youtube.com") || isOn(host, "youtube-nocookie.com") ->
                youTube.matchEntire(path)?.let { "https://www.youtube.com/watch?v=${it.groupValues[1]}" }
            // An unlisted video's key ("h") is part of its address.
            host == "player.vimeo.com" && vimeo.matches(path) ->
                "https://$host${path.trimEnd('/')}" + (parameter(query, "h")?.let { "?h=$it" } ?: "")
            isOn(host, "dailymotion.com") -> {
                val id = dailymotion.matchEntire(path)?.groupValues?.get(1)
                    ?: parameter(query, "video")?.takeIf { path.startsWith("/player") && dailymotionId.matches(it) }
                id?.let { "https://www.dailymotion.com/video/$it" }
            }
            else -> null
        }
    }

    /** A Vimeo video's page or player: its number, and the key of an unlisted one. */
    private val vimeoPage = Regex(
        """https?://(?:www\.)?vimeo\.com/(?:video/|channels/[^/?#]+/|groups/[^/?#]+/videos/|(?:showcase|album)/\d+/video/)?(\d+)(?:/([0-9a-f]{8,}))?/?(?:[?#].*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val vimeoPlayer = Regex(
        """https?://player\.vimeo\.com/video/(\d+)/?(?:\?(?:[^#]*&)?h=([0-9a-f]{8,})(?:[&#].*)?|[?#].*)?""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The player of the Vimeo video at [url] and the page that shows it. yt-dlp reads vimeo.com itself only with a
     * sign-in, while the player on the same page shows a public video to anyone.
     */
    fun vimeo(url: String): Pair<String, String>? {
        val m = vimeoPage.matchEntire(url.trim()) ?: vimeoPlayer.matchEntire(url.trim()) ?: return null
        val (id, key) = m.destructured
        return Pair(
            "https://player.vimeo.com/video/$id" + if (key.isEmpty()) "" else "?h=$key",
            "https://vimeo.com/$id" + if (key.isEmpty()) "" else "/$key",
        )
    }

    /** The site's name, for the list of what was found. */
    fun site(url: String): String = Sites.of(AddressInput.host(url))

    /** A player that may only answer when told which page it is on. */
    fun needsPage(url: String): Boolean = AddressInput.host(url) == "player.vimeo.com"

    private fun isOn(host: String, site: String) = host == site || host.endsWith(".$site")

    private fun parameter(query: String, name: String): String? =
        query.split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.takeIf { it.isNotEmpty() }
}
