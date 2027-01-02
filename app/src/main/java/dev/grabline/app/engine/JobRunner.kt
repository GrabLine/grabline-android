package dev.grabline.app.engine

import dev.grabline.app.browser.BrowserSession
import dev.grabline.app.browser.forVisit
import dev.grabline.app.data.PhoneJobDao
import dev.grabline.app.data.PhoneJobRow
import dev.grabline.app.data.PhoneSegmentRow
import dev.grabline.app.ui.entry.LinkKind
import dev.grabline.app.engine.cloud.CloudText
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.GzipSource
import okio.buffer

/** Everything a runner needs from the engine. */
internal class Env(
    val dao: PhoneJobDao,
    val client: OkHttpClient,
    val storage: PhoneStorage,
    val bucket: TokenBucket,
    val clock: () -> Long,
    val io: CoroutineDispatcher,
    val minSegment: Long,
    val backoffBaseMs: Long,
    val random: Random,
    /** False once the phone has no network; a runner then waits for it instead of failing. */
    val online: () -> Boolean = { true },
    /** How long a runner out of retries waits for Android to report the network gone. */
    val networkGraceMs: Long = 3_000,
    val session: BrowserSession = BrowserSession.None,
    /** Which job holds which torrent (by info hash): the library knows a torrent only once, however often it is added. */
    val torrentOwners: MutableMap<String, Long> = HashMap(),
    val onSpeed: (Long, Long) -> Unit,
)

private class Permanent(val text: String, val keepScratch: Boolean = false) : IOException(text)
private class Changed : IOException("file changed")
private class RangesIgnored : IOException("ranges ignored")
/** A 206 that is not the part we asked for. */
private class WrongPart : IOException("wrong part")
private class Pushback(val code: Int, val retryAfterMs: Long?) : IOException("pushback $code")
/** The server itself failed (5xx): worth another try, but no fault of the phone's connection. */
private class ServerError(val code: Int) : IOException("HTTP $code")
/** The phone lost its network: not the server's fault, so it does not use up the retries. */
private class Offline : IOException("offline")

internal class Probe(
    val size: Long?,
    val ranges: Boolean,
    val etag: String?,
    val lastModified: String?,
    val disposition: String? = null,
    val contentType: String? = null,
    val finalUrl: String? = null,
) {
    val validator: String? get() = etag ?: lastModified
}

internal class Seg(val idx: Int, val start: Long, var end: Long, var pos: Long, var done: Long) {
    var owned = false
}

/** The byte ranges of one job. Every access is under the plan's lock. */
internal class SegmentPlan(initial: List<Seg>, private val minSeg: Long) {
    private val segs = initial.toMutableList()
    private var nextIdx = (initial.maxOfOrNull { it.idx } ?: -1) + 1

    /** An unowned unfinished range, else the tail half of the biggest owned one (work stealing). */
    @Synchronized fun acquire(allowSteal: Boolean): Seg? {
        segs.firstOrNull { !it.owned && it.pos < it.end }?.let { it.owned = true; return it }
        if (!allowSteal) return null
        val victim = segs.filter { it.owned && it.end != Long.MAX_VALUE }.maxByOrNull { it.end - it.pos } ?: return null
        val remaining = victim.end - victim.pos
        if (remaining < 2 * minSeg) return null
        val mid = victim.pos + remaining / 2
        val stolen = Seg(nextIdx++, mid, victim.end, mid, mid).also { it.owned = true }
        victim.end = mid
        segs += stolen
        return stolen
    }

    @Synchronized fun range(s: Seg): Pair<Long, Long> = s.pos to s.end

    /** Bytes this worker may write now (0 = range finished or stolen). */
    @Synchronized fun claim(s: Seg, n: Int): Int {
        val a = minOf(n.toLong(), s.end - s.pos).toInt()
        if (a > 0) s.pos += a
        return a.coerceAtLeast(0)
    }

