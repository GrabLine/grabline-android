package dev.grabline.app.engine.video

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class YtDlpFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bundled = File("src/main/res/raw/ytdlp")

    private fun zip(vararg files: Pair<String, String>): File = tmp.newFile().also { f ->
        f.outputStream().use { out ->
            out.write("#!/usr/bin/env python3\n".toByteArray())
            ZipOutputStream(out).use { z -> files.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        }
    }

    @Test fun theBundledVersionIsTheOneInTheCode() {
        assertEquals(YtDlpFiles.BUNDLED, YtDlpFiles.version(bundled))
    }

    @Test fun theBundledProgramUnpacksInPlace() {
        val program = File(tmp.newFolder("yt-dlp"), "yt-dlp")
        bundled.copyTo(program)
        assertTrue(YtDlpFiles.unpack(program))
        assertTrue(program.isDirectory && File(program, "__main__.py").isFile && File(program, "yt_dlp/YoutubeDL.py").length() > 10_000)
        assertEquals(YtDlpFiles.BUNDLED, YtDlpFiles.version(program))
        assertEquals("nothing else left", listOf("yt-dlp"), program.parentFile!!.list()!!.toList())
        assertFalse("already unpacked", YtDlpFiles.unpack(program))
    }

    @Test fun aDamagedZipStaysAsItWas() {
        val broken = tmp.newFile().apply { writeText("not a zip") }
        assertFalse(YtDlpFiles.unpack(broken))
        assertEquals("not a zip", broken.readText())
        assertNull(YtDlpFiles.version(broken))
        assertNull(YtDlpFiles.version(File(tmp.root, "missing")))
    }

    @Test fun anEntryThatPointsOutsideIsRefused() {
        val evil = zip("yt_dlp/version.py" to "__version__ = '2026.01.01'", "__main__.py" to "", "../../evil.py" to "x")
        assertFalse(YtDlpFiles.unpack(evil))
        assertTrue(evil.isFile)
    }

    @Test fun versionsCompareAsDates() {
        assertTrue(YtDlpFiles.isOlder("2025.11.12", "2026.12.12"))
        assertTrue(YtDlpFiles.isOlder("2026.9.30", "2026.12.12"))
        assertTrue(YtDlpFiles.isOlder("2026.12.12", "2026.12.12.233001"))
        assertFalse(YtDlpFiles.isOlder("2026.12.12", "2026.12.12"))
        assertFalse(YtDlpFiles.isOlder("2027.01.02", "2026.12.12"))
    }
}
