package dev.kaiterm.desktop

import com.jediterm.core.util.TermSize
import com.jediterm.terminal.TtyConnector
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UserInputFilterTest {
    @Test
    fun ctrlLIsSentAsClusterInput() {
        val connector = FakeConnector()
        val userInput = mutableListOf<String>()
        val widget = KaiTermJediTermWidget(KaiTermTerminalSettings(TerminalAppearance()), {}, { userInput += it })
        try {
            widget.setTtyConnector(connector)
            widget.start()
            connector.toTerminal.put("\u001B[6n")
            val deadline = System.nanoTime() + 5_000_000_000
            while (connector.writes.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(connector.writes.isNotEmpty(), "terminal should have started")
            val panel = widget.terminalPanel
            panel.processKeyEvent(KeyEvent(panel, KeyEvent.KEY_PRESSED, 0, InputEvent.CTRL_DOWN_MASK, KeyEvent.VK_L, '\u000c'))
            panel.processKeyEvent(KeyEvent(panel, KeyEvent.KEY_TYPED, 0, InputEvent.CTRL_DOWN_MASK, KeyEvent.VK_UNDEFINED, '\u000c'))
            assertEquals(listOf("\u000c"), userInput)
        } finally {
            widget.close()
            connector.close()
        }
    }

    private class FakeConnector : TtyConnector {
        val toTerminal = LinkedBlockingQueue<String>()
        val writes = java.util.Collections.synchronizedList(mutableListOf<String>())
        private var pending = ""
        @Volatile private var closed = false
        override fun read(buf: CharArray, offset: Int, length: Int): Int {
            while (pending.isEmpty()) {
                if (closed) return -1
                pending = toTerminal.poll(50, TimeUnit.MILLISECONDS) ?: ""
            }
            val count = minOf(length, pending.length)
            pending.toCharArray(buf, offset, 0, count)
            pending = pending.drop(count)
            return count
        }
        override fun write(bytes: ByteArray) { writes += String(bytes, Charsets.UTF_8) }
        override fun write(string: String) { writes += string }
        override fun isConnected() = !closed
        override fun waitFor() = 0
        override fun ready() = pending.isNotEmpty() || toTerminal.isNotEmpty()
        override fun getName() = "fake"
        override fun close() { closed = true }
        override fun resize(termSize: TermSize) = Unit
    }

    @Test
    fun onlyTypedOrPastedTextIsReportedAsUserInput() {
        val connector = FakeConnector()
        val userInput = java.util.Collections.synchronizedList(mutableListOf<String>())
        val widget = KaiTermJediTermWidget(KaiTermTerminalSettings(TerminalAppearance()), {}, { userInput += it })
        try {
            widget.setTtyConnector(connector)
            widget.start()
            // A remote program asks for the cursor position; JediTerm answers on its own.
            connector.toTerminal.put("\u001B[6n")
            val deadline = System.nanoTime() + 5_000_000_000
            while (connector.writes.none { it.matches(Regex("\u001B\\[\\d+;\\d+R")) } && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(connector.writes.any { it.matches(Regex("\u001B\\[\\d+;\\d+R")) }, "JediTerm should have replied: ${connector.writes}")
            assertEquals(emptyList(), userInput.toList(), "an automatic reply is not user input")

            widget.terminalStarter!!.sendString("ls\r", true)
            widget.terminalStarter!!.sendBytes("q".toByteArray(), true)
            assertEquals(listOf("ls\r", "q"), userInput.toList())
        } finally {
            widget.close()
            connector.close()
        }
    }
}
