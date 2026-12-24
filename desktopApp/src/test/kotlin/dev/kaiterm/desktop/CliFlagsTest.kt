package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CliFlagsTest {
    @Test
    fun parsesSizeWithSpaceOrEquals() {
        assertEquals(900 to 600, parseWindowSizeOverride(arrayOf("--size", "900x600")))
        assertEquals(900 to 600, parseWindowSizeOverride(arrayOf("--size=900x600")))
        assertEquals(900 to 600, parseWindowSizeOverride(arrayOf("--size", "900X600")))
    }

    @Test
    fun missingOrInvalidSizeYieldsNull() {
        assertNull(parseWindowSizeOverride(arrayOf()))
        assertNull(parseWindowSizeOverride(arrayOf("--size", "not-a-size")))
        assertNull(parseWindowSizeOverride(arrayOf("--size")))
    }
}
