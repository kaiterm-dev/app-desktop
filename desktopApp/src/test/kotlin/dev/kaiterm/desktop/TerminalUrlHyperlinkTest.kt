package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalUrlHyperlinkTest {
    @Test
    fun wrapsUrlsInOsc8MetadataWithoutChangingTheirText() {
        assertEquals(
            "before \u001B]8;;https://example.com/file\u001B\\https://example.com/file\u001B]8;;\u001B\\ after",
            linkifyTerminalUrls("before https://example.com/file after")
        )
    }
}
