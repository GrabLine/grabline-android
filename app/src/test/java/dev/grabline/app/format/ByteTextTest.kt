package dev.grabline.app.format

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row of the shared table (protocol/display/units.json), which the desktop tests also check. */
class ByteTextTest {
    private val table = Json.parseToJsonElement(
        checkNotNull(javaClass.classLoader.getResource("protocol/display/units.json")) {
            "units.json not on the test classpath"
        }.readText(),
    ).jsonObject

    private fun rows(key: String) = table[key]!!.jsonArray.map {
        val pair = it.jsonArray
        pair[0].jsonPrimitive.long to pair[1].jsonPrimitive.content
    }

    @Test fun sizesMatchThePc() {
        val rows = rows("sizes")
        assertTrue(rows.size > 10)
        for ((bytes, text) in rows) assertEquals("size $bytes", text, ByteText.size(bytes))
    }

    @Test fun speedsMatchThePc() {
        val rows = rows("speeds")
        assertTrue(rows.size > 10)
        for ((rate, text) in rows) assertEquals("speed $rate", text, ByteText.speed(rate))
    }

    @Test fun negativeCountsReadAsZero() {
        assertEquals("0 B", ByteText.size(-5))
        assertEquals("0 B/s", ByteText.speed(-5))
    }
}
