@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)
package dev.kaiterm.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DropdownKeyboardTest {
    private fun key(key: Key, type: KeyEventType = KeyEventType.KeyDown, codePoint: Int = 0): KeyEvent = KeyEvent(key, type, codePoint)

    @Test
    fun upDownEnterAndEscapeAreHandledByTheOpenDropdownOnly() {
        val clicked = mutableListOf<String>()
        var dropdownDismissed = 0
        var dialogDismissed = 0
        var open by mutableStateOf(true)
        val scene = ImageComposeScene(400, 300) {
            KaiTermTheme(isDark = true) {
                DesktopDropdownMenu(open, { dropdownDismissed++; open = false }, 200.dp) {
                    DesktopDropdownMenuItem({ Text("one") }, { clicked += "one" })
                    DesktopDropdownMenuItem({ Text("two") }, { clicked += "two" }, enabled = false)
                    DesktopDropdownMenuItem({ Text("three") }, { clicked += "three" })
                }
            }
        }
        scene.render()
        val dialogKeys = dismissOnEscape { dialogDismissed++ }

        assertTrue(dialogKeys(key(Key.DirectionDown)))   // skips the disabled "two"
        assertTrue(dialogKeys(key(Key.Enter)))
        assertEquals(listOf("three"), clicked)
        assertTrue(dialogKeys(key(Key.DirectionUp)))
        assertTrue(dialogKeys(key(Key.Enter)))
        assertEquals(listOf("three", "one"), clicked)

        // Escape closes only the dropdown...
        assertTrue(dialogKeys(key(Key.Escape)))
        assertEquals(1, dropdownDismissed)
        assertEquals(0, dialogDismissed)
        Snapshot.sendApplyNotifications()
        scene.render()
        scene.render()
        // ...and once it is gone, Escape reaches the dialog.
        assertTrue(dialogKeys(key(Key.Escape)))
        assertEquals(1, dialogDismissed)
        scene.close()
    }

    // Key events that reach the focused element behind the (non-focusable) dropdown popup.
    private fun keysReceivedByFocusedElement(withDropdown: Boolean): List<Key> {
        val received = mutableListOf<Key>()
        val scene = ImageComposeScene(400, 300) {
            KaiTermTheme(isDark = true) {
                val focus = remember { FocusRequester() }
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.size(50.dp).focusRequester(focus).focusable().onKeyEvent { received += it.key; true })
                    if (withDropdown) DesktopDropdownMenu(true, {}, 120.dp) { DesktopDropdownMenuItem({ Text("item") }, {}) }
                }
                androidx.compose.runtime.LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
        scene.render()
        scene.render()
        scene.sendKeyEvent(key(Key.A, KeyEventType.KeyDown, 'a'.code))
        scene.close()
        return received
    }

    @Test
    fun typingStillReachesTheFocusedElementWhileADropdownIsOpen() {
        assertEquals(listOf(Key.A), keysReceivedByFocusedElement(withDropdown = false), "harness sanity check")
        assertEquals(listOf(Key.A), keysReceivedByFocusedElement(withDropdown = true))
    }

    @Test
    fun anOutsideClickDismissesTheDropdown() {
        var dismissed = 0
        val scene = ImageComposeScene(400, 300) {
            KaiTermTheme(isDark = true) {
                Box(Modifier.fillMaxSize()) {
                    DesktopDropdownMenu(true, { dismissed++ }, 120.dp) { DesktopDropdownMenuItem({ Text("item") }, {}) }
                }
            }
        }
        scene.render()
        scene.render()
        scene.sendPointerEvent(PointerEventType.Press, Offset(380f, 280f))
        scene.sendPointerEvent(PointerEventType.Release, Offset(380f, 280f))
        Snapshot.sendApplyNotifications()
        scene.render()
        assertEquals(1, dismissed, "a click outside the dropdown should dismiss it")
        scene.close()
    }
}

class DropdownCurrentValueTest {
    @Test
    fun theDropdownOpensOnTheCurrentValueAndKeepsItReachable() {
        val picked = mutableListOf<String>()
        val names = (1..200).map { "item-$it" }
        val scene = ImageComposeScene(400, 300) {
            KaiTermTheme(isDark = true) {
                DesktopDropdownMenu(true, {}, 200.dp) {
                    names.forEach { name -> DesktopDropdownMenuItem({ Text(name) }, { picked += name }, selected = name == "item-150") }
                }
            }
        }
        scene.render()
        scene.render()
        // Enter right away picks the current value, which is far past the first screenful.
        val key = androidx.compose.ui.input.key.KeyEvent(androidx.compose.ui.input.key.Key.Enter, androidx.compose.ui.input.key.KeyEventType.KeyDown, 0)
        assertTrue(DropdownKeys.handle(key))
        assertEquals(listOf("item-150"), picked)
        scene.close()
    }
}
