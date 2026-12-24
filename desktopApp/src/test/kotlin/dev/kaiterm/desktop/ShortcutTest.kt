package dev.kaiterm.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import java.awt.Canvas
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ShortcutTest {
    @Test
    fun matchesConfiguredModifiersAndKeys() {
        val source = Canvas()
        val primaryMask = if (System.getProperty("os.name").startsWith("Mac", true)) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK
        assertEquals("search", shortcutCommand(KeyEvent(source, KeyEvent.KEY_PRESSED, 0, primaryMask, KeyEvent.VK_F, 'f'), mapOf("search" to "Primary+F")))
        assertEquals("previous", shortcutCommand(KeyEvent(source, KeyEvent.KEY_PRESSED, 0, InputEvent.SHIFT_DOWN_MASK, KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED), mapOf("previous" to "Shift+ArrowLeft")))
        assertNull(shortcutCommand(KeyEvent(source, KeyEvent.KEY_PRESSED, 0, primaryMask or InputEvent.SHIFT_DOWN_MASK, KeyEvent.VK_F, 'F'), mapOf("search" to "Primary+F")))
    }

    @Test
    fun findsDuplicateBindingsOnThisPlatform() {
        assertEquals(true, sameShortcut("Primary+F", "Ctrl+F", mac = false))
        assertEquals(false, sameShortcut("Primary+F", "Ctrl+F", mac = true))
        assertEquals(false, sameShortcut("", "", mac = false))
    }

    @Test
    fun handlesPageFunctionAndPunctuationKeys() {
        assertEquals("F5", shortcutBinding(KeyEvent.VK_F5, control = false, meta = false, alt = false, shift = false, mac = false))
        assertEquals("Primary+PageDown", shortcutBinding(KeyEvent.VK_PAGE_DOWN, control = true, meta = false, alt = false, shift = false, mac = false))
        assertEquals("Primary+,", shortcutBinding(KeyEvent.VK_COMMA, control = true, meta = false, alt = false, shift = false, mac = false))
        assertNull(shortcutBinding(KeyEvent.VK_K, control = false, meta = false, alt = false, shift = false, mac = false))
        val source = Canvas()
        assertEquals("next", shortcutCommand(KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_F5, KeyEvent.CHAR_UNDEFINED), mapOf("next" to "F5")))
        assertEquals("Ctrl+Page Down", shortcutLabel("Primary+PageDown", mac = false))
        assertEquals(KeyShortcut(Key.C, ctrl = !isMac, meta = isMac, shift = true), menuShortcut("Primary+Shift+C"))
    }

    @Test
    fun recordsKeyPressesAsPortableBindings() {
        assertEquals("Primary+Shift+C", shortcutBinding(KeyEvent.VK_C, control = true, meta = false, alt = false, shift = true, mac = false))
        assertEquals("Primary+Shift+C", shortcutBinding(KeyEvent.VK_C, control = false, meta = true, alt = false, shift = true, mac = true))
        assertEquals("Ctrl+Alt+ArrowLeft", shortcutBinding(KeyEvent.VK_LEFT, control = true, meta = false, alt = true, shift = false, mac = true))
        assertEquals("Shift+ArrowRight", shortcutBinding(KeyEvent.VK_RIGHT, control = false, meta = false, alt = false, shift = true, mac = false))
        assertNull(shortcutBinding(KeyEvent.VK_SHIFT, control = false, meta = false, alt = false, shift = true, mac = false))
    }

    @Test
    fun labelsPrimaryWithThePlatformModifier() {
        assertEquals("Ctrl+Shift+C", shortcutLabel("Primary+Shift+C", mac = false))
        assertEquals("Cmd+Shift+C", shortcutLabel("Primary+Shift+C", mac = true))
        assertEquals("Option+E", shortcutLabel("Alt+E", mac = true))
        assertEquals("Shift+Left", shortcutLabel("Shift+ArrowLeft", mac = false))
        assertEquals("", shortcutLabel("", mac = false))
    }

    @Test
    fun suppressesOnlyConflictingMacSystemShortcuts() {
        assertContentEquals(
            arrayOf("hideOtherApplications:", "performMiniaturize:"),
            conflictingMacSystemShortcutActions(listOf("Alt+Primary+H", "Primary+M", "Primary+Shift+Q"))
        )
    }
}
