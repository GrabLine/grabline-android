package dev.grabline.app.format

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Sizes and speeds exactly as GrabLine on the PC writes them, so a PC download
 * reads the same in both apps. The shared table is protocol/display/units.json
 * in the desktop repo (copied to the test resources here).
 *
 * Sizes: 1024-based, B whole, KB to TB with one decimal ("6.9 GB").
 * Speeds: B/s whole, KB/s one decimal, MB/s two decimals ("3.50 MB/s").
 * Rounding is half-even on the exact value, like Python's format(), and the
 * decimal mark is always '.' (String.format would round 1.25 up to 1.3).
 */
object ByteText {
    private val UNITS = arrayOf("B", "KB", "MB", "GB", "TB")

    fun size(bytes: Long): String {
        var value = bytes.coerceAtLeast(0).toDouble()
        for ((index, unit) in UNITS.withIndex()) {
            if (value < 1024.0 || index == UNITS.lastIndex) {
                return if (index == 0) "${fixed(value, 0)} $unit" else "${fixed(value, 1)} $unit"
            }
            value /= 1024.0
        }
        error("unreachable")
    }

    fun speed(bytesPerSecond: Long): String {
        val bps = bytesPerSecond.coerceAtLeast(0).toDouble()
        return when {
            bps < 1024.0 -> "${fixed(bps, 0)} B/s"
            bps < 1024.0 * 1024.0 -> "${fixed(bps / 1024.0, 1)} KB/s"
            else -> "${fixed(bps / (1024.0 * 1024.0), 2)} MB/s"
        }
    }

    private fun fixed(value: Double, decimals: Int): String =
        BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()
}
