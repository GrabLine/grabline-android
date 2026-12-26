package dev.grabline.app.browser

import dev.grabline.app.engine.fileNameFor

enum class MediaKind { STREAM, VIDEO, AUDIO }

/** A video, sound or stream the open page loads. */
data class FoundMedia(val url: String, val kind: MediaKind, val name: String)

/**
 * Collects the media a page loads: its requests (seen off the main thread) and the sources of its <video> and <audio>
 * elements. Pieces of a stream, quality variants of a stream already found and interface sounds are left out.
 * [reset] starts again on every new page. Safe to call from any thread.
 */
class MediaFinder {
    private val lock = Any()
    private val items = LinkedHashMap<String, FoundMedia>()

    private var previous: List<Pair<String, FoundMedia>> = emptyList()

    fun reset() = synchronized(lock) {
        previous = items.toList()
        items.clear()
    }

    /** The new page turned out to be a download: the old one is still on screen, with what was found on it. */
    fun undoReset() = synchronized(lock) {
        if (items.isEmpty()) previous.forEach { (k, v) -> items[k] = v }
        previous = emptyList()
    }

    val found: List<FoundMedia>
        get() = synchronized(lock) { items.values.sortedBy { rank(it) } }

    /** A request the page made. Returns true when it added something new. */
    fun onRequest(url: String): Boolean = kindOf(url)?.let { add(url, it) } ?: false

    /** The address of a <video> or <audio> element; it counts even without a telling file ending. */
    fun onElement(url: String, audio: Boolean): Boolean {
        if (!isWeb(url) || isPiece(url)) return false
        return add(url, kindOf(url) ?: if (audio) MediaKind.AUDIO else MediaKind.VIDEO)
    }

    private fun add(url: String, kind: MediaKind): Boolean = synchronized(lock) {
        val key = url.substringBefore('#').substringBefore('?')
        if (key in items || items.size >= MAX) return false
        if (kind == MediaKind.STREAM && items.values.any { it.kind == MediaKind.STREAM && isVariantOf(key, it.url) }) return false
        items[key] = FoundMedia(url, kind, fileNameFor(null, url))
        true
    }

    /** A master playlist is read first; the per-quality playlists sit in or below its folder. */
    private fun isVariantOf(key: String, master: String): Boolean =
        key.startsWith(master.substringBefore('#').substringBefore('?').substringBeforeLast('/') + "/")

    private fun rank(m: FoundMedia): Int {
        val teaser = if (TEASER.containsMatchIn(m.name)) 10 else 0
        return teaser + m.kind.ordinal
    }

    companion object {
        private const val MAX = 30
        private val VIDEO = setOf("mp4", "webm", "mkv", "mov", "m4v", "avi", "flv", "ogv", "3gp")
        private val AUDIO = setOf("mp3", "m4a", "flac", "wav", "ogg", "opus", "aac")
        private val STREAM = setOf("m3u8", "mpd")
        private val PIECE_NAME = Regex("""(^|[-_./])(seg(ment)?|frag(ment)?|chunk|init|part)[-_]?\d*([-_.]|$)""", RegexOption.IGNORE_CASE)
        private val PIECE_QUERY = Regex("""[?&](bytestart|byteend|range|sq|segment)=""", RegexOption.IGNORE_CASE)
        private val TEASER = Regex("""preview|thumb|sprite|teaser|poster""", RegexOption.IGNORE_CASE)
        private val INTERFACE_SOUND = Regex("""notif|beep|click|ping|silen|blank|alert|chime""", RegexOption.IGNORE_CASE)

        private fun isWeb(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)

        private fun lastPart(url: String) = url.substringBefore('#').substringBefore('?').substringAfterLast('/')

        private fun isPiece(url: String) = PIECE_QUERY.containsMatchIn(url) || PIECE_NAME.containsMatchIn(lastPart(url))

        /** The kind of media [url] is by its ending, or null when it is something else or only a piece of a stream. */
        fun kindOf(url: String): MediaKind? {
            if (!isWeb(url)) return null
            val name = lastPart(url)
            val kind = when (name.substringAfterLast('.', "").lowercase()) {
                in STREAM -> return MediaKind.STREAM
                in VIDEO -> MediaKind.VIDEO
                in AUDIO -> MediaKind.AUDIO
                else -> return null
            }
            if (isPiece(url) || (kind == MediaKind.AUDIO && INTERFACE_SOUND.containsMatchIn(name))) return null
            return kind
        }
    }
}
