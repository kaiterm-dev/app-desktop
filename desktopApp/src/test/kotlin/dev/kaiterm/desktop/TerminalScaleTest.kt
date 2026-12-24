package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TerminalScaleTest {
    @Test
    fun `terminal font follows UI scale and appearance changes`() {
        val settings = KaiTermTerminalSettings(TerminalAppearance(fontSize = 14f), 1.5f)

        assertEquals(21f, settings.terminalFontSize)
        assertEquals(21f, settings.terminalFont.size2D)
        assertTrue(settings.update(TerminalAppearance(fontSize = 16f)))
        assertEquals(24f, settings.terminalFontSize)
        assertEquals(24f, settings.terminalFont.size2D)
    }
}
