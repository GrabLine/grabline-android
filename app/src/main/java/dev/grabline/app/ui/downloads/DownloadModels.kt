package dev.grabline.app.ui.downloads

import dev.grabline.app.data.PcJobWithPc
import dev.grabline.app.engine.EngineText
import dev.grabline.app.engine.PhoneJob
import dev.grabline.app.engine.PhoneJobStatus
import dev.grabline.app.remote.connection.PcLinkState
import dev.grabline.app.remote.protocol.JobStatus
import dev.grabline.app.ui.entry.LinkKind

/** Where a download runs. Phone rows arrive in Phase 2. */
sealed interface Device {
    data object Phone : Device
    data class Pc(val pcId: String, val name: String) : Device
}

enum class RowStatus { Queued, Downloading, Paused, WaitingNetwork, WaitingWifi, WaitingCharging, Done, Failed, Cancelled, Unknown }

/** What a user can ask for; [wire] is the `control` action. */
enum class RowAction(val wire: String) {
    Pause("pause"), Resume("resume"), Cancel("cancel"), Retry("retry"), Remove("remove"),

    /** Phone only: "Download now anyway" for a job held back by Wi-Fi only. */
    AllowMobileData("allowMobileData");

    /** Cancel and remove act at once with a 5-second Undo. */
    val undoable: Boolean get() = this == Cancel || this == Remove
}

data class DownloadRow(
    val key: String,
    val device: Device,
    val jobId: Long,
    val name: String,
    val url: String,
    val status: RowStatus,
    val downloaded: Long = 0,
    val total: Long? = null,
    val speed: Long = 0,
    val etaSeconds: Long? = null,
    val error: String? = null,
    val queueId: Long? = null,
    /** The PC this row lives on cannot be reached right now: row greyed. */
    val offline: Boolean = false,
    val lastSeenAt: Long? = null,
    /** Plain-words notice shown under a phone row. */
    val notice: String? = null,
    /** Connections in use (phone jobs). */
    val connections: Int = 0,
    /** content:// URI of a finished phone file, for Open and Share. */
    val fileUri: String? = null,
    /** PC rows: the PC would let this phone copy the finished file (`fetchable`). */
    val fetchable: Boolean = false,
    /** Phone rows: this is a copy from a PC (Transfers screen). */
    val isTransfer: Boolean = false,
    /** Phone torrent jobs: peers, ratio, files, sequential and seeding state. */
    val torrent: dev.grabline.app.engine.TorrentDetails? = null,
    /** When the download was added (ms since 1970); the All list is newest first across devices. */
    val createdAtMs: Long = 0,
    /** Phone rows the site turned away: the page to open in GrabLine's browser instead. */
    val browserUrl: String? = null,
) {
    val isPhone: Boolean get() = device is Device.Phone
    val waiting: Boolean
        get() = status == RowStatus.WaitingNetwork || status == RowStatus.WaitingWifi || status == RowStatus.WaitingCharging

    /** Null when the size is unknown (indeterminate bar). */
    val progress: Float?
        get() = if (status == RowStatus.Done) 1f
        else total?.takeIf { it > 0 }?.let { (downloaded.toFloat() / it).coerceIn(0f, 1f) }

    val timeLeftSeconds: Long?
        get() {
            if (status != RowStatus.Downloading) return null
            etaSeconds?.takeIf { it >= 0 }?.let { return it }
            val t = total ?: return null
            return if (speed > 0 && t > downloaded) (t - downloaded + speed - 1) / speed else null
        }

    val pcId: String? get() = (device as? Device.Pc)?.pcId

    /** Actions the PC accepts from this status (PROTOCOL.md `control`); none while the PC is unreachable. */
    val actions: List<RowAction>
        get() = if (offline) emptyList() else when (status) {
            RowStatus.WaitingWifi -> listOf(RowAction.AllowMobileData, RowAction.Pause, RowAction.Cancel, RowAction.Remove)
            RowStatus.Queued, RowStatus.Downloading, RowStatus.WaitingNetwork, RowStatus.WaitingCharging ->
                listOf(RowAction.Pause, RowAction.Cancel, RowAction.Remove)
            RowStatus.Paused -> listOf(RowAction.Resume, RowAction.Cancel, RowAction.Remove)
            RowStatus.Failed, RowStatus.Cancelled -> listOf(RowAction.Retry, RowAction.Remove)
            RowStatus.Done -> listOf(RowAction.Remove)
            RowStatus.Unknown -> emptyList()
        }

    /** Swipe start-to-end: pause, resume or retry. */
    val swipeStartAction: RowAction? get() = actions.firstOrNull { it == RowAction.Pause || it == RowAction.Resume || it == RowAction.Retry }

    /** Swipe end-to-start: cancel, or remove once there is nothing to cancel. */
    val swipeEndAction: RowAction?
        get() = if (RowAction.Cancel in actions) RowAction.Cancel else if (RowAction.Remove in actions) RowAction.Remove else null
}

