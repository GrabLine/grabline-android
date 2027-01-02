package dev.grabline.app.engine.torrent

import dev.grabline.app.engine.TokenBucket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebSeedsTest {
    private val a = ByteArray(2500) { (it * 7).toByte() }
    private val b = ByteArray(1500) { (it * 3).toByte() }
    private val all = a + ByteArray(100) + b
    private val server = MockWebServer()
    @Volatile private var spoil = false
    private val seeds = WebSeeds(OkHttpClient(), TokenBucket({ System.currentTimeMillis() }), Dispatchers.IO)

    /** Three files (one padding) cut into pieces of 1000 bytes. */
    private inner class Store(override val seeds: List<String>, private val left: Set<Int> = emptySet()) : PieceStore {
        val got = ConcurrentHashMap<Int, ByteArray>()
        override val pieceLength = 1000
        override val count = (all.size + 999) / 1000
        override val singleFile = false
        private val files = listOf(Triple("Show/a b.bin", 0, 2500), Triple("Show/.pad/100", 2500, 100), Triple("Show/b.bin", 2600, 1500))
        private fun range(p: Int) = p * 1000 until minOf(all.size, (p + 1) * 1000)
        override fun wants(piece: Int) = !got.containsKey(piece) && piece !in left
        override fun parts(piece: Int) = files.mapNotNull { (path, at, size) ->
            val r = range(piece)
            val from = maxOf(r.first, at)
            val to = minOf(r.last + 1, at + size)
            if (from >= to) null else PiecePart(path, (from - at).toLong(), to - from, ".pad" in path)
        }
        override fun matches(piece: Int, bytes: ByteArray) = bytes.contentEquals(all.sliceArray(range(piece)))
        override fun give(piece: Int, bytes: ByteArray) { got[piece] = bytes }
    }

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path!!.startsWith("/seed/")) return MockResponse().setResponseCode(302).setHeader("Location", "/real/" + request.path!!.removePrefix("/seed/"))
                val body = when (request.path) { "/real/Show/a%20b.bin" -> a; "/real/Show/b.bin" -> b; else -> return MockResponse().setResponseCode(404) }
                val (from, to) = Regex("bytes=(\\d+)-(\\d+)").find(request.getHeader("Range")!!)!!.destructured
                val part = body.copyOfRange(from.toInt(), to.toInt() + 1)
                if (spoil) part[0] = (part[0] + 1).toByte()
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${body.size}").setBody(Buffer().write(part))
            }
        }
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    private fun feedUntil(store: Store, done: () -> Boolean) = runBlocking {
        val job = launch { seeds.feed(store) }
        withTimeout(10_000) { while (!done()) delay(20) }
        seeds.stop()
        job.cancelAndJoin()
    }

    @Test fun everyPieceArrivesAcrossFilesPaddingAndRedirects() {
        val store = Store(listOf("http://localhost:${server.port}/seed/"))
        feedUntil(store) { store.got.size == store.count }
        assertArrayEquals(all, store.got.toSortedMap().values.fold(ByteArray(0)) { x, y -> x + y })
    }

    @Test fun piecesOfFilesLeftOutAreNotFetched() {
        val store = Store(listOf("http://localhost:${server.port}/real/"), left = setOf(0, 1))
        feedUntil(store) { store.got.size == store.count - 2 }
        assertEquals(setOf(2, 3, 4), store.got.keys.toSet())
    }

    @Test fun aServerWithWrongContentsIsGivenUp() = runBlocking {
        spoil = true
        val store = Store(listOf("http://localhost:${server.port}/real/"))
        withTimeout(20_000) { seeds.feed(store) } // ends by itself
        assertTrue(store.got.isEmpty())
    }

    @Test fun addresses() {
        fun at(seed: String, path: String, single: Boolean = false) = WebSeeds.address(seed, path, single)?.toString()
        assertEquals("https://x.org/download/Show/a%20b%3F.mp3", at("https://x.org/download/", "Show/a b?.mp3"))
        assertEquals("https://x.org/file.iso", at("https://x.org/file.iso", "other.iso", single = true))
        assertEquals("https://x.org/dir/file.iso", at("https://x.org/dir/", "file.iso", single = true))
        assertEquals("https://x.org/dir/Show/a", at("https://x.org/dir", "Show/a"))
        assertNull(at("https://x.org/dir/", "../secret"))
        assertNull(at("http://x.org/dir/", "a"))
    }
}
