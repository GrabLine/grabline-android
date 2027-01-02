package dev.grabline.app.browser

import dev.grabline.app.engine.BrowserUserAgent
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/** The browser's cookies and name, read at the moment they are needed. Nothing here is ever stored or logged. */
interface BrowserSession {
    /** The Cookie header the browser would send to [url], or null. */
    fun cookiesFor(url: String): String?

    /** A Set-Cookie line that [url] answered with. */
    fun save(url: String, setCookie: String)

    /** Cookies of [url] in the Netscape file format yt-dlp reads, or null when the browser has none. */
    fun cookieFile(url: String): String?

    val userAgent: String?

    object None : BrowserSession {
        override fun cookiesFor(url: String): String? = null
        override fun save(url: String, setCookie: String) = Unit
        override fun cookieFile(url: String): String? = null
        override val userAgent: String? = null
    }
}

/**
 * Makes a download look like the browser tab it was started from. It runs once per hop of a redirect (a network
 * interceptor), and asks for the cookies of that hop's address only: a sign-in on one site is never sent to another.
 */
class BrowserVisitInterceptor(private val session: BrowserSession, private val pageUrl: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        val b = request.newBuilder().removeHeader("Cookie").removeHeader("Referer")
        session.cookiesFor(url)?.takeIf { it.isNotBlank() }?.let { b.header("Cookie", it) }
        // The site refused the browser's name and is asked under the app's own: no page sent us then.
        if (!BrowserUserAgent.isOwn(request)) {
            session.userAgent?.let { b.header("User-Agent", it) }
            referer(pageUrl, url)?.let { b.header("Referer", it) }
        }
        val response = chain.proceed(b.build())
        response.headers("Set-Cookie").forEach { session.save(url, it) }
        return response
    }

    companion object {
        private val origin = Regex("""^(https?)://(?:[^/?#@]*@)?([^/?#]+)""", RegexOption.IGNORE_CASE)

        /**
         * What browsers send: the whole page address to the same origin, only the origin to others, nothing from a
         * secure page to an insecure address.
         */
        fun referer(pageUrl: String, target: String): String? {
            val from = origin.find(pageUrl) ?: return null
            val to = origin.find(target) ?: return null
            val scheme = from.groupValues[1].lowercase()
            val host = from.groupValues[2].lowercase()
            if (scheme == "https" && to.groupValues[1].lowercase() != "https") return null
            val site = "$scheme://$host"
            if (site != to.groupValues[1].lowercase() + "://" + to.groupValues[2].lowercase()) return "$site/"
            val rest = pageUrl.substring(from.range.last + 1).substringBefore('#').ifEmpty { "/" }
            // A header can't carry other characters; the origin is enough then.
            return if (rest.all { it.code in 33..126 }) site + rest else "$site/"
        }
    }
}

/** [client] for a job started from the browser page [pageUrl], or [client] itself for any other job. */
fun OkHttpClient.forVisit(session: BrowserSession, pageUrl: String?): OkHttpClient =
    if (pageUrl == null) this else newBuilder().addNetworkInterceptor(BrowserVisitInterceptor(session, pageUrl)).build()
