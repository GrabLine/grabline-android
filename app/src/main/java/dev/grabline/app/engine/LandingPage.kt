package dev.grabline.app.engine

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Finds the file behind a "your download will start shortly" page. Mirror lists, file hosts and picture hosts answer a
 * download link with a small web page that leads on to the file. The PC app reads the same pages (app/core/landing.py).
 */
object LandingPage {
    /** The lengths are limited so that a broken page cannot keep the search busy. */
    private val tag = Regex("""<(a|meta)\b((?:[^<>"']|"[^"]{0,4096}"|'[^']{0,4096}'){0,8192}+)>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""([\w:-]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?""")
    private val refresh = Regex("""^\s*[\d.]+\s*[;,]\s*url\s*=\s*['"]?([^'"]+).*""", RegexOption.IGNORE_CASE)
    /** A script that sends the browser on to an address written out in the page. */
    private val goesTo = Regex("""(?:window\.|document\.|self\.|top\.)?location(?:\.href)?\s*=\s*(['"])([^'"\s]+)\1""")
    private val fileEnding = Regex("""\.(?!html?$|php$|aspx?$|jsp$)[a-z0-9]{1,8}$""", RegexOption.IGNORE_CASE)
    private val button = Regex("""(?:btn[-_]?)?download(?:[-_]?(?:btn|button|link|file))?""", RegexOption.IGNORE_CASE)
    private val trackFile = Regex(""""fileUrl":"(https:[^"]+)"""")
    /** Their pages show one picture and name its address for link previews. */
    private val pictureHosts = listOf("imgur.com", "ibb.co", "postimg.cc", "postimg.org", "flickr.com", "flic.kr")
    private val pageTypes = setOf("text/html", "application/xhtml+xml")

    /** Links of a page that are asked about before giving up on it. */
    private const val MAX_LINKS = 3
    /** Enough for any "your download starts soon" page, and never a whole file. */
    private const val MAX_PAGE_BYTES = 2_000_000L
    /** A server that sends a byte now and then must not hold a download slot. */
    private const val CALL_SECONDS = 20L

    private class Tag(val name: String, val attributes: Map<String, String>)

    fun isPage(r: Response): Boolean {
        val disposition = r.header("Content-Disposition").orEmpty().lowercase()
        if ("attachment" in disposition || "filename" in disposition) return false
        return r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase() in pageTypes
    }

    /** Where [page] says its file is, the surest address first. */
    fun links(page: String, url: HttpUrl): List<String> {
        val tags = tags(page)
        val wanted = nameOf(url)
        val namesFile = fileEnding.containsMatchIn(url.encodedPath)
        val forwards = ArrayList<String>()
        val mirrors = ArrayList<String>()
        val pictures = ArrayList<String>()
        val hasVideo = "<video" in page.lowercase() || tags.any { it.attributes["property"]?.startsWith("og:video") == true }
        for (t in tags) {
            val property = t.attributes["property"].orEmpty().lowercase()
            when {
                t.name == "a" -> t.attributes["href"]?.let { href ->
                    if (namesFile && url.resolve(href)?.let(::nameOf) == wanted) mirrors += href
                }
                t.attributes["http-equiv"].orEmpty().lowercase() == "refresh" ->
                    refresh.matchEntire(t.attributes["content"].orEmpty())?.let { forwards += it.groupValues[1] }
                // Imgur adds ?fb for a cropped preview; the picture is without it.
                property == "og:image" && !hasVideo && pictureHosts.any { url.isHost(it) } ->
                    pictures += t.attributes["content"].orEmpty().removeSuffix("?fb")
            }
        }
        val tracks = if (!url.isHost("freemusicarchive.org")) emptyList() else
            trackFile.findAll(page).map { it.groupValues[1].replace("\\/", "/") }.toSet().takeIf { it.size == 1 }.orEmpty()
        // A page with a video is for the video engine, unless it clearly leads to a file.
        val guesses = if (hasVideo) emptyList() else buttons(tags) + scripted(page, url)
        return (forwards + mirrors + (if (pictures.isEmpty()) emptyList() else buttons(tags) + pictures.take(1)) + tracks + guesses)
            .mapNotNull { url.resolve(it.trim())?.newBuilder()?.fragment(null)?.build() }
            .filter { it != url.newBuilder().fragment(null).build() }
            .map { it.toString() }.distinct()
    }

    /** The page's download button, when it has exactly one. */
    private fun buttons(tags: List<Tag>): List<String> = tags
        .filter { it.name == "a" && ("download" in it.attributes || button.matches(it.attributes["id"].orEmpty())) }
        .mapNotNull { it.attributes["href"]?.takeIf(String::isNotBlank) }.distinct().takeIf { it.size == 1 }.orEmpty()

    /** Where the page's script goes by itself. Only within the same site: scripts also lead to adverts. */
    private fun scripted(page: String, url: HttpUrl): List<String> {
        if (!page.contains("download", ignoreCase = true)) return emptyList()
        val site = url.host.removePrefix("www.")
        return goesTo.findAll(page).map { it.groupValues[2] }.filter { url.resolve(it)?.isHost(site) == true }.toList()
    }

    private fun withoutComments(page: String) = page.split("<!--")
        .mapIndexed { i, piece -> if (i == 0) piece else piece.substringAfter("-->", "") }.joinToString("")

    private fun tags(page: String): List<Tag> = tag.findAll(withoutComments(page)).map { m ->
        Tag(
            m.groupValues[1].lowercase(),
            attribute.findAll(m.groupValues[2]).associate { a ->
                a.groupValues[1].lowercase() to unescape(a.groupValues[2].ifEmpty { a.groupValues[3].ifEmpty { a.groupValues[4] } })
            },
        )
    }.toList()

    private fun unescape(text: String) =
        text.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&#x2F;", "/").replace("&amp;", "&").replace("&#38;", "&")

    private fun nameOf(url: HttpUrl) = url.pathSegments.last()
    private fun HttpUrl.isHost(name: String) = host == name || host.endsWith(".$name")

    /**
     * The address of the file [url]'s page leads to, or null. Blocking, for a limited time. A link may lead to one more
     * page of the same kind. The page chooses these addresses, so none may lead into the phone's own link.
     */
    fun follow(client: OkHttpClient, url: String): String? = follow(
        client.newBuilder().callTimeout(CALL_SECONDS, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
            val address = chain.connection()?.socket()?.inetAddress
            if (address?.isLinkLocalAddress == true) throw IOException("A page led to a link-local address")
            chain.proceed(chain.request())
        }.build(),
        url, again = true,
    )

    private fun follow(client: OkHttpClient, url: String, again: Boolean): String? {
        val (page, at) = read(client, url) ?: return null
        for (link in links(page, at).take(MAX_LINKS)) {
            when (ask(client, link)) {
                true -> return link
                false -> if (again) follow(client, link, again = false)?.let { return it }
                null -> Unit
            }
        }
        return null
    }

    /** True when [url] is a file, false for a page, null when it does not answer properly. */
    private fun ask(client: OkHttpClient, url: String): Boolean? = try {
        client.newCall(Request.Builder().url(url).header("Accept-Encoding", "identity").build()).execute().use { r ->
            if (r.isSuccessful) !isPage(r) else null
        }
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun read(client: OkHttpClient, url: String): Pair<String, HttpUrl>? = try {
        val at = url.toHttpUrlOrNull()
        if (at == null) null else client.newCall(Request.Builder().url(at).build()).execute().use { r ->
            if (!r.isSuccessful || !isPage(r)) return@use null
            val source = r.body!!.source()
            source.request(MAX_PAGE_BYTES)
            source.buffer.readUtf8(minOf(source.buffer.size, MAX_PAGE_BYTES)) to r.request.url
        }
    } catch (e: IOException) {
        null
    }
}
