package dev.grabline.app.engine.video

import android.content.Context
import java.io.File
import android.util.Log
import android.os.SystemClock
import android.content.pm.ApplicationInfo
import com.yausername.ffmpeg.FFmpeg
import dev.grabline.app.browser.BrowserSession
import dev.grabline.app.browser.BrowserVisitInterceptor
import dev.grabline.app.browser.MediaFinder
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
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

    /** The yt-dlp version in use (bundled, or the updated one), or null if the engine did not start. */
    suspend fun version(): String?

    val updateState: StateFlow<EngineUpdateState>

    /** Updates yt-dlp from its STABLE channel without a new APK; progress and failures arrive in [updateState]. */
    suspend fun update()
}

/** The thin layer over youtubedl-android, so the engine's own logic stays testable. */
interface YtDlpBackend {
    fun init()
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

    override fun init() {
        ytdlp.init(app)
        FFmpeg.getInstance().init(app)
    }

    // The library records names like "yt-dlp 2026.10.26"; the screen already says "yt-dlp".
    override fun version(): String? = rawVersion()?.removePrefix("yt-dlp")?.trim()?.takeIf { it.isNotBlank() }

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

    override fun update(): Boolean =
        ytdlp.updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE) == YoutubeDL.UpdateStatus.DONE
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
) : VideoEngine {
    constructor(context: Context, session: BrowserSession = BrowserSession.None) : this(
        AndroidYtDlpBackend(context), preferCodec = { DeviceCodecs.preferred }, session = session,
        cookieDir = File(context.applicationContext.noBackupFilesDir, "browser-cookies"),
    )

    private val initMutex = Mutex()
    @Volatile private var started = false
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
        if (pageUrl == null) return block(VideoVisit())
        // yt-dlp sends its own headers on the sites it knows; a bare stream needs the page's.
        val stream = MediaFinder.kindOf(url) != null
        val plain = VideoVisit(
            referer = if (stream) BrowserVisitInterceptor.referer(pageUrl, url) else null,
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

    override suspend fun analyze(url: String, pageUrl: String?): VideoAnalysis {
        DrmGuard.refusal(url)?.let { throw VideoException(VideoFailure.DRM, it) }
        ensureReady()
        val processId = "analyze-${System.nanoTime()}"
        val json = try {
            withTimeout(analyzeTimeoutMs) {
                withVisit(url.trim(), pageUrl) { visit ->
                    blocking(processId) { backend.run(url.trim(), VideoArgs.analyze(url) + visit.args(), processId, null) }
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw VideoException(VideoFailure.TIMEOUT, VideoText.TIMEOUT, e)
        } catch (e: YtDlpFailed) {
            throw failure(e.output, e)
        }
        return try {
            AnalysisParser.parse(json)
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
        try {
            withVisit(request.url.trim(), request.pageUrl) { visit ->
                blocking(request.processId) {
                    val args = VideoArgs.download(request, preferCodec = preferCodec()) + visit.args()
                    backend.run(request.url.trim(), args, request.processId) { pct, eta, line -> onProgress(tracker.update(pct, eta, line)) }
                }
            }
        } catch (e: YtDlpFailed) {
            throw failure(e.output, e)
        }
        val finished = request.dir.listFiles().orEmpty()
            .filter { it.isFile && !isScratch(it.name) }
            .sortedBy { it.name }
        if (finished.isEmpty()) throw VideoException(VideoFailure.UNEXPECTED, VideoText.UNEXPECTED)
        return finished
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

    private fun failure(output: String, cause: Throwable): VideoException {
        val kind = VideoErrors.classify(output)
        return VideoException(kind, VideoText.forFailure(kind), cause)
    }

    private fun isScratch(name: String) =
        name.endsWith(".part") || name.endsWith(".ytdl") || name.endsWith(".temp") || name.endsWith(".json") ||
            Regex("""\.f[\w-]+\.\w+$""").containsMatchIn(name)

    private companion object {
        /** Sites word a missing sign-in in different ways; Instagram and X call the post missing or empty. */
        val SIGN_IN_MAY_HELP = setOf(VideoFailure.REFUSED, VideoFailure.NOT_FOUND, VideoFailure.NO_VIDEO)
    }
}
