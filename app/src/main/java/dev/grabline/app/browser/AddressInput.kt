package dev.grabline.app.browser

import java.net.URLEncoder

/** Turns what a person types into an address bar into a web address or a search. */
object AddressInput {
    /** Search engines offered in Settings, by stored value. */
    val SEARCH_ENGINES = linkedMapOf(
        "duckduckgo" to "https://duckduckgo.com/?q=",
        "google" to "https://www.google.com/search?q=",
        "bing" to "https://www.bing.com/search?q=",
    )
    const val DEFAULT_ENGINE = "duckduckgo"

    private val web = Regex("""^https?://[^\s/?#]+\S*$""", RegexOption.IGNORE_CASE)

    // host[:port][/path?query#part]; the host is checked separately.
    private val bare = Regex("""^([^\s/?#:@]+)(:\d{1,5})?([/?#]\S*)?$""")
    private val label = Regex("""^[\p{L}\p{N}]([\p{L}\p{N}\-]*[\p{L}\p{N}])?$""")
    private val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /** Endings that are far more often a file name than a site ("report.pdf", "main.py"). */
    private val fileEndings = setOf(
        "pdf", "zip", "txt", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "jpg", "jpeg", "png", "gif", "webp",
        "mp3", "mp4", "mkv", "avi", "exe", "apk", "rar", "iso", "epub", "csv", "json", "html", "htm", "js", "torrent",
    )

    /** The address in [text], or null when it reads as words to search for. Only http and https are addresses. */
    fun address(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        if (web.matches(t)) return t
        val m = bare.matchEntire(t) ?: return null
        val host = m.groupValues[1].removeSuffix(".")
        val port = m.groupValues[2]
        if (port.isNotEmpty() && port.drop(1).toInt() !in 1..65535) return null
        val rest = m.groupValues[3]
        ipv4.matchEntire(host)?.let { ip ->
            return if (ip.groupValues.drop(1).all { it.toInt() <= 255 }) "http://$host$port$rest" else null
        }
        // A name without a dot is a word, except this phone itself or a name with a port ("nas:8080").
        val labels = host.split('.')
        if (labels.any { !label.matches(it) || it.length > 63 }) return null
        if (labels.size == 1) return if (host.equals("localhost", true) || port.isNotEmpty()) "http://$host$port$rest" else null
        val ending = labels.last().lowercase()
        if (ending.length < 2 || ending.all { it.isDigit() }) return null
        if (rest.isEmpty() && port.isEmpty() && labels.size == 2 && ending in fileEndings) return null
        return "https://$host$port$rest"
    }

    fun searchUrl(query: String, engine: String): String =
        (SEARCH_ENGINES[engine] ?: SEARCH_ENGINES.getValue(DEFAULT_ENGINE)) + URLEncoder.encode(query.trim(), "UTF-8")

    /** What the address bar opens: the address, or a search for the text. */
    fun resolve(text: String, engine: String): String = address(text) ?: searchUrl(text, engine)

    /** "example.com" for display: no scheme, no www. */
    fun displayHost(url: String): String = host(url).removePrefix("www.").ifEmpty { url }

    /** The lower-case host of a web address, "" when there is none. */
    fun host(url: String): String {
        val m = Regex("""^https?://(?:[^/?#@]*@)?(\[[^\]]+]|[^/?#:]+)""", RegexOption.IGNORE_CASE).find(url) ?: return ""
        return m.groupValues[1].lowercase().removeSuffix(".")
    }
}