fun rowKey(pcId: String, jobId: Long) = "pc:$pcId:$jobId"

/** Stand-in "PC id" that routes and saved selections use for the phone itself. */
const val PHONE_ID = "phone"

fun phoneRowKey(jobId: Long) = "phone:$jobId"

/** The list row key for a (device id, job id) pair as used by details routes and the two-pane selection. */
fun detailsRowKey(deviceId: String, jobId: Long) = if (deviceId == PHONE_ID) phoneRowKey(jobId) else rowKey(deviceId, jobId)

fun phoneStatusOf(s: PhoneJobStatus): RowStatus = when (s) {
    PhoneJobStatus.QUEUED -> RowStatus.Queued
    PhoneJobStatus.DOWNLOADING -> RowStatus.Downloading
    PhoneJobStatus.PAUSED -> RowStatus.Paused
    PhoneJobStatus.WAITING_NETWORK -> RowStatus.WaitingNetwork
    PhoneJobStatus.WAITING_WIFI -> RowStatus.WaitingWifi
    PhoneJobStatus.WAITING_CHARGING -> RowStatus.WaitingCharging
    PhoneJobStatus.COMPLETED -> RowStatus.Done
    PhoneJobStatus.FAILED -> RowStatus.Failed
    PhoneJobStatus.CANCELLED -> RowStatus.Cancelled
}

fun phoneRow(j: PhoneJob) = DownloadRow(
    key = phoneRowKey(j.id),
    device = Device.Phone,
    jobId = j.id,
    name = j.name.ifBlank { j.url },
    url = j.url,
    status = phoneStatusOf(j.status),
    downloaded = j.downloaded,
    total = j.total,
    speed = j.speed,
    etaSeconds = j.etaSeconds,
    error = j.error,
    // How a file could be fetched no longer matters once it is here.
    notice = j.notice?.takeIf { it.isNotBlank() && !(j.status == PhoneJobStatus.COMPLETED && it == EngineText.NO_RESUME) },
    connections = j.connections,
    fileUri = j.fileUri,
    isTransfer = j.isTransfer,
    torrent = j.torrent,
    createdAtMs = j.createdAt,
    browserUrl = if (j.needsBrowser) j.pageUrl ?: j.url else null,
)

fun statusOf(wire: String): RowStatus = when (JobStatus.fromWire(wire)) {
    JobStatus.QUEUED -> RowStatus.Queued
    JobStatus.DOWNLOADING -> RowStatus.Downloading
    JobStatus.PAUSED -> RowStatus.Paused
    JobStatus.COMPLETED -> RowStatus.Done
    JobStatus.FAILED -> RowStatus.Failed
    JobStatus.CANCELLED -> RowStatus.Cancelled
    JobStatus.UNKNOWN -> RowStatus.Unknown
}

private fun unreachable(state: PcLinkState?) =
    state is PcLinkState.Offline || state is PcLinkState.IdentityChanged || state is PcLinkState.PairingRemoved

fun toRow(item: PcJobWithPc, link: PcLinkState?): DownloadRow {
    val j = item.job
    val offline = unreachable(link)
    val seen = (link as? PcLinkState.Offline)?.lastSeenAt ?: item.pcLastSeenAt
    return DownloadRow(
        key = rowKey(j.pcId, j.jobId),
        device = Device.Pc(j.pcId, item.pcName),
        createdAtMs = (j.createdAt ?: 0) * 1000, // the PC protocol sends Unix seconds
        jobId = j.jobId,
        name = j.name.ifBlank { j.url },
        url = j.url,
        status = statusOf(j.status),
        downloaded = j.downloaded,
        total = j.total,
        speed = j.speed ?: 0,
        etaSeconds = j.etaSeconds,
        error = j.error,
        queueId = j.queueId?.toLong(),
        offline = offline,
        lastSeenAt = if (offline) seen else null,
        fetchable = j.fetchable,
    )
}