    @Synchronized fun wrote(s: Seg, n: Int) { s.done += n }
    @Synchronized fun release(s: Seg) { s.pos = s.done; s.owned = false }
    @Synchronized fun restart(s: Seg) { s.pos = s.start; s.done = s.start }
    @Synchronized fun finishUnknown(s: Seg) { s.end = s.done; s.pos = s.done }
    @Synchronized fun remaining(s: Seg) = s.end - s.pos
    @Synchronized fun isComplete() = segs.all { it.done >= it.end }
    @Synchronized fun totalDone() = segs.sumOf { it.done - it.start }
    @Synchronized fun snapshot(jobId: Long) = segs.map { PhoneSegmentRow(jobId, it.idx, it.start, it.end, it.done) }
    @Synchronized fun count() = segs.size
}

private class RunState(var cap: Int, var remembered: Int?) {
    val failures = AtomicInteger(0)
    /** Times the server said "slow down" (429/503/403 after data) with no data since; its own, larger budget. */
    val pushbacks = AtomicInteger(0)
    /** Every pushback ever, to tell whether a round of workers was turned away. */
    val pushbacksSeen = AtomicInteger(0)
    /** Replies that were not the part we asked for. */
    val wrongParts = AtomicInteger(0)
    @Volatile var lastCheckpoint = 0L
    var lastHalved = 0L
    var lastSampleAt = 0L
    var lastSampleBytes = 0L
    var speed = 0L
}

/** Downloads one job: probe, plan, fetch, verify, publish. Pausing or cancelling is done by cancelling this coroutine. */
internal class JobRunner(private val env: Env, private val id: Long, private val cfg: EngineConfig) {
    private val dao get() = env.dao
    private val budget = if (cfg.autoRetry < 0) Int.MAX_VALUE else cfg.autoRetry
    /**
     * A server that rate-limits is not a broken connection: being turned away gets three times the retry
     * budget and longer pauses, and any data that arrives starts it again (found on a real phone, where a
     * rate-limiting mirror made downloads fail as "The connection kept dropping").
     */
    private val pushbackBudget = if (budget == Int.MAX_VALUE) Int.MAX_VALUE else maxOf(budget * 3, 6)
    private var forceSingle = false
    private var client = env.client
    private val checkpointMutex = Mutex()
    private var state = RunState(1, null)

