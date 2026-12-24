package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class CurrentDirectoryTest {
    @Test
    fun shellIntegrationIsOneHiddenCommand() {
        val command = shellIntegrationAction().commands.single()

        assertEquals(false, '\n' in command.command)
        assertEquals(dev.kaiterm.shared.actions.ActionCommandMode.Hidden, command.mode)
    }

    @Test
    fun removesOsc7AndReportsItsDirectoryAcrossChunks() {
        val directories = mutableListOf<String>()
        val tracker = CurrentDirectoryTracker(directories::add)

        assertEquals("before", tracker.filter("before\u001B]7;file://core31/op"))
        assertEquals("after", tracker.filter("t\u0007after"))
        assertEquals(listOf("/opt"), directories)
    }

    @Test
    fun holdsBackAnIntroducerSplitAcrossChunks() {
        val directories = mutableListOf<String>()
        val tracker = CurrentDirectoryTracker(directories::add)

        assertEquals("before", tracker.filter("before\u001B]"))
        assertEquals("after", tracker.filter("7;file://core31/opt\u0007after"))
        assertEquals("\u001B[0m", tracker.filter("\u001B[0m"))
        assertEquals(listOf("/opt"), directories)
    }
}
