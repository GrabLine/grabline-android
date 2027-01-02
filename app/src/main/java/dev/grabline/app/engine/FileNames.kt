package dev.grabline.app.engine

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.Locale

/** Reads the name a server gives a download: Content-Disposition, the redirect target, the content type. */

/** Splits a header value on ';' outside double quotes. */
private fun headerParams(h: String): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var quoted = false
    var escaped = false
    for (c in h) {
        when {
            escaped -> { cur.append(c); escaped = false }
            quoted && c == '\\' -> { cur.append(c); escaped = true }
            c == '"' -> { quoted = !quoted; cur.append(c) }
            c == ';' && !quoted -> { out += cur.toString(); cur.clear() }
            else -> cur.append(c)
        }
    }
    out += cur.toString()
    return out
}

private fun unquoteHeader(v: String): String {
    val t = v.trim()
    if (t.length >= 2 && t.startsWith('"') && t.endsWith('"')) {
        // Only \" and \\ are quoted-pair escapes; any other backslash is an old-style Windows path separator.
        return t.substring(1, t.length - 1).replace(Regex("""\\([\\"])"""), "$1")
    }
    return t
}

/** RFC 5987 value such as UTF-8''%E6%96%87.txt; null when it is malformed or in a charset we do not know. */
private fun decodeExtValue(v: String): String? {
    val m = Regex("""^([^']*)'[^']*'(.*)$""").matchEntire(v.trim()) ?: return null
    val charset = when (m.groupValues[1].lowercase(Locale.ROOT)) {
        "utf-8", "" -> Charsets.UTF_8
        "iso-8859-1" -> Charsets.ISO_8859_1
        else -> return null
    }
    val text = m.groupValues[2]
    val bytes = ByteArrayOutputStream()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '%') {
            if (i + 2 >= text.length) return null
            val hex = text.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
            bytes.write(hex)
            i += 3
        } else {
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
    }
    return String(bytes.toByteArray(), charset)
}

/** RFC 2047 =?UTF-8?B?...?= or =?UTF-8?Q?...?= words, which some servers put in a plain filename. */
private fun decodeEncodedWord(v: String): String {
    val m = Regex("""^=\?([^?]+)\?([bBqQ])\?([^?]*)\?=$""").matchEntire(v.trim()) ?: return v
    val charset = runCatching { Charset.forName(m.groupValues[1]) }.getOrNull() ?: return v
    return runCatching {
        if (m.groupValues[2].equals("b", ignoreCase = true)) {
            String(Base64.getDecoder().decode(m.groupValues[3]), charset)
        } else {
            val q = m.groupValues[3].replace('_', ' ')
            val out = ByteArrayOutputStream()
            var i = 0
            while (i < q.length) {
                if (q[i] == '=' && i + 2 < q.length) {
                    out.write(q.substring(i + 1, i + 3).toInt(16))
                    i += 3
                } else {
                    out.write(q[i].code)
                    i++
                }
            }
            String(out.toByteArray(), charset)
        }
    }.getOrDefault(v)
}

/**
 * The file name a Content-Disposition header asks for (RFC 6266: filename* beats filename), reduced to one safe
 * path segment; null when the header gives none that is usable.
 */
fun dispositionName(header: String?): String? {
    if (header.isNullOrBlank()) return null
    var plain: String? = null
    var star: String? = null
    for (part in headerParams(header)) {
        val eq = part.indexOf('=')
        if (eq < 0) continue
        val key = part.substring(0, eq).trim().lowercase(Locale.ROOT)
        val value = part.substring(eq + 1)
        when (key) {
            "filename*" -> star = decodeExtValue(value)
            "filename" -> plain = decodeEncodedWord(unquoteHeader(value))
        }
    }
    val raw = (star ?: plain)?.substringAfterLast('/')?.substringAfterLast('\\') ?: return null
    if (raw.isBlank() || raw.trim('.', ' ').isEmpty()) return null
    return fileNameFor(raw, "")
}

private val MIME_EXTENSIONS = mapOf(
    "application/pdf" to "pdf", "application/zip" to "zip", "application/x-7z-compressed" to "7z",
    "application/vnd.rar" to "rar", "application/gzip" to "gz", "application/json" to "json",
    "application/epub+zip" to "epub", "application/x-iso9660-image" to "iso",
    "application/vnd.android.package-archive" to "apk", "video/mp4" to "mp4", "video/webm" to "webm",
    "video/x-matroska" to "mkv", "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/flac" to "flac",
    "audio/ogg" to "ogg", "audio/wav" to "wav", "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif",
    "image/webp" to "webp", "text/plain" to "txt", "text/csv" to "csv",
    "application/msword" to "doc", "application/vnd.ms-excel" to "xls", "application/vnd.ms-powerpoint" to "ppt",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    "application/x-rar-compressed" to "rar", "application/x-zip-compressed" to "zip", "application/x-gzip" to "gz",
    "application/x-tar" to "tar", "application/x-xz" to "xz", "application/x-bzip2" to "bz2",
    "application/x-bittorrent" to "torrent", "video/quicktime" to "mov", "video/3gpp" to "3gp", "audio/aac" to "aac",
    "audio/x-wav" to "wav", "audio/x-m4a" to "m4a", "image/svg+xml" to "svg", "image/avif" to "avif", "image/heic" to "heic",
)

/** "11.epub3.images" ends in a word from the address, not in a file type; only doubted when the server is sure of the type. */
private fun endsInAddressWord(name: String, type: String?): Boolean {
    val served = type?.let { MIME_EXTENSIONS[it] } ?: return false
    return name.substringAfterLast('.').length > 5 && served !in setOf("txt", "csv", "json", "zip", "gz")
}

private fun hasExtension(name: String): Boolean {
    val dot = name.lastIndexOf('.')
    // "Into the submarine.. _" ends in punctuation, not in an extension.
    return dot > 0 && dot < name.length - 1 && name.length - dot <= 11 &&
        name.substring(dot + 1).all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
        name.substring(dot + 1).any { it.isLetterOrDigit() }
}

private val MEDIA_ENDINGS = setOf(
    "mp4", "m4v", "mov", "mkv", "webm", "avi", "wmv", "flv", "mpg", "mpeg", "3gp", "ogv", "ts",
    "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma",
)

/** A video or song title without the file ending some uploaders leave in it. */
fun withoutMediaEnding(title: String): String {
    val dot = title.lastIndexOf('.')
    return if (dot > 0 && title.substring(dot + 1).lowercase(Locale.ROOT) in MEDIA_ENDINGS) title.substring(0, dot) else title
}

/** The chosen name [current], with the extension the server's own name or content type gives it when it has none. */
fun withExtension(current: String, disposition: String?, contentType: String?, finalUrl: String?): String {
    if (hasExtension(current)) return current
    val served = betterFileName("file", disposition, contentType, finalUrl)
    return if (hasExtension(served)) "$current.${served.substringAfterLast('.')}" else current
}

/**
 * A better name than the one taken from the link, from what the server said: its Content-Disposition name first,
 * then the redirect target's name, then an extension for the content type. Returns [current] when nothing is better.
 */
fun betterFileName(current: String, disposition: String?, contentType: String?, finalUrl: String?): String {
    dispositionName(disposition)?.let { return it }
    val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    if (hasExtension(current) && !endsInAddressWord(current, type)) return current
    finalUrl?.let { fileNameFor(null, it) }?.takeIf { it != "download" && hasExtension(it) && !endsInAddressWord(it, type) }?.let { return it }
    val ext = type?.let { MIME_EXTENSIONS[it] }
    return if (ext != null) "$current.$ext" else current
}