sealed interface DeviceFilter {
    data object Phone : DeviceFilter
    data class Pc(val pcId: String) : DeviceFilter

    fun encode(): String = when (this) { Phone -> "phone"; is Pc -> "pc:$pcId" }

    companion object {
        fun decode(s: String): DeviceFilter? = when {
            s == "phone" -> Phone
            s.startsWith("pc:") -> Pc(s.removePrefix("pc:"))
            else -> null
        }
    }
}

enum class StateFilter {
    Active, Done, Failed;

    fun matches(status: RowStatus): Boolean = when (this) {
        Active -> status == RowStatus.Queued || status == RowStatus.Downloading || status == RowStatus.Paused ||
            status == RowStatus.WaitingNetwork || status == RowStatus.WaitingWifi || status == RowStatus.WaitingCharging
        Done -> status == RowStatus.Done
        Failed -> status == RowStatus.Failed
    }
}

/** Device chips combine with OR, state chips with OR, and the two axes with AND. */
fun DownloadRow.matches(devices: Set<DeviceFilter>, states: Set<StateFilter>): Boolean {
    val deviceOk = devices.isEmpty() || devices.any {
        when (it) {
            DeviceFilter.Phone -> device is Device.Phone
            is DeviceFilter.Pc -> (device as? Device.Pc)?.pcId == it.pcId
        }
    }
    return deviceOk && (states.isEmpty() || states.any { it.matches(status) })
}

/** The words typed into the search box, against the name and the address. */
fun DownloadRow.matchesText(query: String): Boolean {
    val q = query.trim()
    return q.isEmpty() || name.contains(q, ignoreCase = true) || url.contains(q, ignoreCase = true)
}

/** What a file is, from its name: the same groups as the desktop app (type_icon_name in app/ui/icons.py). */
enum class FileKind {
    Video, Audio, Image, Document, Archive, Program, Torrent;

    companion object {
        private val byExtension = mapOf(
            Video to "mp4 mkv webm mov avi m4v 3gp ts", Audio to "mp3 m4a flac wav ogg opus m4b aac",
            Image to "jpg jpeg png gif webp heic svg bmp", Archive to "zip rar 7z tar gz xz bz2 zst",
            Program to "exe msi dmg deb appimage iso apk apks xapk", Torrent to "torrent",
        ).flatMap { (kind, all) -> all.split(' ').map { it to kind } }.toMap()

        fun of(name: String): FileKind =
            if (name.startsWith("magnet:")) Torrent else byExtension[name.substringAfterLast('.', "").lowercase()] ?: Document
    }
}

val DownloadRow.kind: FileKind
    get() {
        if (torrent != null) return FileKind.Torrent
        val byName = FileKind.of(name)
        // A video keeps its title, without an ending, until it is finished.
        return if (byName == FileKind.Document && LinkKind.classify(url) == LinkKind.VIDEO) FileKind.Video else byName
    }

/** Plain-words status; the Android version reads strings_downloads.xml. */
interface StatusStrings {
    fun queued(): String
    fun downloading(): String
    fun paused(): String
    fun waitingNetwork(): String = "Waiting for network"
    fun waitingWifi(): String = "Waiting for Wi-Fi"
    fun waitingCharging(): String = "Waiting to charge"
    fun done(): String
    fun failed(error: String?): String
    fun cancelled(): String
    fun unknown(): String
}

fun statusText(row: DownloadRow, s: StatusStrings): String = when (row.status) {
    RowStatus.Queued -> s.queued()
    RowStatus.Downloading -> s.downloading()
    RowStatus.Paused -> s.paused()
    RowStatus.WaitingNetwork -> s.waitingNetwork()
    RowStatus.WaitingWifi -> s.waitingWifi()
    RowStatus.WaitingCharging -> s.waitingCharging()
    RowStatus.Done -> s.done()
    RowStatus.Failed -> s.failed(row.error?.takeIf { it.isNotBlank() })
    RowStatus.Cancelled -> s.cancelled()
    RowStatus.Unknown -> s.unknown()
}