    suspend fun run() {
        var restarts = 0
        try {
            while (true) {
                try {
                    attempt()
                    return
                } catch (e: Changed) {
                    // In one piece there is nothing to fit together, so a file whose tag differs on every answer still arrives whole.
                    if (++restarts > 3) { if (forceSingle) throw Permanent(EngineText.CHANGING) else forceSingle = true }
                    resetProgress(EngineText.FILE_CHANGED)
                } catch (e: RangesIgnored) {
                    forceSingle = true
                    resetProgress(EngineText.NO_RESUME)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Permanent) {
            if (!e.keepScratch) env.storage.deleteScratch(id)
            fail(e.text)
        } catch (e: Offline) {
            // Keep the partial file and wait for the network. If it came back while this unwound,
            // queue the job again straight away (the network monitor has already looked at it).
            withContext(NonCancellable) {
                dao.moveIf(id, listOf("DOWNLOADING"), "WAITING_NETWORK", null, null)
                if (env.online()) dao.moveIf(id, listOf("WAITING_NETWORK"), "QUEUED", null, null)
            }
        } catch (e: FolderUnavailableException) {
            // The download is intact; hold it until the user picks another folder.
            withContext(NonCancellable) { dao.moveIf(id, listOf("DOWNLOADING"), "PAUSED", EngineText.FOLDER, null) }
        } catch (e: IOException) {
            fail(if (isNoSpace(e)) EngineText.OUT_OF_SPACE else EngineText.CONNECTION)
        } catch (e: Throwable) {
            fail(EngineText.UNEXPECTED)
        } finally {
            env.onSpeed(id, 0)
        }
    }

    private suspend fun fail(text: String) {
        withContext(NonCancellable) { dao.moveIf(id, listOf("DOWNLOADING"), "FAILED", null, text) }
    }

    private suspend fun resetProgress(notice: String) {
        env.storage.deleteScratch(id)
        dao.deleteSegments(id)
        dao.clearProgress(id)
        dao.saveProbe(id, null, null, null, false, notice)
    }

    private fun isNoSpace(e: IOException): Boolean {
        val m = e.message.orEmpty()
        return m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)
    }

    private fun backoff(n: Int): Long {
        val base = minOf(env.backoffBaseMs shl (n - 1).coerceIn(0, 10), 30_000L)
        return (base * (0.5 + env.random.nextDouble() * 0.5)).toLong().coerceAtLeast(1)
    }

    /**
     * Counts one failure with no progress; gives up when the budget is spent (rule 6).
     * Losing the network is not counted: every connection fails at once then, well before
     * Android reports the network gone, so the job is handed back to wait for it instead.
     */
    private suspend fun countFailure(cause: IOException? = null): Int {
        if (!env.online()) throw Offline()
        val n = state.failures.incrementAndGet()
        if (n > budget) {
            // Android reports a lost network a moment after the connections drop; wait for it.
            withTimeoutOrNull(env.networkGraceMs) { while (env.online()) delay(50) }
            if (!env.online()) throw Offline()
            // A server that limits downloads also cuts connections; "check your network" would mislead then.
            val text = when {
                state.pushbacksSeen.get() > 0 -> EngineText.PUSHBACK
                cause is ServerError -> EngineText.server(cause.code)
                cause is UnknownHostException || cause is ConnectException -> CloudText.UNREACHABLE
                else -> EngineText.CONNECTION
            }
            throw Permanent(text, keepScratch = true)
        }
        return n
    }

    private suspend fun <T> retrying(block: suspend () -> T): T {
        while (true) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Permanent) {
                throw e
            } catch (e: Pushback) {
                pushbackPause(e.retryAfterMs)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                delay(backoff(countFailure(e)))
            }
        }
    }

    /** A tag without quotes is malformed: Wikimedia sends those and then does not know them again in If-Range. */
    private fun strong(etag: String?) = etag?.trim()?.takeIf { it.length > 2 && it.startsWith('"') && it.endsWith('"') }

    private fun retryAfter(resp: Response): Long? =
        resp.header("Retry-After")?.trim()?.toLongOrNull()?.let { (it * 1000).coerceIn(0, 30_000) }

    /**
     * How the server packed the body although it was asked not to, or null for the plain file. Packed bytes never go
     * into the file (rule 1): a whole answer is unpacked on the way, a part of one is useless.
     */
    private fun packing(resp: Response): String? {
        val enc = resp.header("Content-Encoding")?.trim()?.lowercase()
        if (enc.isNullOrEmpty() || enc == "identity") return null
        if (enc != "gzip" && enc != "x-gzip") throw Permanent(EngineText.COMPRESSED)
        // A .tar.gz with this label is the file itself, not a packed copy of it.
        val path = resp.request.url.encodedPath.lowercase()
        val type = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        return if (GZIP_FILES.any { path.endsWith(it) } || type in GZIP_TYPES) null else enc
    }

    /** Runs a call that is cancelled when the coroutine is. */
    private suspend fun <T> execute(request: Request, use: suspend (Response) -> T): T {
        val call = client.newCall(request)
        return coroutineScope {
            val watcher = launch(env.io) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { use(it) }
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                throw e
            } finally {
                watcher.cancel()
            }
        }
    }

    /**
     * Asks for the first byte, which tells the size and whether the server can send parts. Some servers
     * refuse or garble that question but send the file itself without trouble, so they are asked plainly.
     */
    private suspend fun probe(url: String): Probe =
        (if (forceSingle) null else ask(url, ranged = true)) ?: checkNotNull(ask(url, ranged = false))

    /** Null when the server cannot answer a ranged question. */
    private suspend fun ask(url: String, ranged: Boolean): Probe? {
        val b = Request.Builder().url(url).header("Accept-Encoding", "identity")
        if (ranged) b.header("Range", "bytes=0-0")
        return execute(b.build()) { resp ->
            when (resp.code) {
                206 -> {
                    if (!ranged) throw Permanent(EngineText.WRONG_RANGE)
                    // Only the size is taken from here, so a server that sends another byte than the first
                    // (vimm.net sends the last) still counts: every later part is checked before it is written.
                    val cr = parseContentRange(resp.header("Content-Range")) ?: return@execute null
                    val size = cr.total.takeIf { packing(resp) == null }
                    Probe(
                        size, size != null, strong(resp.header("ETag")), resp.header("Last-Modified"),
                        resp.header("Content-Disposition"), resp.header("Content-Type"), resp.request.url.toString(),
                    )
                }
                200 -> {
                    Probe(
                        resp.body?.contentLength()?.takeIf { it >= 0 && packing(resp) == null },
                        false, strong(resp.header("ETag")), resp.header("Last-Modified"),
                        resp.header("Content-Disposition"), resp.header("Content-Type"), resp.request.url.toString(),
                    )
                }
                429, 503 -> throw Pushback(resp.code, retryAfter(resp))
                404, 410 -> throw Permanent(EngineText.NOT_FOUND)
                else -> when {
                    resp.code == 416 && EMPTY_FILE.matches(resp.header("Content-Range").orEmpty().trim()) ->
                        Probe(0, false, null, null)
                    ranged && resp.code in RANGE_REFUSALS -> null
                    resp.code == 401 || resp.code == 403 -> throw Permanent(EngineText.REFUSED)
                    resp.code in 400..499 -> throw Permanent(EngineText.server(resp.code))
                    else -> throw ServerError(resp.code)
                }
            }
        }
    }

    private fun sameFile(job: PhoneJobRow, p: Probe): Boolean = job.total == p.size && when {
        job.etag != null && p.etag != null -> job.etag == p.etag
        job.lastModified != null && p.lastModified != null -> job.lastModified == p.lastModified
        else -> false
    }

    private fun isPage(probe: Probe): Boolean =
        probe.contentType?.substringBefore(';')?.trim()?.lowercase() in PAGE_TYPES &&
            probe.disposition.orEmpty().let { "attachment" !in it.lowercase() && "filename" !in it.lowercase() }

    /** A sign-in or error page must not be saved under the name of the file that was asked for. */
    private fun checkNotAPage(job: PhoneJobRow, probe: Probe) {
        if (!isPage(probe)) return
        val expected = job.expectedType?.substringBefore(';')?.trim()?.lowercase()
        val fileExpected = (expected != null && expected !in PAGE_TYPES) || LinkKind.classify(job.url) == LinkKind.FILE
        if (fileExpected) throw Permanent(EngineText.PAGE_INSTEAD)
    }

    /** A name taken from the link is replaced by what the server says it is (Content-Disposition, redirect, type). */
    private suspend fun nameFromServer(job: PhoneJobRow, probe: Probe) {
        val better = if (job.name == fileNameFor(null, job.url)) {
            betterFileName(job.name, probe.disposition, probe.contentType, probe.finalUrl)
        } else {
            // The person or a PC chose this name: keep it, but a title without an extension opens in no app.
            withExtension(job.name, probe.disposition, probe.contentType, probe.finalUrl ?: job.url)
        }
        if (better != job.name) dao.rename(id, better)
    }

    private suspend fun attempt() {
        val job0 = dao.get(id) ?: return
        state = RunState(1, job0.connectionCap)
        client = env.client.forVisit(env.session, job0.pageUrl)
        var address = ShareLinks.direct(job0.url) ?: job0.url
        var probe = retrying { probe(address) }
        if (isPage(probe) && job0.expectedType?.substringBefore(';')?.trim()?.lowercase() !in PAGE_TYPES) {
            // "Your download will start shortly": go where that page leads.
            runInterruptible(env.io) { LandingPage.follow(client, address) }?.let { file ->
                address = file
                probe = retrying { probe(file) }
            }
        }
        checkNotAPage(job0, probe)
        nameFromServer(job0, probe)
        val scratch = env.storage.scratchFile(id)
        var segRows = dao.segments(id)
        val hadProgress = (job0.downloaded > 0 || segRows.isNotEmpty()) && scratch.exists()
        val canResume = probe.ranges && probe.size != null && probe.validator != null && !forceSingle
        var notice: String? = if (!canResume) EngineText.NO_RESUME else null
        var reset = !hadProgress && segRows.isNotEmpty()
        if (hadProgress) {
            if (!canResume) reset = true
            else if (!sameFile(job0, probe)) { reset = true; notice = EngineText.FILE_CHANGED }
        }
        if (reset) {
            scratch.delete(); dao.deleteSegments(id); dao.clearProgress(id); segRows = emptyList()
        }
        val total = probe.size
        val rangeMode = probe.ranges && total != null && !forceSingle

        // Rule 8: free space before starting.
        if (total != null) {
            val need = total - if (reset) 0 else dao.get(id)!!.downloaded
            val free = env.storage.freeBytes(job0.folderUri)
            if (need > free) throw Permanent(EngineText.needsSpace(need, free), keepScratch = true)
        }
        dao.saveProbe(id, total, probe.etag, probe.lastModified, rangeMode, notice)

        val polite = if (BrowserUserAgent.asksForNames(address.toHttpUrlOrNull()?.host)) BrowserUserAgent.POLITE_CONNECTIONS else Int.MAX_VALUE
        val cap = minOf(cfg.connectionsPerFile, job0.connectionCap ?: Int.MAX_VALUE, polite).coerceAtLeast(1)
        state.cap = if (rangeMode) cap else 1
        val plan = SegmentPlan(initialSegments(segRows, total, rangeMode, cap), env.minSegment)

        var finished = false
        RandomAccessFile(scratch, "rw").use { raf ->
            if (total != null && raf.length() != total) raf.setLength(total)
            try {
                runWorkers(Ctx(plan, raf, address, total, rangeMode, probe.validator))
                finish(plan, raf, total, job0)
                finished = true
            } finally {
                if (!finished) withContext(NonCancellable) { runCatching { checkpoint(plan, force = true) } }
            }
        }
        if (finished) scratch.delete() // after the file is closed (Windows can't delete an open file)
    }

    private fun initialSegments(rows: List<PhoneSegmentRow>, total: Long?, rangeMode: Boolean, cap: Int): List<Seg> {
        if (!rangeMode) return listOf(Seg(0, 0, total ?: Long.MAX_VALUE, 0, 0))
        if (rows.isNotEmpty()) return rows.map { Seg(it.idx, it.start, it.end, it.done, it.done) }
        val size = total!!
        if (size == 0L) return emptyList()
        val n = minOf(cap.toLong(), maxOf(1L, size / env.minSegment)).toInt().coerceAtLeast(1)
        val step = size / n
        return (0 until n).map { i ->
            val s = i * step
            Seg(i, s, if (i == n - 1) size else s + step, s, s)
        }
    }

    private class Ctx(
        val plan: SegmentPlan, val raf: RandomAccessFile, val url: String,
        val total: Long?, val rangeMode: Boolean, val validator: String?,
    )

    private suspend fun runWorkers(c: Ctx) {
        while (true) {
            val doneBefore = c.plan.totalDone()
            val pushedBefore = state.pushbacksSeen.get()
            coroutineScope {
                repeat(if (c.rangeMode) state.cap else 1) { i -> launch(env.io) { worker(c, i) } }
            }
            if (c.plan.isComplete()) return
            // Ranges left over with nobody to take them. Halving the connections ends workers while others
            // still bring data: that is progress, not a failure. A round the server turned away is a pushback.
            when {
                c.plan.totalDone() > doneBefore -> continue
                state.pushbacksSeen.get() > pushedBefore -> pushbackPause(null)
                else -> delay(backoff(countFailure()))
            }
        }
    }

    /** One "slow down" from the server: pause (as asked, or longer each time) or give up when it never relents. */
    private suspend fun pushbackPause(retryAfterMs: Long?) {
        state.pushbacksSeen.incrementAndGet()
        val n = state.pushbacks.incrementAndGet()
        if (n > pushbackBudget) throw Permanent(EngineText.PUSHBACK, keepScratch = true)
        delay(retryAfterMs ?: (backoff(n) * 2))
    }

    private suspend fun worker(c: Ctx, index: Int) {
        while (true) {
            coroutineContext.ensureActive()
            if (index >= state.cap) return
            val seg = c.plan.acquire(allowSteal = c.rangeMode) ?: return
            try {
                fetch(c, seg, index)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Permanent) {
                throw e
            } catch (e: Pushback) {
                onPushback(e)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                if (e is Changed || e is RangesIgnored || e is Offline) throw e
                if (isNoSpace(e)) throw Permanent(EngineText.OUT_OF_SPACE, keepScratch = true)
                if (e is WrongPart) {
                    // Once may be a hiccup. A server that keeps doing it is asked for the whole file instead.
                    val times = state.wrongParts.incrementAndGet()
                    if (times > WRONG_PART_TRIES) throw RangesIgnored()
                    delay(backoff(times))
                    continue
                }
                val n = countFailure(e)
                if (!c.rangeMode) c.plan.restart(seg)
                delay(backoff(n))
            } finally {
                c.plan.release(seg)
            }
        }
    }

    /** Rule 5: halve the connections and remember that for this job. */
    private suspend fun onPushback(e: Pushback) {
        val now = env.clock()
        val first = synchronized(state) {
            val fresh = now - state.lastHalved > 500
            if (fresh) {
                state.lastHalved = now
                state.cap = maxOf(1, state.cap / 2)
                state.remembered = state.cap
            }
            fresh || state.cap == 1
        }
        if (first) {
            pushbackPause(e.retryAfterMs)
        } else {
            state.pushbacksSeen.incrementAndGet()
            delay(e.retryAfterMs ?: backoff(maxOf(1, state.pushbacks.get())) * 2)
        }
    }

    private suspend fun fetch(c: Ctx, seg: Seg, index: Int) {
        while (true) {
            coroutineContext.ensureActive()
            if (index >= state.cap) return
            val (reqStart, reqEnd) = c.plan.range(seg)
            if (reqStart >= reqEnd) return
            val b = Request.Builder().url(c.url).header("Accept-Encoding", "identity")
            val ifRange = c.validator?.takeIf { c.rangeMode }
            if (c.rangeMode) {
                b.header("Range", "bytes=$reqStart-${if (reqEnd == Long.MAX_VALUE) "" else (reqEnd - 1).toString()}")
                ifRange?.let { b.header("If-Range", it) } // rule 3
            }
            val before = c.plan.totalDone()
            execute(b.build()) { resp -> handle(c, seg, index, resp, reqStart, reqEnd, ifRange != null) }
            if (index < state.cap && c.plan.totalDone() == before && c.plan.remaining(seg) > 0) throw IOException("The server sent no data")
        }
    }

    private suspend fun handle(c: Ctx, seg: Seg, index: Int, resp: Response, reqStart: Long, reqEnd: Long, sentIfRange: Boolean) {
        val code = resp.code
        when {
            code == 206 && c.rangeMode -> {
                if (packing(resp) != null) throw WrongPart()
                val cr = parseContentRange(resp.header("Content-Range"))
                // Rule 2: the reply must be the range we asked for, before a byte is written.
                if (cr == null || cr.start != reqStart || (reqEnd != Long.MAX_VALUE && cr.end > reqEnd - 1)) throw WrongPart()
                if (cr.total != null && cr.total != c.total) throw Changed()
                stream(c, seg, index, resp, reqStart)
            }
            code == 206 -> throw Permanent(EngineText.WRONG_RANGE)
            // Rule 3. The same tag on the whole file means it did not change: the server just does not do If-Range.
            code == 200 && c.rangeMode ->
                throw if (sentIfRange && c.validator != (strong(resp.header("ETag")) ?: resp.header("Last-Modified"))) Changed() else RangesIgnored()
            code == 200 -> {
                if (reqStart != 0L) throw IOException("restart needed")
                stream(c, seg, index, resp, 0)
            }
            code == 416 -> throw if (c.total != null) Changed() else Permanent(EngineText.server(416)) // rule 4
            code == 429 || code == 503 -> throw Pushback(code, retryAfter(resp))
            code == 401 -> throw Permanent(EngineText.REFUSED)
            code == 403 -> throw if (c.plan.totalDone() > 0) Pushback(403, null) else Permanent(EngineText.REFUSED)
            code == 404 || code == 410 -> throw Permanent(EngineText.NOT_FOUND)
            code in 400..499 -> throw Permanent(EngineText.server(code))
            else -> throw ServerError(code)
        }
    }

    private suspend fun stream(c: Ctx, seg: Seg, index: Int, resp: Response, startOffset: Long) {
        val body = (resp.body ?: throw IOException("Empty reply")).source()
        val src = if (packing(resp) == null) body else GzipSource(body).buffer()
        val buf = ByteArray(32 * 1024)
        var offset = startOffset
        while (true) {
            coroutineContext.ensureActive()
            if (index >= state.cap) return
            val n = src.read(buf)
            if (n < 0) break
            val a = c.plan.claim(seg, n)
            if (a <= 0) return
            env.bucket.acquire(a)
            try {
                val bb = ByteBuffer.wrap(buf, 0, a)
                var at = offset
                while (bb.hasRemaining()) at += c.raf.channel.write(bb, at)
            } catch (e: IOException) {
                throw if (isNoSpace(e)) Permanent(EngineText.OUT_OF_SPACE, keepScratch = true) else e
            }
            offset += a
            c.plan.wrote(seg, a)
            state.failures.set(0)
            state.pushbacks.set(0)
            checkpoint(c.plan, force = false)
            if (a < n) return
        }
        if (!c.rangeMode) {
            if (c.total == null) c.plan.finishUnknown(seg)
            else if (c.plan.remaining(seg) > 0) throw IOException("The server ended the file early")
        }
    }

    private suspend fun checkpoint(plan: SegmentPlan, force: Boolean) {
        val now = env.clock()
        if (!force && now - state.lastCheckpoint < CHECKPOINT_MS) return
        state.lastCheckpoint = now
        checkpointMutex.withLock {
            val done = plan.totalDone()
            val rows = plan.snapshot(id)
            dao.checkpoint(id, done, state.cap, state.remembered, rows)
            if (state.lastSampleAt != 0L && now > state.lastSampleAt) {
                val inst = (done - state.lastSampleBytes) * 1000 / (now - state.lastSampleAt)
                state.speed = if (state.speed == 0L) inst else (state.speed + inst) / 2
                env.onSpeed(id, state.speed.coerceAtLeast(0))
            }
            state.lastSampleAt = now
            state.lastSampleBytes = done
        }
    }

    private suspend fun finish(plan: SegmentPlan, raf: RandomAccessFile, total: Long?, job: PhoneJobRow) {
        val done = plan.totalDone()
        val size = total ?: done
        if (done != size) throw IOException("Only $done of $size bytes arrived")
        withContext(NonCancellable) { checkpoint(plan, force = true) } // also saves a remembered connection limit
        if (total == null) raf.channel.truncate(done)
        // Rule 9: the size check comes before the file takes its real name.
        if (raf.length() != size) throw Permanent(EngineText.UNEXPECTED)
        val scratch = env.storage.scratchFile(id)
        // Optional SHA-256 check: advisory, the file is kept either way.
        val checksum = dao.get(id)?.expectedSha256?.let { runCatching { Checksum.verify(scratch, it) }.getOrNull() }
        val uri = env.storage.publish(job.folderUri, dao.get(id)?.name ?: job.name, scratch)
        withContext(NonCancellable) {
            if (dao.complete(id, uri, size, env.clock()) > 0) {
                dao.deleteSegments(id)
                if (checksum != null) dao.setChecksum(id, checksum, Checksum.noticeFor(checksum).orEmpty())
            }
        }
    }

    private companion object {
        /** Segment progress reaches Room at most this often. */
        const val CHECKPOINT_MS = 500L
        /** Wrong parts forgiven before the file is downloaded in one piece. */
        const val WRONG_PART_TRIES = 2
        val EMPTY_FILE = Regex("""bytes \*/0""", RegexOption.IGNORE_CASE)
        /** Answers that may be about asking for a part, not about the file. */
        val RANGE_REFUSALS = setOf(400, 403, 405, 406, 412, 416, 428, 501)
        val GZIP_FILES = listOf(".gz", ".tgz", ".svgz")
        val GZIP_TYPES = setOf("application/gzip", "application/x-gzip", "application/x-tgz")
        val PAGE_TYPES = setOf("text/html", "application/xhtml+xml")
    }
}
