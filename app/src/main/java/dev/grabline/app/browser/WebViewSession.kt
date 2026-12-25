package dev.grabline.app.browser

import android.webkit.CookieManager
import android.webkit.WebSettings
import android.content.Context
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature

/** The built-in browser's cookies. A phone without a working WebView simply has none. */
class WebViewSession(context: Context) : BrowserSession {
    private val app = context.applicationContext
    private val manager: CookieManager? get() = runCatching { CookieManager.getInstance() }.getOrNull()

    override fun cookiesFor(url: String): String? = runCatching { manager?.getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() }

    override fun save(url: String, setCookie: String) {
        runCatching { manager?.setCookie(url, setCookie) }
    }

    override fun cookieFile(url: String): String? = runCatching {
        val m = manager ?: return null
        if (WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO)) {
            CookieFile.fromSetCookies(url, CookieManagerCompat.getCookieInfo(m, url))
        } else {
            CookieFile.fromHeader(url, m.getCookie(url))
        }
    }.getOrNull()

    /** The browser's name, without the marks that say "embedded view" (some sites turn those away). */
    override val userAgent: String? by lazy { runCatching { plain(WebSettings.getDefaultUserAgent(app)) }.getOrNull() }

    companion object {
        fun plain(userAgent: String): String = userAgent.replace("; wv)", ")").replace(Regex("""\sVersion/\d+\.\d+(?=\s)"""), "")

        /** The same browser on a computer, for "Desktop site". */
        fun desktop(userAgent: String): String =
            plain(userAgent).replace(Regex("""\([^)]*Android[^)]*\)"""), "(X11; Linux x86_64)").replace(" Mobile ", " ")
    }
}

/** Writes cookies in the Netscape file format yt-dlp reads. */
object CookieFile {
    private const val HEADER = "# Netscape HTTP Cookie File\n"

    /** [lines] are Set-Cookie style ("name=value; domain=.site.com; path=/; secure"). */
    fun fromSetCookies(url: String, lines: List<String>, now: Long = System.currentTimeMillis()): String? {
        val host = AddressInput.host(url)
        val rows = lines.mapNotNull { line ->
            val parts = line.split(';').map { it.trim() }
            val (name, value) = pair(parts.first()) ?: return@mapNotNull null
            val attributes = parts.drop(1).associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim() }
            val domain = attributes["domain"].orEmpty().lowercase()
            row(domain.ifEmpty { host }, domain.isNotEmpty(), attributes["path"].orEmpty().ifEmpty { "/" }, "secure" in attributes, now, name, value)
        }
        return file(rows)
    }

    /** From a plain Cookie header, which does not say more than names and values. */
    fun fromHeader(url: String, header: String?, now: Long = System.currentTimeMillis()): String? {
        val host = AddressInput.host(url)
        val secure = url.startsWith("https://", true)
        return file(header.orEmpty().split(';').mapNotNull { part -> pair(part.trim())?.let { (n, v) -> row(host, false, "/", secure, now, n, v) } })
    }

    private fun pair(text: String): Pair<String, String>? {
        val name = text.substringBefore('=', "").trim()
        val value = text.substringAfter('=', "").trim()
        // A tab or line break would let one cookie write another line of the file.
        if (name.isEmpty() || (name + value).any { it.code < 32 }) return null
        return name to value
    }

    private fun row(domain: String, sub: Boolean, path: String, secure: Boolean, now: Long, name: String, value: String): String? {
        if (domain.isEmpty() || (domain + path).any { it.code <= 32 }) return null
        val host = if (sub && !domain.startsWith(".")) ".$domain" else domain
        // Every cookie gets a day: the file lives for one run, and a session cookie without a time could be dropped.
        val expires = now / 1000 + 86_400
        return listOf(host, bool(host.startsWith(".")), path, bool(secure), expires, name, value).joinToString("\t")
    }

    private fun bool(b: Boolean) = if (b) "TRUE" else "FALSE"

    private fun file(rows: List<String?>): String? = rows.filterNotNull().takeIf { it.isNotEmpty() }?.joinToString("\n", HEADER, "\n")
}
