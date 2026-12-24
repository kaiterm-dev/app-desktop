package dev.kaiterm.desktop

import dev.kaiterm.shared.settings.int
import dev.kaiterm.shared.settings.wholeNumber
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WholeNumberTest {
    @Test
    fun readsIntegersAndDoublesTheEditorsWrite() {
        val config = buildJsonObject { put("port", 2222.0); put("timeout", 30); put("stagger", 0.5); put("text", "22") }
        assertEquals(2222, config.int("port", 22), "the desktop editors store 2222 as 2222.0")
        assertEquals(30, config.int("timeout", 5))
        assertEquals(7, config.int("stagger", 7), "a fraction is not a whole number")
        assertEquals(22, JsonPrimitive("22").wholeNumber())
        assertNull(JsonNull.wholeNumber())
    }
}
