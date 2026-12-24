package dev.kaiterm.desktop

import java.awt.Component
import java.awt.Container
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertFalse

class DisconnectedClusterInputTest {
    @Test
    fun typedInputIsSentToEveryLiveClusterTerminal() {
        if (System.getProperty("os.name").startsWith("Windows", true)) return
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.openPendingConnections((1..2).map { index ->
                PendingTerminalLaunch("Host $index") { TerminalLaunchSpec("Host $index", listOf("/bin/sh", "-c", "cat")) }
            }, "split", "Cluster")
            val ids = sessionIds(state.tabs.single().layout)
            val source = state.session(ids.first())!!
            val target = state.session(ids.last())!!
            await { source.connected && target.connected }
            val sourceWidget = awaitWidget(source.component)
            val targetWidget = awaitWidget(target.component)

            sourceWidget.terminalPanel.handleKeyEvent(
                KeyEvent(sourceWidget.terminalPanel, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, 'q')
            )

            await { (0 until 24).any { targetWidget.terminalTextBuffer.getLine(it).text.contains('q') } }
        } finally {
            state.close()
        }
    }

    @Test
    fun everyDisconnectedClusterSessionAcceptsInputAfterOneCloses() {
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            val exitCommand = if (System.getProperty("os.name").startsWith("Windows", true)) {
                listOf("cmd.exe", "/d", "/c", "exit 0")
            } else {
                listOf("/bin/sh", "-c", "exit 0")
            }
            state.openPendingConnections((1..3).map { index ->
                PendingTerminalLaunch("Host $index") { TerminalLaunchSpec("Host $index", exitCommand) }
            }, "split", "Cluster")
            val ids = sessionIds(state.tabs.single().layout)
            await { ids.all { state.session(it)?.waitingForDecision == true } }

            ids.forEach { assertFalse(state.disconnectPromptInput(state.session(it)!!, KeyEvent.VK_SPACE)) }
            state.disconnectPromptInput(state.session(ids.first())!!, KeyEvent.VK_ESCAPE)

            assertEquals(2, sessionIds(state.tabs.single().layout).size)
            assertNotEquals(ids.first(), state.activeSessionId)
            ids.drop(1).forEach { assertFalse(state.disconnectPromptInput(state.session(it)!!, KeyEvent.VK_SPACE)) }
        } finally {
            state.close()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for terminals to disconnect." }
            Thread.sleep(10)
        }
    }

    private fun awaitWidget(component: Container): KaiTermJediTermWidget {
        var found: KaiTermJediTermWidget? = null
        await { found = findWidget(component); found != null }
        return checkNotNull(found)
    }

    private fun findWidget(component: Component): KaiTermJediTermWidget? = when (component) {
        is KaiTermJediTermWidget -> component
        is Container -> component.components.firstNotNullOfOrNull(::findWidget)
        else -> null
    }
}
