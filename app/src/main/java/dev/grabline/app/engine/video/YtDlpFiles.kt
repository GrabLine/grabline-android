package dev.grabline.app.engine.video

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * yt-dlp ships as one zipped Python program. Python cannot keep compiled code for a zip, so every run compiled all of
 * it again (3.5 s on a Redmi 12). Unpacked into a folder of the same name, Python keeps the compiled files next to the
 * source and starts in 1 s. The library runs "yt-dlp" by path, and Python accepts a folder there just as well.
 */
object YtDlpFiles {
    /** The version in res/raw/ytdlp, which replaces the library's older copy. YtDlpFilesTest keeps the two in step. */
    const val BUNDLED = "2026.12.12"

    private const val VERSION_FILE = "yt_dlp/version.py"
    private val VERSION = Regex("""__version__\s*=\s*['"]([^'"]+)['"]""")

    /** The version of a zipped or unpacked yt-dlp, or null when there is none or it is damaged. */
    fun version(ytdlp: File): String? = runCatching {
        val text = if (ytdlp.isDirectory) File(ytdlp, VERSION_FILE).readText() else ytdlp.inputStream().use(::versionText)
        VERSION.find(text.orEmpty())?.groupValues?.get(1)
    }.getOrNull()

    private fun versionText(zip: InputStream): String? = entries(zip) { name, input ->
        if (name == VERSION_FILE) input.readBytes().decodeToString() else null
    }

    /** Versions are dates ("2026.12.12", or with a fourth number for nightlies). */
    fun isOlder(version: String, than: String): Boolean {
        val a = version.split('.').map { it.toIntOrNull() ?: 0 }
        val b = than.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (d != 0) return d < 0
        }
        return false
    }

    /** Turns the zip at [ytdlp] into a folder at the same path. True when it changed; a failure leaves the zip, which still runs. */
    fun unpack(ytdlp: File): Boolean {
        if (!ytdlp.isFile) return false
        val work = File(ytdlp.parentFile, "${ytdlp.name}.unpacking")
        try {
            work.deleteRecursively()
            val root = work.canonicalPath + File.separator
            ytdlp.inputStream().use { zip ->
                entries<Unit>(zip) { name, input ->
                    val out = File(work, name)
                    if (!out.canonicalPath.startsWith(root)) throw IOException("entry outside the folder")
                    out.parentFile?.mkdirs()
                    out.outputStream().use { input.copyTo(it) }
                    null
                }
            }
            check(File(work, "__main__.py").isFile && version(work) != null) { "not a yt-dlp program" }
        } catch (e: Exception) {
            work.deleteRecursively()
            return false
        }
        // Killed between these two lines, the next start copies the bundled zip again.
        return ytdlp.delete() && work.renameTo(ytdlp)
    }

    /** Calls [block] for each file until it returns something. The zip starts with a "#!" line, which is skipped. */
    private fun <T> entries(raw: InputStream, block: (String, InputStream) -> T?): T? {
        val input = BufferedInputStream(raw)
        input.mark(2)
        if (input.read() == '#'.code) {
            while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break }
        } else {
            input.reset()
        }
        val zip = ZipInputStream(input)
        while (true) {
            val entry = zip.nextEntry ?: return null
            if (entry.isDirectory) continue
            block(entry.name, zip)?.let { return it }
        }
    }
}
