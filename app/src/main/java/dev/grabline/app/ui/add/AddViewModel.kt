package dev.grabline.app.ui.add

import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.grabline.app.browser.BrowserVisit
import dev.grabline.app.data.AppSettings
import dev.grabline.app.data.Setting
import dev.grabline.app.engine.Checksum
import dev.grabline.app.engine.video.SubtitleTrack
import dev.grabline.app.engine.PhoneAddRequest
import dev.grabline.app.engine.PhoneEngine
import dev.grabline.app.engine.torrent.TorrentRouting
import dev.grabline.app.engine.video.DrmGuard
import dev.grabline.app.engine.video.VideoException
import dev.grabline.app.engine.video.VideoFailure
import dev.grabline.app.engine.video.VideoText
import dev.grabline.app.remote.PcRemote
import dev.grabline.app.remote.RemoteFailure
import dev.grabline.app.remote.connection.PcLinkState
import dev.grabline.app.remote.outbox.EnqueueResult
import dev.grabline.app.remote.protocol.AnalysisReply
import dev.grabline.app.remote.protocol.ErrorCode
import dev.grabline.app.remote.protocol.ErrorMessages
import dev.grabline.app.remote.protocol.FolderInfo
import dev.grabline.app.remote.protocol.QueueInfo
import dev.grabline.app.ui.downloads.PHONE_ID
import dev.grabline.app.ui.entry.LinkKind
import dev.grabline.app.ui.entry.LinkProbe
import dev.grabline.app.ui.settings.RulesCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PcOption(val id: String, val name: String, val online: Boolean)

/** UNAVAILABLE: the site says there is nothing to save (a live stream, a removed video); starting would only fail. */
enum class FailureReason { NO_MEDIA, DRM, SITE_CHANGED, UNAVAILABLE, SIGN_IN, OTHER }

sealed interface AnalysisUi {
    data object Idle : AnalysisUi
    data object Loading : AnalysisUi
    data class Ready(
        val title: String?,
        val sizes: Map<String, Long?>,
        val playlistCount: Int? = null,
        /** "More formats" rows: raw formats on the phone, the PC analysis rows for a PC. */
        val formats: List<FormatRow> = emptyList(),
        val subtitles: List<SubtitleTrack> = emptyList(),
    ) : AnalysisUi
    /** [playFirst]: playing the video in GrabLine's browser may be all it takes. */
    data class Failed(val message: String, val reason: FailureReason, val playFirst: Boolean = false) : AnalysisUi
}

enum class SendOutcome { SENT, WILL_SEND_LATER, ADDED_ON_PHONE }
data class SentResult(val outcome: SendOutcome, val pcName: String, val count: Int = 1)
enum class Notice { ALREADY_SENT, SEND_FAILED }
data class AnalyzeTarget(val pcId: String, val url: String, val retry: Int)

