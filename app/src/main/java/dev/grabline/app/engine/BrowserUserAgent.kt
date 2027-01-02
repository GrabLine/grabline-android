package dev.grabline.app.engine

import dev.grabline.app.BuildConfig
import java.util.Collections
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Many sites and CDNs refuse a download whose User-Agent is not a browser's (HTTP 403, or an HTML page instead of the
 * file). Downloads and link checks identify as an ordinary mobile browser, as download managers do.
 * A request that already carries its own User-Agent is left alone.
 *
 * A few sites (SourceForge, W3C) do the opposite: they refuse what only claims to be a browser, and serve a download
 * tool that says so. A first question that is refused is asked once more under the app's own name, and the site is
 * remembered for the parts that follow.
 */
object BrowserUserAgent : Interceptor {
    const val VALUE = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    const val OWN = "GrabLine/${BuildConfig.VERSION_NAME} (Android; +https://grabline.github.io)"

    private val wantsOwnName: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /**
     * Servers whose rules ask programs to say who they are and to keep to a few connections ([POLITE_CONNECTIONS]).
     * Wikimedia answers anything else with HTTP 429 for ten minutes.
     */
    fun asksForNames(host: String?): Boolean = host != null && listOf("wikimedia.org", "wikipedia.org").any { host == it || host.endsWith(".$it") }
    const val POLITE_CONNECTIONS = 2

    fun isOwn(request: Request): Boolean = request.header("User-Agent") == OWN

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("User-Agent") != null) return chain.proceed(request)
        val own = request.newBuilder().header("User-Agent", OWN).build()
        val site = "${request.url.host}:${request.url.port}"
        if (site in wantsOwnName || asksForNames(request.url.host)) return chain.proceed(own)
        val first = chain.proceed(request.newBuilder().header("User-Agent", VALUE).build())
        if (first.code != 403 || !isFirstQuestion(request)) return first
        first.close()
        return chain.proceed(own).also { if (it.isSuccessful) wantsOwnName += site }
    }

    /** A 403 in the middle of a download means "slow down", and asking twice would not help. */
    private fun isFirstQuestion(request: Request): Boolean = request.method in setOf("GET", "HEAD") &&
        request.header("Range").let { it == null || it == "bytes=0-0" }
}
