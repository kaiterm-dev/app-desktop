package dev.kaiterm.desktop

import com.jediterm.core.compatibility.Point
import com.jediterm.terminal.TextStyle
import com.jediterm.terminal.model.CharBuffer
import com.jediterm.terminal.model.SelectionUtil
import com.jediterm.terminal.model.StyleState
import com.jediterm.terminal.model.TerminalLine
import com.jediterm.terminal.model.TerminalTextBuffer
import com.jediterm.terminal.ui.settings.DefaultSettingsProvider
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import javax.swing.JScrollBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

class TerminalSelectionTest {
    @Test
    fun selectsWordsAndLinesOnPressAndKeepsTheirBoundariesWhileDragging() {
        val styleState = StyleState()
        val buffer = TerminalTextBuffer(24, 4, styleState)
        listOf("one two three", "four five", "six seven", "eight").forEach { text ->
            buffer.addLine(TerminalLine(TerminalLine.TextEntry(TextStyle.EMPTY, CharBuffer(text))))
        }
        val panel = KaiTermTerminalPanel(DefaultSettingsProvider(), styleState, buffer)
        panel.init(JScrollBar())
        panel.size = Dimension(panel.preferredSize.width, panel.preferredSize.height)
        val cellWidth = panel.width / buffer.width
        val cellHeight = panel.height / buffer.height

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth * 5, cellHeight / 2, 2, 0, MouseEvent.BUTTON1))
        assertEquals("two", selectedText(panel, buffer))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth * 10, cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))
        assertEquals("two three", selectedText(panel, buffer))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_RELEASED, cellWidth * 10, cellHeight / 2, 2, 0, MouseEvent.BUTTON1))

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth, cellHeight / 2, 3, 0, MouseEvent.BUTTON1))
        assertEquals("one two three\n", selectedText(panel, buffer))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth, cellHeight * 2 + cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))
        assertEquals("one two three\nfour five\nsix seven\n", selectedText(panel, buffer))
        panel.dispose()
    }

    @Test
    fun copyOnSelectCopiesTheSnappedWordSelectionNotThePointerPosition() {
        val styleState = StyleState()
        val buffer = TerminalTextBuffer(24, 2, styleState)
        buffer.addLine(TerminalLine(TerminalLine.TextEntry(TextStyle.EMPTY, CharBuffer("one two three"))))
        val settings = object : DefaultSettingsProvider() { override fun copyOnSelect() = true }
        val panel = KaiTermTerminalPanel(settings, styleState, buffer)
        panel.init(JScrollBar())
        panel.size = Dimension(panel.preferredSize.width, panel.preferredSize.height)
        val cellWidth = panel.width / buffer.width
        val cellHeight = panel.height / buffer.height

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth * 5, cellHeight / 2, 2, 0, MouseEvent.BUTTON1))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth * 10, cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))

        // Linux has a system selection; macOS keeps the selection inside the app.
        assertEquals("two three", Toolkit.getDefaultToolkit().systemSelection?.getData(DataFlavor.stringFlavor) ?: AppSelection.text)
        panel.dispose()
    }

    @Test
    fun withoutASystemSelectionTheSelectionStaysInsideTheAppAndLeavesTheClipboardAlone() {
        if (Toolkit.getDefaultToolkit().systemSelection != null) return
        val handler = AppSelectionCopyPasteHandler()
        val clipboardBefore = handler.getContents(false)

        handler.setContents("picked", true)

        assertEquals("picked", handler.getContents(true))
        assertEquals(clipboardBefore, handler.getContents(false))
    }

    @Test
    fun doubleClickStopsAtConfiguredWordSeparators() {
        fun selectAt(separators: String, column: Int): String {
            val styleState = StyleState()
            val buffer = TerminalTextBuffer(24, 2, styleState)
            buffer.addLine(TerminalLine(TerminalLine.TextEntry(TextStyle.EMPTY, CharBuffer("key=value;next"))))
            val panel = KaiTermTerminalPanel(KaiTermTerminalSettings(TerminalAppearance(wordSeparators = separators)), styleState, buffer)
            panel.init(JScrollBar())
            panel.size = Dimension(panel.preferredSize.width, panel.preferredSize.height)
            val cellWidth = panel.width / buffer.width
            panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth * column + 1, panel.height / buffer.height / 2, 2, 0, MouseEvent.BUTTON1))
            return selectedText(panel, buffer).also { panel.dispose() }
        }
        assertEquals("key=value;next", selectAt("", 5))
        assertEquals("value", selectAt("=;", 5))
    }

    @Test
    fun selectionCrossingLastTextCellIsClippedInBothDirectionsAndForLines() {
        val styleState = StyleState()
        val buffer = TerminalTextBuffer(24, 4, styleState)
        buffer.addLine(TerminalLine(TerminalLine.TextEntry(TextStyle.EMPTY, CharBuffer("last output"))))
        val panel = KaiTermTerminalPanel(DefaultSettingsProvider(), styleState, buffer)
        panel.init(JScrollBar())
        panel.size = Dimension(panel.preferredSize.width, panel.preferredSize.height)
        val cellWidth = panel.width / buffer.width
        val cellHeight = panel.height / buffer.height

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth + 1, cellHeight / 2, 1, 0, MouseEvent.BUTTON1))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth * 3, cellHeight * 3 + cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))
        assertEquals("last output", selectedText(panel, buffer))

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth * 3, cellHeight * 3 + cellHeight / 2, 1, 0, MouseEvent.BUTTON1))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth * 3, cellHeight * 3 + cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))
        assertNull(panel.selection)
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth + 1, cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))
        assertEquals("last output", selectedText(panel, buffer))

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth + 1, cellHeight / 2, 3, 0, MouseEvent.BUTTON1))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth * 3, cellHeight * 3 + cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))

        assertEquals("last output", selectedText(panel, buffer))

        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_PRESSED, cellWidth + 1, cellHeight * 2 + cellHeight / 2, 1, 0, MouseEvent.BUTTON1))
        panel.dispatchEvent(mouse(panel, MouseEvent.MOUSE_DRAGGED, cellWidth * 3, cellHeight * 3 + cellHeight / 2, 0, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON))

        assertNull(panel.selection)
        panel.dispose()
    }

    @Test
    fun keepsMultiClickSelectionSnappedWhileDraggingBothDirections() {
        val forward = draggedSelectionBounds(Point(4, 2), Point(8, 2), Point(12, 3), Point(16, 3))
        assertEquals(Point(4, 2), forward.first)
        assertEquals(Point(16, 3), forward.second)

        val backward = draggedSelectionBounds(Point(4, 2), Point(8, 2), Point(1, 1), Point(3, 1))
        assertEquals(Point(8, 2), backward.first)
        assertEquals(Point(1, 1), backward.second)
    }

    private fun mouse(panel: KaiTermTerminalPanel, id: Int, x: Int, y: Int, clicks: Int, modifiers: Int, button: Int) =
        MouseEvent(panel, id, 0, modifiers, x, y, clicks, false, button)

    private fun selectedText(panel: KaiTermTerminalPanel, buffer: TerminalTextBuffer): String {
        val points = assertNotNull(panel.selection).pointsForRun(buffer.width)
        return SelectionUtil.getSelectionText(points.first, points.second, buffer)
    }
}
