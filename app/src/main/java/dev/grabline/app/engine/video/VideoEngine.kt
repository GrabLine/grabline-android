package dev.grabline.app.engine.video

import android.content.Context
import java.io.File
import android.util.Log
import android.os.SystemClock
import android.content.pm.ApplicationInfo
import com.yausername.ffmpeg.FFmpeg
import dev.grabline.app.browser.BrowserSession
import dev.grabline.app.browser.BrowserVisitInterceptor
import dev.grabline.app.browser.EmbeddedPlayers
import dev.grabline.app.browser.MediaFinder
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * The phone's video engine: yt-dlp with bundled Python, and FFmpeg for merging, HLS/DASH remuxing and audio extraction
 * (SPEC "Phone download engine"). Implemented by [YoutubeDlVideoEngine]; the interface lets tests fake it.
 */
interface VideoEngine {
    /** Starts yt-dlp and FFmpeg once, off the main thread. Safe to call again. */
    suspend fun ensureReady()

    /** Title, duration, quality list with size estimates and the playlist flag. Throws [VideoException]. */
    suspend fun analyze(url: String): VideoAnalysis

    /** [analyze] for a link found on the browser page [pageUrl]: a site that refuses is asked again with the browser's sign-in. */
    suspend fun analyze(url: String, pageUrl: String?): VideoAnalysis = analyze(url)

    /** Downloads into [VideoDownload.dir]; returns the finished files. Cancelling the coroutine kills yt-dlp. Throws [VideoException]. */
    suspend fun download(request: VideoDownload, onProgress: (VideoProgress) -> Unit): List<File>

    /** The title of a link analysed a moment ago, or null. Never asks the site. */
    suspend fun titleOf(url: String, pageUrl: String?): String? = null

    /** The yt-dlp version in use (bundled, or the updated one), or null if the engine did not start. */
    suspend fun version(): String?

    val updateState: StateFlow<EngineUpdateState>

    /** Updates yt-dlp from its STABLE channel without a new APK; progress and failures arrive in [updateState]. */
    suspend fun update()
}

/** The thin layer over youtubedl-android, so the engine's own logic stays testable. */
interface YtDlpBackend {
    fun init()
    /** Gets the slow first start out of the way in the background. Must not use the network. */
    fun warmUp() = Unit
    fun version(): String?
    /** Runs yt-dlp to completion; [onProgress] gets (percent, eta seconds, line). Failures throw [YtDlpFailed]. */
    fun run(url: String, args: List<String>, processId: String?, onProgress: ((Float, Long, String) -> Unit)?): String
    fun cancel(processId: String)
    /** Returns true when a newer yt-dlp was installed. */
    fun update(): Boolean
}

class YtDlpFailed(val output: String) : Exception(output)

class AndroidYtDlpBackend(context: Context) : YtDlpBackend {
    private val app = context.applicationContext
    private val ytdlp get() = YoutubeDL.getInstance()
    /** Where the library keeps yt-dlp and runs it from. */
    private val program = File(app.noBackupFilesDir, "${YoutubeDL.baseName}/${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}")

    override fun init() {
        // The library copies the bundled yt-dlp only when there is none, so an app update would keep the old one for good.
        if (program.exists() && YtDlpFiles.version(program)?.let { YtDlpFiles.isOlder(it, YtDlpFiles.BUNDLED) } != false) {
            program.deleteRecursively()
        }
        ytdlp.init(app)
        YtDlpFiles.unpack(program)
        FFmpeg.getInstance().init(app)
    }

    override fun warmUp() {
        if (File(program, "yt_dlp/extractor/youtube/__pycache__").exists()) return
        // A cut-off video id: yt-dlp loads its YouTube code, sees the id is too short and stops without asking the network.
        runCatching { ytdlp.execute(YoutubeDLRequest("https://www.youtube.com/watch?v=abc").addOption("--simulate")) }
    }

    // The library records names like "yt-dlp 2026.10.26"; the screen already says "yt-dlp".
    override fun version(): String? =
        YtDlpFiles.version(program) ?: rawVersion()?.removePrefix("yt-dlp")?.trim()?.takeIf { it.isNotBlank() }

