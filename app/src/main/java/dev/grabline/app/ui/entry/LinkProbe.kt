package dev.grabline.app.ui.entry

import dev.grabline.app.engine.LandingPage
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Asks the server whether a link that looks like a web page is really a file.
 * Real download links often have no extension or an unknown one (`/get/12345`, `tool.v2`).
 */
fun interface LinkProbe {
    /** True when the server serves a file at [url]; false for a page or when the server can't be reached. */
    suspend fun isFile(url: String): Boolean

    companion object {
        /** Never probes: every link keeps its extension-based kind. */
        val None = LinkProbe { false }
    }
}

/**
 * Probes with HEAD, falling back to a one-byte ranged GET when the server refuses HEAD. A page that only leads on to a
 * file counts as that file: the download finds it the same way.
 */
class HttpLinkProbe(client: OkHttpClient = OkHttpClient()) : LinkProbe {
    private val http = client.newBuilder()
        .addInterceptor(dev.grabline.app.engine.BrowserUserAgent)
        .followRedirects(true)
        .followSslRedirects(true)
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** [final] when another way of asking cannot change the answer. */
    private class Answer(val final: Boolean, val file: Boolean, val page: Boolean)

    override suspend fun isFile(url: String): Boolean = withContext(Dispatchers.IO) {
        val answer = answer(url) ?: return@withContext false
        answer.file || answer.page && runInterruptible { LandingPage.follow(http, url) } != null
    }

    private fun answer(url: String): Answer? {
        val head = try {
            Request.Builder().url(url).head().build()
        } catch (e: IllegalArgumentException) {
            return null
        }
        ask(head)?.takeIf { it.final }?.let { return it }
        // Some servers answer only the question a browser asks: no HEAD, or no part of a file.
        val plain = head.newBuilder().get().build()
        val ranged = ask(plain.newBuilder().header("Range", "bytes=0-0").build())
        return if (ranged == null || ranged.final) ranged else ask(plain)
    }

    /** What the server said, or null when it could not be reached in time. */
    private fun ask(request: Request): Answer? = try {
        http.newCall(request).execute().use { r ->
            val disposition = r.header("Content-Disposition").orEmpty().lowercase()
            val type = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
            val attached = "attachment" in disposition || "filename" in disposition
            val page = !attached && type in PAGE_TYPES
            Answer(r.isSuccessful || r.code in GONE, r.isSuccessful && (attached || type != null && !page), r.isSuccessful && page)
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TIMEOUT_SECONDS = 6L
        val GONE = setOf(404, 410)
        val PAGE_TYPES = setOf("text/html", "application/xhtml+xml")
    }
}
