package dev.grabline.app.ui.stats

import dev.grabline.app.engine.PhoneJob
import dev.grabline.app.engine.PhoneJobStatus
import dev.grabline.app.ui.downloads.FileKind
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

data class Tally(val files: Int = 0, val bytes: Long = 0) {
    operator fun plus(size: Long) = Tally(files + 1, bytes + size)
}

data class PhoneStats(
    val today: Tally = Tally(),
    val week: Tally = Tally(),
    val month: Tally = Tally(),
    val all: Tally = Tally(),
    /** Biggest first; kinds with no files are left out. */
    val kinds: List<Pair<FileKind, Tally>> = emptyList(),
)

/** What this phone finished, by the same periods as the desktop app: today, since Monday, since the 1st, all. */
fun phoneStats(jobs: List<PhoneJob>, now: Instant, zone: ZoneId): PhoneStats {
    val day = now.atZone(zone).toLocalDate()
    val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val first = day.withDayOfMonth(1)
    var stats = PhoneStats()
    val kinds = mutableMapOf<FileKind, Tally>()
    for (job in jobs) {
        val end = job.finishedAt
        if (job.status != PhoneJobStatus.COMPLETED || end == null) continue
        val size = job.total ?: job.downloaded
        val on = Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
        stats = stats.copy(
            today = if (on >= day) stats.today + size else stats.today,
            week = if (on >= monday) stats.week + size else stats.week,
            month = if (on >= first) stats.month + size else stats.month,
            all = stats.all + size,
        )
        val kind = if (job.torrent != null) FileKind.Torrent else if (job.isVideo && FileKind.of(job.name) == FileKind.Document) FileKind.Video else FileKind.of(job.name)
        kinds[kind] = (kinds[kind] ?: Tally()) + size
    }
    return stats.copy(kinds = kinds.toList().sortedByDescending { it.second.bytes })
}