    private fun rawVersion(): String? =
        ytdlp.versionName(app)?.takeIf { it.isNotBlank() }
            ?: ytdlp.version(app)?.takeIf { it.isNotBlank() }
            ?: runCatching {
                // Ask the binary itself when no version was recorded.
                ytdlp.execute(YoutubeDLRequest(emptyList<String>()).addOption("--version")).out.trim().takeIf { it.isNotBlank() }
            }.getOrNull()

    override fun run(url: String, args: List<String>, processId: String?, onProgress: ((Float, Long, String) -> Unit)?): String {
        val debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val request = YoutubeDLRequest(url).addCommands(args)
        val started = SystemClock.elapsedRealtime()
        try {
            val response = ytdlp.execute(request, processId) { percent, eta, line -> onProgress?.invoke(percent, eta, line) }
            // Debug builds only: what yt-dlp really said and how long it took, to diagnose sites that misbehave.
            if (debuggable) Log.d("GrabLineYt", "ok ${SystemClock.elapsedRealtime() - started}ms $url stderr=${response.err.take(700)}")
            return response.out
        } catch (e: YoutubeDL.CanceledException) {
            throw CancellationException("yt-dlp was cancelled")
        } catch (e: YoutubeDLException) {
            if (debuggable) Log.d("GrabLineYt", "FAILED ${SystemClock.elapsedRealtime() - started}ms $url :: ${e.message.orEmpty().take(900)}")
            throw YtDlpFailed(e.message.orEmpty())
        }
    }

    override fun cancel(processId: String) {
        ytdlp.destroyProcessById(processId)
    }

    override fun update(): Boolean {
        val before = version()
        val done = ytdlp.updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE) == YoutubeDL.UpdateStatus.DONE
        if (YtDlpFiles.unpack(program)) warmUp()
        return done && version() != before
    }
}