data class AddUiState(
    val ready: Boolean = false,
    val links: List<String> = emptyList(),
    val kind: LinkKind? = null,
    val title: String? = null,
    val linksExpanded: Boolean = false,
    val pcs: List<PcOption> = emptyList(),
    val selectedPcId: String? = null,
    val pcOnline: Boolean = false,
    val showQuality: Boolean = false,
    /** Wire values of the chips to show, in display order. */
    val qualityOptions: List<String> = emptyList(),
    val quality: String = "best",
    val sizes: Map<String, Long?> = emptyMap(),
    val analysis: AnalysisUi = AnalysisUi.Idle,
    val queues: List<QueueInfo> = emptyList(),
    val folders: List<FolderInfo> = emptyList(),
    val queueId: Int? = null,
    val folderId: String? = null,
    val notDownloadable: Boolean = false,
    /** A web page the person can still hand to the video engine. */
    val canTryAsVideo: Boolean = false,
    /** Web-page-looking links are still being checked with the server: not yet known to be pages. */
    val checking: Boolean = false,
    val canStart: Boolean = false,
    val sending: Boolean = false,
    val notice: Notice? = null,
    val sent: SentResult? = null,
    val analyzeTarget: AnalyzeTarget? = null,
    val queuesPcId: String? = null,
    /** The phone engine exists, so "This phone" can be chosen. */
    val phoneAvailable: Boolean = false,
    val deviceIsPhone: Boolean = false,
    /** The Save folder for this add: "Downloads/GrabLine" or a picked tree URI. */
    val phoneFolder: String = "Downloads/GrabLine",
    /** Links the phone will add. */
    val phoneAddCount: Int = 0,
    /** A DRM service on this phone: the plain-words refusal, shown instead of the options. */
    val blockedMessage: String? = null,
    /** Some of several links are from a DRM service: why those are left out while the rest can start. */
    val skippedMessage: String? = null,
    /** A shared .torrent file with a PC chosen: PCs only take magnet and web links, so say so. */
    val torrentFileNeedsPhone: Boolean = false,
    /** "More formats" rows to show (empty until analysis is ready). */
    val formatRows: List<FormatRow> = emptyList(),
    /** The row picked under "More formats", or null to use the quality chip. */
    val formatId: String? = null,
    val subtitleOptions: List<SubtitleTrack> = emptyList(),
    val subtitleLang: String? = null,
    /** Clip trim boxes as typed (phone video only). */
    val clipStart: String = "",
    val clipEnd: String = "",
    val clipValid: Boolean = true,
    /** "Start later" is offered for the phone only: protocol 6 has no scheduled start. */
    val canStartLater: Boolean = false,
    /** The chosen start time (epoch millis), or null for "start now". */
    val startAt: Long? = null,
    /** The pasted checksum as typed, and whether it is acceptable (blank is fine). */
    val checksum: String = "",
    val checksumValid: Boolean = true,
    val showChecksum: Boolean = false,
    val showClip: Boolean = false,
) {
    val selectedPc: PcOption? get() = pcs.firstOrNull { it.id == selectedPcId }
}

