package dev.grabline.app.browser

import java.io.DataInputStream
import java.io.InputStream

/**
 * Says whether a page may load something from another site. The list is a sorted array of 64-bit hashes of ad and
 * pop-up hosts (scripts/update-ad-hosts.py); each entry covers its subdomains. The page itself is never blocked,
 * nor anything from the page's own site, so a false match cannot make a site unreachable.
 */
class AdBlocker(load: () -> LongArray) {
    private val hashes by lazy(load)

    fun isAdHost(host: String): Boolean {
        var name = host.lowercase().removeSuffix(".")
        while ('.' in name) {
            if (hashes.binarySearch(hash(name)) >= 0) return true
            name = name.substringAfter('.')
        }
        return false
    }

    /** [url] is wanted by the page [pageUrl]; [mainFrame] is true when it is the page itself. */
    fun shouldBlock(url: String, pageUrl: String, mainFrame: Boolean): Boolean {
        if (mainFrame) return false
        val host = AddressInput.host(url)
        val page = AddressInput.host(pageUrl)
        if (host.isEmpty() || page.isEmpty() || Sites.same(host, page)) return false
        return isAdHost(host)
    }

    companion object {
        /** FNV-1a, 64 bit: the same function as in the script that builds the list. */
        fun hash(text: String): Long {
            var value = -0x340d631b7bdddcdbL
            for (c in text) value = (value xor (c.code.toLong() and 0xff)) * 0x100000001b3L
            return value
        }

        /** Reads the bundled list; an unreadable list blocks nothing. */
        fun read(open: () -> InputStream): LongArray = runCatching {
            val bytes = open().use { it.readBytes() }
            DataInputStream(bytes.inputStream()).use { input -> LongArray(bytes.size / 8) { input.readLong() } }.apply { sort() }
        }.getOrDefault(LongArray(0))
    }
}

/** Which hosts belong to the same site ("cdn.example.co.uk" and "www.example.co.uk"). */
object Sites {
    private val secondLevel = setOf("co", "com", "org", "net", "gov", "edu", "ac", "ne", "or")

    /** The part of a host its owner registered; an IP address or a single name is its own site. */
    fun of(host: String): String {
        val parts = host.lowercase().removeSuffix(".").split('.')
        if (parts.size <= 2 || parts.all { p -> p.all { it.isDigit() } } || ':' in host) return parts.joinToString(".")
        val take = if (parts.last().length == 2 && parts[parts.size - 2] in secondLevel) 3 else 2
        return parts.takeLast(take).joinToString(".")
    }

    fun same(a: String, b: String): Boolean = a.isNotEmpty() && of(a) == of(b)
}
