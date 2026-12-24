package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class Utf8ChunkDecoderTest {
    @Test
    fun keepsACharacterSplitAcrossChunks() {
        val decoder = Utf8ChunkDecoder()
        val bytes = "a\u00E9\u4E2D\uD83D\uDE00b".toByteArray()

        val decoded = bytes.map { decoder.decode(byteArrayOf(it)) }

        assertEquals("a\u00E9\u4E2D\uD83D\uDE00b", decoded.joinToString(""))
        assertEquals("", decoded[1], "the first byte of a two-byte character waits for the second")
    }

    @Test
    fun replacesInvalidBytesAndCarriesOn() {
        val decoder = Utf8ChunkDecoder()

        assertEquals("a\uFFFDb", decoder.decode(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())))
        assertEquals("c", decoder.decode("c".toByteArray()))
    }
}