class AddViewModel(
    private val remote: PcRemote,
    private val settings: AppSettings,
    private val handle: SavedStateHandle,
    private val phone: PhoneEngine? = null,
    private val linkProbe: LinkProbe = LinkProbe.None,
) : ViewModel() {

    private data class Prefs(
        val quality: String,
        val audio: String,
        val device: String,
        val lastPc: String,
        val rules: String = "",
        val folder: String = "Downloads/GrabLine",
    )
    private data class Env(val pcs: List<dev.grabline.app.data.PairedPc>, val links: Map<String, PcLinkState>, val prefs: Prefs)
    private data class Local(
        val links: List<String>,
        val sourceTitle: String?,
        val pc: String?,
        val quality: String?,
        val queue: Int,
        val folder: String?,
        val expanded: Boolean,
        val phoneFolder: String?,
        val visit: BrowserVisit?,
    )
    private data class Transient(
        val analysis: AnalysisUi = AnalysisUi.Idle,
        val queues: List<QueueInfo> = emptyList(),
        val folders: List<FolderInfo> = emptyList(),
        val retry: Int = 0,
        val sending: Boolean = false,
        val notice: Notice? = null,
        val sent: SentResult? = null,
        /** Per link the server said: true when it serves a file although the link looks like a page. */
        val probed: Map<String, Boolean> = emptyMap(),
        /** Page links the person asked to try as a video; the video engine knows more sites than the rules do. */
        val asVideo: Set<String> = emptySet(),
    )

    private val transient = MutableStateFlow(Transient())

    private val prefs = combine(
        combine(
            settings.observe(AppSettings.VIDEO_QUALITY),
            settings.observe(AppSettings.AUDIO_FORMAT),
            settings.observe(AppSettings.DEFAULT_DEVICE),
            settings.observe(LAST_PC),
        ) { q, a, d, l -> Prefs(q, a, d, l) },
        settings.observe(AppSettings.RULES),
        settings.observe(AppSettings.SAVE_FOLDER),
    ) { p, rules, folder -> p.copy(rules = rules, folder = folder) }

    private val env = combine(remote.pcs, remote.linkStates, prefs) { pcs, links, p -> Env(pcs, links, p) }

    private val local = combine(
        handle.getStateFlow<ArrayList<String>>(LINKS, arrayListOf()),
        handle.getStateFlow<String?>(TITLE, null),
        handle.getStateFlow<String?>(PC, null),
        handle.getStateFlow<String?>(QUALITY, null),
        combine(
            handle.getStateFlow(QUEUE, -1),
            handle.getStateFlow<String?>(FOLDER, null),
            handle.getStateFlow(EXPANDED, false),
            handle.getStateFlow<String?>(PHONE_FOLDER, null),
            handle.getStateFlow<BrowserVisit?>(VISIT, null),
        ) { q, f, e, pf, v -> listOf(q, f, e, pf, v) },
    ) { links, title, pc, quality, t ->
        Local(links, title, pc, quality, t[0] as Int, t[1] as String?, t[2] as Boolean, t[3] as String?, t[4] as BrowserVisit?)
    }

    private data class Extras(
        val formatId: String?,
        val subLang: String?,
        val clipStart: String,
        val clipEnd: String,
        val startAt: Long?,
        val checksum: String,
    )

    private val extras = combine(
        handle.getStateFlow<String?>(FORMAT, null),
        handle.getStateFlow<String?>(SUBS, null),
        combine(handle.getStateFlow(CLIP_START, ""), handle.getStateFlow(CLIP_END, "")) { a, b -> a to b },
        handle.getStateFlow(LATER, -1L),
        handle.getStateFlow(SHA, ""),
    ) { f, sub, clip, later, sha -> Extras(f, sub, clip.first, clip.second, later.takeIf { it > 0 }, sha) }

    val state: StateFlow<AddUiState> = combine(env, local, transient, extras) { e, l, t, x -> build(e, l, t, x) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AddUiState())

    init {
        viewModelScope.launch {
            handle.getStateFlow<ArrayList<String>>(LINKS, arrayListOf()).map { l -> l.filter(::looksLikePage) }
                .distinctUntilChanged().collectLatest { pages ->
                    val todo = pages.filter { it !in transient.value.probed }.chunked(PROBES_AT_ONCE)
                    for (batch in todo) coroutineScope {
                        for (url in batch) launch {
                            val file = try {
                                linkProbe.isFile(url)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                false
                            }
                            transient.update { it.copy(probed = it.probed + (url to file)) }
                        }
                    }
                }
        }
        viewModelScope.launch {
            // Many sites with a video on the page are not in our list, and the video engine may know them: look without being asked.
            state.map { s -> s.links.singleOrNull()?.takeIf { s.canTryAsVideo && (s.pcOnline || (s.deviceIsPhone && phone?.video != null)) } }
                .distinctUntilChanged().collect { page -> if (page != null) tryAsVideo() }
        }
        viewModelScope.launch {
            state.map { it.analyzeTarget }.distinctUntilChanged().collectLatest { target ->
                if (target == null) {
                    transient.update { it.copy(analysis = AnalysisUi.Idle) }
                    return@collectLatest
                }
                transient.update { it.copy(analysis = AnalysisUi.Loading) }
                if (target.pcId == PHONE_ID) {
                    val ui = try {
                        val a = phone?.video?.analyze(target.url, visit?.pageUrl) ?: return@collectLatest
                        AnalysisUi.Ready(
                            a.title, a.qualities.associate { it.wire to it.sizeBytes }, a.playlistCount.takeIf { a.isPlaylist },
                            formats = FormatMapping.fromVideo(a.formats), subtitles = a.subtitles,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: VideoException) {
                        if (e.failure in PAGE_REFUSED && takeWhatPlays(target.url)) return@collectLatest
                        AnalysisUi.Failed(e.message.orEmpty(), videoReason(e.failure), playFirst = canPlayFirst(target.url, e.failure))
                    } catch (e: Exception) {
                        AnalysisUi.Failed(VideoText.UNEXPECTED, FailureReason.OTHER)
                    }
                    transient.update { it.copy(analysis = ui) }
                    return@collectLatest
                }
                val result = try {
                    remote.analyze(target.pcId, target.url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                transient.update { it.copy(analysis = result.fold({ analysisReady(it) }, ::analysisFailed)) }
            }
        }
        viewModelScope.launch {
            state.map { it.queuesPcId }.distinctUntilChanged().collectLatest { pcId ->
                if (pcId == null) {
                    transient.update { it.copy(queues = emptyList(), folders = emptyList()) }
                    return@collectLatest
                }
                val reply = try {
                    remote.queues(pcId).getOrNull()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                transient.update {
                    it.copy(
                        queues = reply?.queues.orEmpty(),
                        folders = reply?.folders.orEmpty().sortedByDescending { f -> f.isDefault },
                    )
                }
            }
        }
    }

    /**
     * The site would not hand the video to the engine, but played it in the browser: download what it played. The link
     * is swapped, so the sheet looks at the new one by itself.
     */
    private fun takeWhatPlays(refused: String): Boolean {
        val from = visit ?: return false
        val playing = from.playing ?: return false
        if (refused != from.pageUrl || handle.get<ArrayList<String>>(LINKS) != arrayListOf(refused)) return false
        if (handle.get<String?>(TITLE) == null) handle[TITLE] = from.title
        handle[LINKS] = arrayListOf(playing)
        return true
    }

    /** Nothing has played yet, or the page is not open in GrabLine's browser at all; once it has, [takeWhatPlays] can help. */
    private fun canPlayFirst(refused: String, failure: VideoFailure): Boolean {
        val from = visit ?: return failure == VideoFailure.SIGN_IN || failure == VideoFailure.REFUSED
        return failure in PAGE_REFUSED && from.pageUrl == refused && from.playing == null
    }

    /** Set the shared links once; a restored instance keeps its own. */
    fun init(links: List<String>, sourceTitle: String?, torrentFileUri: String? = null, visit: BrowserVisit? = null) {
        if (!handle.get<ArrayList<String>>(LINKS).isNullOrEmpty()) return
        handle[TORRENT_URI] = torrentFileUri
        handle[VISIT] = visit
        handle[LINKS] = ArrayList(links)
        handle[TITLE] = sourceTitle
    }

    fun selectPc(id: String) {
        if (handle.get<String?>(PC) == id) return
        handle[PC] = id
        handle[QUEUE] = -1
        handle[FOLDER] = null
    }

    fun selectPhone() {
        if (phone != null) handle[PC] = PHONE_ID
    }

    /** A picked folder (SAF tree URI string) for this add only. */
    fun selectPhoneFolder(uri: String) { handle[PHONE_FOLDER] = uri }

    /** "Update the video engine" after "This site changed", then analyse again. */
    fun updateEngine() {
        val engine = phone?.video ?: return
        transient.update { it.copy(analysis = AnalysisUi.Loading) }
        viewModelScope.launch {
            engine.update()
            retryAnalyze()
        }
    }

    fun selectQuality(wire: String) { handle[QUALITY] = wire; handle[FORMAT] = null }

    /** A row under "More formats"; picking the same row again goes back to the chips. */
    fun selectFormat(id: String?) {
        val row = (state.value.analysis as? AnalysisUi.Ready)?.formats?.firstOrNull { it.id == id }
        handle[FORMAT] = if (row == null || handle.get<String?>(FORMAT) == id) null else id
        row?.presetWire?.takeIf { it in state.value.qualityOptions }?.let { handle[QUALITY] = it }
    }
    fun selectSubtitles(lang: String?) { handle[SUBS] = lang }
    fun setClipStart(text: String) { handle[CLIP_START] = text.take(10) }
    fun setClipEnd(text: String) { handle[CLIP_END] = text.take(10) }
    /** Epoch millis from StartLater.nextOccurrence, or null for "start now". */
    fun setStartLater(startAt: Long?) { handle[LATER] = startAt ?: -1L }
    fun setChecksum(text: String) { handle[SHA] = text.take(200) }
    fun selectQueue(id: Int?) { handle[QUEUE] = id ?: -1 }
    fun selectFolder(id: String?) { handle[FOLDER] = id }
    fun toggleLinks() { handle[EXPANDED] = !(handle.get<Boolean>(EXPANDED) ?: false) }
    /** Set when the sheet was opened from GrabLine's browser. */
    private val visit: BrowserVisit? get() = handle.get<BrowserVisit?>(VISIT)

    /** A web link the extension rules call a page: the server decides whether it is really a file. */
    private fun looksLikePage(link: String): Boolean {
        if (visit?.knownFile == true) return false
        val t = link.trim()
        return (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) &&
            LinkKind.classify(t) == LinkKind.PAGE
    }

    /** The link's kind, with a probed file counted as a file. */
    private fun kindOf(link: String, probed: Map<String, Boolean>, asVideo: Set<String> = transient.value.asVideo): LinkKind {
        val kind = LinkKind.classify(link)
        if (visit?.knownFile == true && visit?.mimeType?.contains("bittorrent", ignoreCase = true) == true) return LinkKind.TORRENT
        // The browser was handed a file here, whatever the address looks like.
        if (visit?.knownFile == true && (kind == LinkKind.PAGE || kind == LinkKind.VIDEO)) return LinkKind.FILE
        // What the browser saw playing is media, also behind an address without a file ending.
        if (visit?.knownVideo == true && kind == LinkKind.PAGE) return LinkKind.VIDEO
        if (kind == LinkKind.PAGE && link in asVideo) return LinkKind.VIDEO
        return if (kind == LinkKind.PAGE && probed[link] == true) LinkKind.FILE else kind
    }

    fun retryAnalyze() = transient.update { it.copy(retry = it.retry + 1) }
    fun tryAsVideo() = transient.update { it.copy(asVideo = it.asVideo + state.value.links) }
    fun consumeSent() = transient.update { it.copy(sent = null) }

    fun startNow() {
        val s = state.value
        if (s.deviceIsPhone) return startOnPhone(s)
        val pc = s.selectedPc ?: return
        if (!s.canStart || s.sending) return
        transient.update { it.copy(sending = true, notice = null) }
        viewModelScope.launch {
            var queued = 0
            var duplicates = 0
            var failed = false
            val single = s.links.size == 1
            val title = if (single) (handle.get<String?>(TITLE) ?: (s.analysis as? AnalysisUi.Ready)?.title) else null
            try {
                val probed = transient.value.probed
                for (link in s.links) {
                    val kind = kindOf(link, probed)
                    if (kind == LinkKind.PAGE) continue
                    // A .torrent file can only be downloaded on this phone; PCs get magnet and web links.
                    if (link.startsWith(TorrentRouting.FILE_PREFIX)) continue
                    // Server links use logins saved on this phone, so only the phone downloads them.
                    if (kind == LinkKind.CLOUD) continue
                    val result = remote.send(
                        pcId = pc.id,
                        url = link,
                        title = title,
                        quality = if (kind == LinkKind.VIDEO) s.quality else null,
                        queueId = s.queueId,
                        folderId = s.folderId,
                    )
                    when (result) {
                        is EnqueueResult.Queued -> queued++
                        EnqueueResult.DuplicateShare -> duplicates++
                        EnqueueResult.PcRemoved -> failed = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
            }
            if (queued > 0) runCatching { settings.set(LAST_PC, pc.id) }
            transient.update {
                when {
                    queued > 0 -> it.copy(
                        sending = false,
                        sent = SentResult(if (pc.online) SendOutcome.SENT else SendOutcome.WILL_SEND_LATER, pc.name),
                    )
                    failed -> it.copy(sending = false, notice = Notice.SEND_FAILED)
                    else -> it.copy(sending = false, notice = Notice.ALREADY_SENT)
                }
            }
            if (queued == 0) {
                delay(2_500)
                transient.update { it.copy(notice = null) }
            }
        }
    }

    private fun startOnPhone(s: AddUiState) {
        val engine = phone ?: return
        if (!s.canStart || s.sending) return
        transient.update { it.copy(sending = true, notice = null) }
        viewModelScope.launch {
            var added = 0
            var failed = false
            val single = s.links.size == 1
            val title = if (single) (handle.get<String?>(TITLE) ?: (s.analysis as? AnalysisUi.Ready)?.title) else null
            val from = visit
            val folderUri = s.phoneFolder.takeIf { it.startsWith("content:") }
            try {
                val probed = transient.value.probed
                for (link in s.links) {
                    val kind = kindOf(link, probed)
                    if (kind == LinkKind.PAGE || DrmGuard.refusal(link) != null) continue
                    val video = kind == LinkKind.VIDEO
                    val quality = if (video) s.quality else null
                    val torrentFile = link.startsWith(TorrentRouting.FILE_PREFIX)
                    val spec = if (video) s.formatId?.let { id -> s.formatRows.firstOrNull { it.id == id }?.spec } else null
                    engine.add(
                        PhoneAddRequest(
                            url = link, title = if (torrentFile) null else title, folderUri = folderUri, quality = quality,
                            torrentFileUri = if (torrentFile) handle.get<String?>(TORRENT_URI) else null,
                            torrentFileName = if (torrentFile) link.removePrefix(TorrentRouting.FILE_PREFIX) else null,
                            startAt = s.startAt,
                            sha256 = if (single) Checksum.normalize(s.checksum) else null,
                            formatSpec = spec,
                            subtitleLang = if (video) s.subtitleLang else null,
                            clipStartSec = if (video) ClipTime.parse(s.clipStart) else null,
                            clipEndSec = if (video) ClipTime.parse(s.clipEnd) else null,
                            pageUrl = from?.pageUrl, expectedType = from?.mimeType, asFile = from?.knownFile == true,
                        ),
                    )
                    added++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
            }
            if (added > 0) runCatching { settings.set(LAST_PC, PHONE_ID) }
            transient.update {
                when {
                    added > 0 -> it.copy(sending = false, sent = SentResult(SendOutcome.ADDED_ON_PHONE, "", added))
                    else -> it.copy(sending = false, notice = Notice.SEND_FAILED)
                }
            }
            if (added == 0) {
                delay(2_500)
                transient.update { it.copy(notice = null) }
            }
        }
    }

    private fun analysisReady(reply: AnalysisReply): AnalysisUi {
        val sizes = reply.qualities.associate { it.label.lowercase() to it.sizeBytes }
        return AnalysisUi.Ready(reply.title, sizes, formats = FormatMapping.fromPc(reply.qualities, ALL_QUALITIES))
    }

    private fun videoReason(f: VideoFailure) = when (f) {
        VideoFailure.NO_MEDIA -> FailureReason.NO_MEDIA
        VideoFailure.DRM -> FailureReason.DRM
        VideoFailure.SITE_CHANGED -> FailureReason.SITE_CHANGED
        VideoFailure.LIVE, VideoFailure.NOT_FOUND, VideoFailure.NO_VIDEO -> FailureReason.UNAVAILABLE
        VideoFailure.SIGN_IN -> FailureReason.SIGN_IN
        else -> FailureReason.OTHER
    }

    private fun analysisFailed(e: Throwable): AnalysisUi {
        val failure = e as? RemoteFailure
        val message = failure?.userMessage ?: ErrorMessages.forCode(ErrorCode.INTERNAL)
        val reason = when {
            failure?.reason == "noMedia" -> FailureReason.NO_MEDIA
            failure?.reason == "drm" -> FailureReason.DRM
            // Older fakes and messages without a reason: fall back to the text.
            message == ErrorMessages.failedByReason["noMedia"] -> FailureReason.NO_MEDIA
            message.contains("DRM") -> FailureReason.DRM
            else -> FailureReason.OTHER
        }
        return AnalysisUi.Failed(message, reason)
    }

    private fun build(e: Env, l: Local, t: Transient, x: Extras): AddUiState {
        val pcs = e.pcs.filter { it.removedAt == null }.map { PcOption(it.pcId, it.name, e.links[it.pcId] is PcLinkState.Online) }
        val phoneOk = phone != null
        val valid = pcs.map { it.id }.toSet() + listOfNotNull(PHONE_ID.takeIf { phoneOk })
        val rule = l.links.firstOrNull()?.let { RulesCodec.decode(e.prefs.rules)[RuleRouting.typeOf(it)] }
        val hasTorrentFile = l.links.any { it.startsWith(TorrentRouting.FILE_PREFIX) }
        val chosen = l.pc?.takeIf { it in valid }
            ?: PHONE_ID.takeIf { phoneOk && (hasTorrentFile || l.links.any { LinkKind.classify(it) == LinkKind.CLOUD }) }
            ?: rule?.takeIf { it in valid }
            ?: e.prefs.device.takeIf { it in valid }
            // The sign-in a browser download may need works on this phone only.
            ?: PHONE_ID.takeIf { phoneOk && l.visit != null }
            ?: e.prefs.lastPc.takeIf { it in valid }
            ?: pcs.firstOrNull()?.id
            ?: PHONE_ID.takeIf { phoneOk }
        val isPhone = chosen == PHONE_ID
        val pcId = chosen.takeIf { !isPhone }
        val pc = pcs.firstOrNull { it.id == pcId }
        val online = pc?.online == true
        val kinds = l.links.map { kindOf(it, t.probed) }
        val checking = l.links.any { looksLikePage(it) && it !in t.probed }
        val allPages = l.links.isNotEmpty() && !checking && kinds.all { it == LinkKind.PAGE }
        val hasVideo = kinds.any { it == LinkKind.VIDEO }
        val analysis = if (online || isPhone) t.analysis else AnalysisUi.Idle
        val refusal = if (isPhone) l.links.firstNotNullOfOrNull { DrmGuard.refusal(it) } else null
        val refused = if (refusal != null) l.links.count { DrmGuard.refusal(it) != null } else 0
        val refusedUpFront = refusal.takeIf { refused == l.links.size }
        val blocked = if (isPhone) {
            refusedUpFront
                ?: (analysis as? AnalysisUi.Failed)?.takeIf { it.reason in BLOCKING }?.message
        } else {
            null
        }
        val noMedia = (analysis as? AnalysisUi.Failed)?.reason == FailureReason.NO_MEDIA
        val notDownloadable = allPages || noMedia || blocked != null
        val phoneAdds = if (isPhone) l.links.indices.count { kinds[it] != LinkKind.PAGE && DrmGuard.refusal(l.links[it]) == null } else 0

        val options = when (analysis) {
            is AnalysisUi.Ready -> ALL_QUALITIES.filter { it == "best" || it in analysis.sizes }
            is AnalysisUi.Failed -> listOf("best")
            else -> ALL_QUALITIES
        }
        val quality = l.quality?.takeIf { it in options }
            ?: defaultQuality(e.prefs).takeIf { it in options }
            ?: "best"

        val queues = if (online) t.queues else emptyList()
        val folders = if (online) t.folders else emptyList()
        val queueId = l.queue.takeIf { id -> id >= 0 && queues.any { it.id == id.toLong() } }
        val folderId = l.folder?.takeIf { id -> folders.any { it.id == id } }

        val single = l.links.size == 1
        val ready = analysis as? AnalysisUi.Ready
        val formatRows = ready?.formats.orEmpty()
        val formatId = x.formatId?.takeIf { id -> formatRows.any { it.id == id } }
        val subtitleLang = x.subLang?.takeIf { lang -> ready?.subtitles.orEmpty().any { it.lang == lang } }
        val phoneVideo = isPhone && hasVideo && !notDownloadable
        val clipValid = ClipTime.isValid(x.clipStart, x.clipEnd)
        val checksumValid = Checksum.isAcceptable(x.checksum)
        val showChecksum = isPhone && single && !allPages && !notDownloadable
        val target = when {
            pcId != null && online && single && kinds[0] == LinkKind.VIDEO -> AnalyzeTarget(pcId, l.links[0], t.retry)
            isPhone && phone?.video != null && single && kinds[0] == LinkKind.VIDEO && refusedUpFront == null ->
                // Never tied to [blocked]: that comes from the answer, and dropping the question would drop the answer and ask again.
                AnalyzeTarget(PHONE_ID, l.links[0], t.retry)
            else -> null
        }
        return AddUiState(
            ready = true,
            links = l.links,
            kind = kinds.firstOrNull(),
            title = l.sourceTitle ?: (analysis as? AnalysisUi.Ready)?.title,
            linksExpanded = l.expanded,
            pcs = pcs,
            selectedPcId = pcId,
            pcOnline = online,
            showQuality = hasVideo && !notDownloadable,
            qualityOptions = options,
            quality = quality,
            sizes = (analysis as? AnalysisUi.Ready)?.sizes.orEmpty(),
            analysis = analysis,
            queues = queues,
            folders = folders,
            queueId = queueId,
            folderId = folderId,
            notDownloadable = notDownloadable,
            canTryAsVideo = allPages,
            checking = checking,
            canStart = if (isPhone) phoneAdds > 0 && !checking && !notDownloadable && (!phoneVideo || clipValid) && (!showChecksum || checksumValid)
            else pc != null && !checking && !notDownloadable &&
                l.links.any { !it.startsWith(TorrentRouting.FILE_PREFIX) && kindOf(it, t.probed).let { k -> k != LinkKind.CLOUD && k != LinkKind.PAGE } },
            torrentFileNeedsPhone = !isPhone && hasTorrentFile,
            sending = t.sending,
            notice = t.notice,
            sent = t.sent,
            analyzeTarget = target,
            queuesPcId = if (pcId != null && online && !allPages) pcId else null,
            phoneAvailable = phoneOk,
            deviceIsPhone = isPhone,
            phoneFolder = l.phoneFolder ?: e.prefs.folder,
            phoneAddCount = phoneAdds,
            blockedMessage = blocked,
            skippedMessage = refusal.takeIf { blocked == null },
            formatRows = formatRows,
            formatId = formatId,
            subtitleOptions = if (isPhone) ready?.subtitles.orEmpty() else emptyList(),
            subtitleLang = if (isPhone) subtitleLang else null,
            clipStart = x.clipStart,
            clipEnd = x.clipEnd,
            clipValid = clipValid,
            canStartLater = isPhone && phoneAdds > 0 && !notDownloadable,
            startAt = if (isPhone) x.startAt else null,
            checksum = x.checksum,
            checksumValid = checksumValid,
            showChecksum = showChecksum,
            showClip = phoneVideo,
        )
    }

    private fun defaultQuality(p: Prefs): String = when (p.quality) {
        "1080p" -> "1080p"
        "720p" -> "720p"
        "audio" -> p.audio.takeIf { it in ALL_QUALITIES } ?: "mp3"
        else -> "best" // "ask" and "best"
    }

    companion object {
        private const val PROBES_AT_ONCE = 4
        /** Trying anyway can't work: say why instead of offering Download. */
        private val BLOCKING = setOf(FailureReason.DRM, FailureReason.UNAVAILABLE)
        const val LINKS = "add_links"
        const val TITLE = "add_title"
        const val PC = "add_pc"
        const val QUALITY = "add_quality"
        const val QUEUE = "add_queue"
        const val FOLDER = "add_folder"
        const val EXPANDED = "add_expanded"
        const val PHONE_FOLDER = "add_phone_folder"
        const val FORMAT = "add_format"
        const val SUBS = "add_subs"
        const val CLIP_START = "add_clip_start"
        const val CLIP_END = "add_clip_end"
        const val LATER = "add_later"
        const val TORRENT_URI = "add_torrent_uri"
        const val SHA = "add_sha"
        const val VISIT = "add_visit"

        /** The site holds something back from the engine that it may give the browser. */
        private val PAGE_REFUSED = setOf(VideoFailure.SIGN_IN, VideoFailure.REFUSED, VideoFailure.SITE_CHANGED)

        /** The last PC a link was sent to ("" = none yet). */
        val LAST_PC = Setting(stringPreferencesKey("add_last_pc"), "")

        /** Wire values (lower case, PROTOCOL.md `download.quality`), in chip order. */
        val ALL_QUALITIES = listOf("best", "2160p", "1440p", "1080p", "720p", "480p", "360p", "mp3", "m4a", "flac")
    }
}
