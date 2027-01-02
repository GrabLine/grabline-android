package dev.grabline.app.engine.torrent

import dev.grabline.app.engine.TokenBucket
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** A stretch of one file inside a piece. */
data class PiecePart(val path: String, val offset: Long, val size: Int, val pad: Boolean)

/** The pieces of a running torrent, for [WebSeeds]. */
interface PieceStore {
    /** The HTTPS addresses the torrent names as web seeds. */
    val seeds: List<String>
    val count: Int
    val pieceLength: Int
    /** One file without a folder: a web seed's address may then be the file itself. */
    val singleFile: Boolean

    /** The piece belongs to a wanted file and is still missing. */
    fun wants(piece: Int): Boolean
    fun parts(piece: Int): List<PiecePart>
    fun matches(piece: Int, bytes: ByteArray): Boolean
    fun give(piece: Int, bytes: ByteArray)
}

/**
 * Downloads a torrent's pieces from its HTTPS web seeds (BEP 19). libtorrent does this itself for HTTP, but for HTTPS
 * it needs a list of certificate authorities that it cannot find on Android, and it refuses every server. Here the
 * connection is the app's own, checked as any other, and each piece is checked against the torrent's hash.
 */
internal class WebSeeds(private val client: OkHttpClient, private val bucket: TokenBucket, private val io: CoroutineDispatcher) {
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    /** Where a file was found after redirects, so that not every piece asks the way again. */
    private val found = ConcurrentHashMap<HttpUrl, HttpUrl>()
    @Volatile private var stopped = false

    /** Ends requests under way, so that the coroutine of [feed] can end at once. */
    fun stop() {
        stopped = true
        calls.forEach { it.cancel() }
    }

    /** Runs until it is cancelled, or no web seed is of use. Never throws for a server's fault. */
    suspend fun feed(store: PieceStore) {
        val failures = ConcurrentHashMap<String, Int>()
        val given = ConcurrentHashMap<Int, Int>()
        fun usable() = store.seeds.filter { (failures[it] ?: 0) < MAX_FAILURES }
        if (store.pieceLength > MAX_PIECE) return
        val workers = (MEMORY / store.pieceLength).coerceIn(1, MAX_WORKERS)
        while (usable().isNotEmpty()) {
            coroutineScope {
                val todo = Channel<Int>()
                repeat(workers) {
                    launch {
                        for (piece in todo) {
                            val seed = usable().let { if (it.isEmpty()) null else it[piece % it.size] } ?: continue
                            // A peer may have brought it meanwhile, or the user left its file out.
                            if (!store.wants(piece)) continue
                            try {
                                val bytes = piece(store, seed, piece)
                                if (!store.matches(piece, bytes)) throw IOException("The piece does not match")
                                currentCoroutineContext().ensureActive()
                                given.merge(piece, 1, Int::plus)
                                store.give(piece, bytes)
                                failures.remove(seed)
                            } catch (e: IOException) {
                                currentCoroutineContext().ensureActive()
                                failures.merge(seed, 1, Int::plus)
                                delay(RETRY_MS)
                            }
                        }
                    }
                }
                for (piece in 0 until store.count) {
                    if (usable().isEmpty()) break
                    // Given twice and still missing: the library will not have it from here.
                    if ((given[piece] ?: 0) < 2 && store.wants(piece)) todo.send(piece)
                }
                todo.close()
            }
            delay(PASS_MS)
        }
    }

    private suspend fun piece(store: PieceStore, seed: String, piece: Int): ByteArray {
        val parts = store.parts(piece)
        val out = ByteArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            // Padding is never on the server: it is zeros.
            if (!part.pad && part.size > 0) {
                val address = address(seed, part.path, store.singleFile) ?: throw IOException("Not an address")
                read(address, part.offset, part.size, out, at)
            }
            at += part.size
        }
        return out
    }

    private suspend fun read(address: HttpUrl, from: Long, size: Int, into: ByteArray, at: Int) = withContext(io) {
        val request = Request.Builder().url(found[address] ?: address).header("Accept-Encoding", "identity")
            .header("Range", "bytes=$from-${from + size - 1}").build()
        val call = client.newCall(request)
        calls += call
        try {
            if (stopped) throw CancellationException("stopped")
            call.execute().use { r ->
                val right = r.code == 206 && r.header("Content-Range").orEmpty().startsWith("bytes $from-") ||
                    r.code == 200 && from == 0L
                val body = r.body
                if (!right || body == null) throw IOException("HTTP ${r.code}")
                found[address] = r.request.url
                val stream = body.byteStream()
                var done = 0
                while (done < size) {
                    val n = stream.read(into, at + done, minOf(CHUNK, size - done))
                    if (n < 0) throw IOException("Ended early")
                    bucket.acquire(n)
                    done += n
                }
            }
        } catch (e: IOException) {
            found.remove(address)
            throw e
        } finally {
            calls -= call
        }
    }

    companion object {
        private const val MAX_FAILURES = 5
        private const val MAX_WORKERS = 4
        private const val MEMORY = 16 * 1024 * 1024
        private const val MAX_PIECE = 32 * 1024 * 1024
        private const val CHUNK = 32 * 1024
        private const val RETRY_MS = 1_000L
        private const val PASS_MS = 5_000L

        /** The address of [path] on [seed]: a seed ending in a slash is a folder, any other is the single file itself. */
        fun address(seed: String, path: String, singleFile: Boolean): HttpUrl? {
            val base = seed.trim().toHttpUrlOrNull()?.takeIf { it.isHttps || it.host == "localhost" } ?: return null
            if (singleFile && !seed.trim().endsWith("/")) return base
            // A file inside a torrent may not lead out of the web seed's folder.
            val names = path.replace('\\', '/').split('/').filter { it.isNotEmpty() }
            if (names.isEmpty() || names.any { it == ".." || it == "." }) return null
            val folder = if (base.pathSegments.last().isEmpty()) base else base.newBuilder().addPathSegment("").build()
            return folder.newBuilder().apply { names.forEach { addPathSegment(it) } }.build()
        }
    }
}
