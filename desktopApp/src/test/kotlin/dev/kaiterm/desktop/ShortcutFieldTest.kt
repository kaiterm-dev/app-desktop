package dev.kaiterm.desktop

import androidx.compose.ui.awt.ComposePanel
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.JFrame
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals

class ShortcutFieldTest {
    @Test(timeout = 30_000)
    fun recordsThePressedShortcutAndClearsWithBackspace() {
        val changes = java.util.Collections.synchronizedList(mutableListOf<String>())
        lateinit var frame: JFrame
        SwingUtilities.invokeAndWait {
            frame = JFrame()
            frame.contentPane.add(ComposePanel().apply {
                setContent { KaiTermTheme(false) { ShortcutField("Next tab", "Shift+ArrowRight") { changes += it } } }
            })
            frame.setSize(400, 150)
            frame.isVisible = true
        }
        try {
            Thread.sleep(1500)
            press(frame, KeyEvent.VK_K, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK)
            press(frame, KeyEvent.VK_BACK_SPACE, 0)
            assertEquals(listOf(if (isMac) "Ctrl+Shift+K" else "Primary+Shift+K", ""), changes.toList())
        } finally {
            SwingUtilities.invokeAndWait { frame.dispose() }
        }
    }

    // Events go straight to the Compose component, so the test never moves the real pointer or types on the desktop.
    private fun press(frame: JFrame, keyCode: Int, modifiers: Int) {
        SwingUtilities.invokeAndWait {
            val target = SwingUtilities.getDeepestComponentAt(frame.contentPane, 150, 45)
            val point = SwingUtilities.convertPoint(frame.contentPane, 150, 45, target)
            listOf(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED).forEach { id ->
                val buttonMask = if (id == MouseEvent.MOUSE_PRESSED) InputEvent.BUTTON1_DOWN_MASK else 0
                target.dispatchEvent(MouseEvent(target, id, System.currentTimeMillis(), buttonMask, point.x, point.y, 1, false, MouseEvent.BUTTON1))
            }
        }
        Thread.sleep(500)
        SwingUtilities.invokeAndWait {
            val owner: Component = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return@invokeAndWait
            owner.dispatchEvent(KeyEvent(owner, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), modifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
            owner.dispatchEvent(KeyEvent(owner, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), modifiers, keyCode, KeyEvent.CHAR_UNDEFINED))
        }
        Thread.sleep(500)
    }
}