class YoutubeDlVideoEngine(
    private val backend: YtDlpBackend,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val analyzeTimeoutMs: Long = 120_000,
    /** The best video codec the phone decodes in hardware; see VideoArgs.download. */
    private val preferCodec: () -> String? = { null },
    private val session: BrowserSession = BrowserSession.None,
    /** Holds the cookie file while yt-dlp runs with one; emptied when the engine starts and after every run. */
    private val cookieDir: File? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : VideoEngine {
    constructor(context: Context, session: BrowserSession = BrowserSession.None) : this(
        AndroidYtDlpBackend(context), preferCodec = { DeviceCodecs.preferred }, session = session,
        cookieDir = File(context.applicationContext.noBackupFilesDir, "browser-cookies"),
    )

    private val initMutex = Mutex()
    @Volatile private var started = false
    private val scope = CoroutineScope(SupervisorJob() + io)
    private val update = MutableStateFlow<EngineUpdateState>(EngineUpdateState.Idle)
    override val updateState: StateFlow<EngineUpdateState> = update

    override suspend fun ensureReady() {
        if (started) return
        initMutex.withLock {
            if (started) return
            try {
                withContext(io) {
                    cookieDir?.deleteRecursively() // left behind only if the app was killed in the middle of a run
                    backend.init()
                }
                started = true
                scope.launch { runCatching { backend.warmUp() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                throw VideoException(VideoFailure.UNEXPECTED, VideoText.ENGINE_START, e)
            }
        }
    }

    override suspend fun version(): String? = try {
        ensureReady()
        withContext(io) { backend.version() }
    } catch (e: VideoException) {
        null
    }

    /** Runs the blocking yt-dlp call, killing the process if the coroutine is cancelled. */
    private suspend fun <T> blocking(processId: String?, block: () -> T): T = coroutineScope {
        val killer = launch(io) {
            try {
                awaitCancellation()
            } finally {
                if (processId != null) backend.cancel(processId)
            }
        }
        try {
            withContext(io) { block() }
        } finally {
            killer.cancel()
        }
    }

    /**
     * Runs [block] without any sign-in first. Only when the site refuses and the browser has cookies for it, runs it
     * again with those cookies in a private file that is deleted straight after.
     */
    private suspend fun <T> withVisit(url: String, pageUrl: String?, block: suspend (VideoVisit) -> T): T {
        // A player found on another site's page has to name that page instead.
        val vimeo = EmbeddedPlayers.vimeo(url)?.takeIf { pageUrl == null || !EmbeddedPlayers.needsPage(url) }
        if (vimeo != null) {
            try {
                return block(VideoVisit(referer = vimeo.second, address = vimeo.first))
            } catch (e: YtDlpFailed) {
                // Only a refusal leaves the page worth asking, where a sign-in may help.
                if (VideoErrors.classify(e.output) !in SIGN_IN_MAY_HELP) throw e
            }
        }
        if (pageUrl == null) return block(VideoVisit())
        // yt-dlp sends its own headers on the sites it knows; a bare stream needs the page's. A Vimeo player can be
        // locked to the page it is on.
        val stream = MediaFinder.kindOf(url) != null
        val plain = VideoVisit(
            referer = if (stream || EmbeddedPlayers.needsPage(url)) BrowserVisitInterceptor.referer(pageUrl, url) else null,
            userAgent = if (stream) session.userAgent else null,
        )
        try {
            return block(plain)
        } catch (e: YtDlpFailed) {
            if (VideoErrors.classify(e.output) !in SIGN_IN_MAY_HELP) throw e
            val dir = cookieDir ?: throw e
            val cookies = session.cookieFile(url) ?: throw e
            val file = File(dir, "${System.nanoTime()}.txt")
            try {
                withContext(io) { dir.mkdirs(); file.writeText(cookies) }
                return block(plain.copy(userAgent = session.userAgent, cookieFile = file))
            } finally {
                file.delete()
            }
        }
    }

    override suspend fun analyze(url: String): VideoAnalysis = analyze(url, null)

    /** One analysis: its result for the sheet, and yt-dlp's own answer so the download need not ask the site again. */
    private class Look(val key: Pair<String, String?>, val work: Deferred<VideoAnalysis>) {
        var waiting = 0
        /** yt-dlp's JSON; null while running, for a playlist, and when a sign-in was used (it would hold cookies). */
        @Volatile var info: String? = null
        @Volatile var doneAt = 0L
    }

    private val looks = LinkedHashMap<Pair<String, String?>, Look>()

    private fun fresh(look: Look) = look.work.isActive || (look.info != null && clock() - look.doneAt < INFO_TTL_MS)

    /**
     * Joins the analysis already running for this link, or starts one. It belongs to the engine, not to the Add sheet:
     * pressing Download closes the sheet, and the download then takes over the analysis instead of starting again.
     */
    override suspend fun analyze(url: String, pageUrl: String?): VideoAnalysis {
        DrmGuard.refusal(url)?.let { throw VideoException(VideoFailure.DRM, it) }
        ensureReady()
        val key = url.trim() to pageUrl
        val look = synchronized(looks) {
            looks.values.removeAll { !fresh(it) }
            looks[key] ?: run {
                lateinit var made: Look
                val work = scope.async(start = CoroutineStart.LAZY) { look(made) }
                made = Look(key, work)
                while (looks.size >= MAX_LOOKS) looks.remove(looks.keys.first())
                looks[key] = made
                made
            }
        }
        return join(look)
    }

    private suspend fun join(look: Look): VideoAnalysis {
        synchronized(looks) { look.waiting++ }
        try {
            return look.work.await()
        } finally {
            val left = synchronized(looks) { --look.waiting }
            if (left == 0 && look.work.isActive) {
                scope.launch {
                    delay(LINGER_MS)
                    val stop = synchronized(looks) { look.waiting == 0 && look.work.isActive && looks.remove(look.key, look) }
                    if (stop) look.work.cancel()
                }
            }
        }
    }

    /** yt-dlp's answer from the analysis of this link, waiting for one still running; null when there is none to use. */
    private suspend fun savedInfo(url: String, pageUrl: String?): String? {
        val look = synchronized(looks) { looks[url.trim() to pageUrl]?.takeIf(::fresh) } ?: return null
        try {
            join(look)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive() // this download was cancelled, not just the analysis
            return null
        } catch (e: VideoException) {
            return null // the download asks the site itself and reports what it says
        }
        return look.info
    }

    private fun forget(url: String, pageUrl: String?) {
        synchronized(looks) { looks.remove(url.trim() to pageUrl) }
    }

    /**
     * YouTube answers in seconds without its JavaScript puzzle and in up to a minute with it, and the plain answer has the
     * same qualities. So [block] runs without it first, and with it only when YouTube wants more.
     */
    private suspend fun <T> quickFirst(url: String, pageUrl: String?, visit: VideoVisit, block: suspend (List<String>) -> T): T {
        if (visit.cookieFile != null || !VideoArgs.isYouTube(url)) return block(emptyList())
        val quick = try {
            block(VideoArgs.QUICK_YOUTUBE)
        } catch (e: YtDlpFailed) {
            val kind = VideoErrors.classify(e.output)
            if (kind !in PUZZLE_MAY_HELP) throw e
            // The browser's sign-in comes next anyway, and that run has the puzzle too.
            if (kind in REFUSALS && pageUrl != null && cookieDir != null && session.cookieFile(url) != null) throw e
            return block(emptyList())
        }
        if (quick !is String || AnalysisParser.fullQuality(quick)) return quick
        // YouTube offers clients it is wary of one low-quality file. Ask properly, but low quality still beats nothing.
        return try { block(emptyList()) } catch (e: YtDlpFailed) { quick }
    }

    private suspend fun look(look: Look): VideoAnalysis {
        val (url, pageUrl) = look.key
        var signedIn = false
        val processId = "analyze-${System.nanoTime()}"
        val json = try {
            withTimeout(analyzeTimeoutMs) {
                withVisit(url, pageUrl) { visit ->
                    signedIn = visit.cookieFile != null
                    quickFirst(url, pageUrl, visit) { quick ->
                        suspend fun run(extra: List<String>) =
                            blocking(processId) { backend.run(visit.address ?: url, VideoArgs.analyze(url) + quick + extra + visit.args(), processId, null) }
                        if (quick.isEmpty()) return@quickFirst run(emptyList())
                        try {
                            run(VideoArgs.IMPATIENT)
                        } catch (e: YtDlpFailed) {
                            // Not a frozen connection but a slow one: give it the usual time.
                            if (VideoErrors.classify(e.output) != VideoFailure.CONNECTION) throw e
                            run(emptyList())
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw VideoException(VideoFailure.TIMEOUT, VideoText.TIMEOUT, e)
        } catch (e: YtDlpFailed) {
            throw failure(e.output, e)
        }
        return try {
            AnalysisParser.parse(json).also { found ->
                look.doneAt = clock()
                if (!signedIn && !found.isPlaylist) look.info = json
            }
        } catch (e: VideoException) {
            throw e
        } catch (e: Exception) {
            throw VideoException(VideoFailure.UNEXPECTED, VideoText.UNEXPECTED, e)
        }
    }

    override suspend fun download(request: VideoDownload, onProgress: (VideoProgress) -> Unit): List<File> {
        DrmGuard.refusal(request.url)?.let { throw VideoException(VideoFailure.DRM, it) }
        ensureReady()
        request.dir.mkdirs()
        val tracker = ProgressTracker()
        val url = request.url.trim()
        val args = VideoArgs.download(request, preferCodec = preferCodec())
        suspend fun run(visit: VideoVisit, extra: List<String>) = blocking(request.processId) {
            backend.run(visit.address ?: url, args + extra + visit.args(), request.processId) { pct, eta, line -> onProgress(tracker.update(pct, eta, line)) }
        }
        try {
            withVisit(url, request.pageUrl) { visit ->
                // A link that came without an analysis (from a PC, or shared straight here) gets one first, so YouTube's
                // low-quality answer is noticed before anything is saved.
                if (visit.cookieFile == null && VideoArgs.isYouTube(url) && savedInfo(url, request.pageUrl) == null) {
                    analyze(url, request.pageUrl)
                }
                val info = if (visit.cookieFile == null) savedInfo(url, request.pageUrl) else null
                if (info != null) {
                    val file = File(request.dir, INFO_FILE)
                    try {
                        withContext(io) { file.writeText(info) }
                        return@withVisit run(visit, listOf("--load-info-json", file.path) + quickArgs(url))
                    } catch (e: YtDlpFailed) {
                        // The addresses in it may have run out: ask the site again, unless that cannot help.
                        forget(url, request.pageUrl)
                        if (VideoErrors.classify(e.output) == VideoFailure.NO_SPACE) throw e
                    } finally {
                        file.delete()
                    }
                }
                quickFirst(url, request.pageUrl, visit) { quick -> run(visit, quick) }
            }
        } catch (e: YtDlpFailed) {
            throw failure(e.output, e)
        }
        val finished = request.dir.listFiles().orEmpty()
            .filter { it.isFile && !isScratch(it.name) }
            // The film first: the download is named after the first file and opens it.
            .sortedWith(compareBy({ it.extension.lowercase() in SUBTITLES }, { it.name }))
        if (finished.isEmpty()) throw VideoException(VideoFailure.UNEXPECTED, VideoText.UNEXPECTED)
        return finished
    }

    override suspend fun titleOf(url: String, pageUrl: String?): String? {
        val key = url.trim() to pageUrl
        val look = synchronized(looks) { looks[key] } ?: return null
        return if (look.info != null) look.work.await().title else null
    }

    override suspend fun update() {
        if (update.value == EngineUpdateState.Running) return
        update.value = EngineUpdateState.Running
        try {
            ensureReady()
            val changed = withContext(io) { backend.update() }
            update.value = EngineUpdateState.Done(withContext(io) { backend.version() }, changed)
        } catch (e: CancellationException) {
            update.value = EngineUpdateState.Idle
            throw e
        } catch (e: Throwable) {
            update.value = EngineUpdateState.Failed(VideoText.UPDATE_FAILED)
        }
    }

    private fun quickArgs(url: String) = if (VideoArgs.isYouTube(url)) VideoArgs.QUICK_YOUTUBE else emptyList()

    private fun failure(output: String, cause: Throwable): VideoException {
        val kind = VideoErrors.classify(output)
        return VideoException(kind, VideoText.forFailure(kind), cause)
    }

    private fun isScratch(name: String) =
        name.endsWith(".part") || name.endsWith(".ytdl") || name.endsWith(".temp") || name.endsWith(".json") ||
            Regex("""\.f[\w-]+\.\w+$""").containsMatchIn(name)

    private companion object {
        /** Everything except "the video is gone", live streams, a full phone and a lost connection. */
        val PUZZLE_MAY_HELP = setOf(VideoFailure.SITE_CHANGED, VideoFailure.REFUSED, VideoFailure.SIGN_IN, VideoFailure.NO_VIDEO, VideoFailure.UNEXPECTED)
        /** Sites sign their media addresses for hours; ten minutes is well inside that. */
        const val INFO_TTL_MS = 10 * 60_000L
        /** How long an analysis nobody waits for keeps going, so a download that was just added can take it over. */
        const val LINGER_MS = 15_000L
        const val MAX_LOOKS = 4
        const val INFO_FILE = "analysis.info.json"
        private val SUBTITLES = setOf("vtt", "srt", "ass", "ssa", "ttml", "lrc", "srv1", "srv2", "srv3", "json3")
        val REFUSALS = setOf(VideoFailure.REFUSED, VideoFailure.SIGN_IN)
        /** Sites word a missing sign-in in different ways; Instagram and X call the post missing or empty. */
        val SIGN_IN_MAY_HELP = REFUSALS + setOf(VideoFailure.NOT_FOUND, VideoFailure.NO_VIDEO)
    }
}
