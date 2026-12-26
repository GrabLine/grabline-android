package dev.grabline.app.ui.stats

import dev.grabline.app.engine.PhoneJobStatus
import dev.grabline.app.ui.downloads.FileKind
import dev.grabline.app.ui.downloads.phoneJob
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneStatsTest {
    private val now = Instant.parse("2026-12-16T12:00:00Z") // a Wednesday

    private fun done(id: Long, name: String, size: Long, at: String) =
        phoneJob(id, PhoneJobStatus.COMPLETED).copy(name = name, total = size, finishedAt = Instant.parse(at).toEpochMilli())

    @Test fun periodsAndKinds() {
        val stats = phoneStats(
            listOf(
                done(1, "a.mp4", 100, "2026-12-16T01:00:00Z"),
                done(2, "b.zip", 20, "2026-12-14T00:00:00Z"), // Monday counts
                done(3, "c.zip", 5, "2026-12-13T23:59:00Z"), // Sunday is last week
                done(4, "d.pdf", 1, "2026-11-30T10:00:00Z"),
                phoneJob(5, PhoneJobStatus.FAILED),
            ),
            now, ZoneOffset.UTC,
        )
        assertEquals(Tally(1, 100), stats.today)
        assertEquals(Tally(2, 120), stats.week)
        assertEquals(Tally(3, 125), stats.month)
        assertEquals(Tally(4, 126), stats.all)
        assertEquals(listOf(FileKind.Video to Tally(1, 100), FileKind.Archive to Tally(2, 25), FileKind.Document to Tally(1, 1)), stats.kinds)
    }
}
