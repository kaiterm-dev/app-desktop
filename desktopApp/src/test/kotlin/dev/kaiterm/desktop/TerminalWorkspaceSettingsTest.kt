package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalWorkspaceSettingsTest {
    @Test
    fun `new local terminals use updated workspace settings`() {
        val state = TerminalWorkspaceState("false", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.updateSettings("true", TerminalCloseStrategy.ASK, false)

            assertEquals(listOf("true"), state.newTerminal().launchSpec.command)
        } finally {
            state.close()
        }
    }
}
