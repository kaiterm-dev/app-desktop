package dev.kaiterm.desktop

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import java.awt.event.KeyEvent as AwtKeyEvent

internal fun shortcutCommand(event: AwtKeyEvent, bindings: Map<String, String>): String? =
    bindings.entries.firstOrNull { (_, binding) -> shortcutMatches(event.keyCode, event.isControlDown, event.isMetaDown, event.isAltDown, event.isShiftDown, binding, isMac) }?.key

// Stored names of the non-character keys a binding can use; they match the DOM key names the other apps use.
private val namedShortcutKeys: Map<String, Int> = mapOf(
    "ArrowLeft" to AwtKeyEvent.VK_LEFT, "ArrowRight" to AwtKeyEvent.VK_RIGHT, "ArrowUp" to AwtKeyEvent.VK_UP, "ArrowDown" to AwtKeyEvent.VK_DOWN,
    "PageUp" to AwtKeyEvent.VK_PAGE_UP, "PageDown" to AwtKeyEvent.VK_PAGE_DOWN, "Home" to AwtKeyEvent.VK_HOME, "End" to AwtKeyEvent.VK_END
) + (1..12).associate { "F$it" to AwtKeyEvent.VK_F1 + it - 1 }

private val punctuationShortcutKeys = mapOf(
    AwtKeyEvent.VK_COMMA to ",", AwtKeyEvent.VK_PERIOD to ".", AwtKeyEvent.VK_SLASH to "/", AwtKeyEvent.VK_SEMICOLON to ";",
    AwtKeyEvent.VK_QUOTE to "'", AwtKeyEvent.VK_OPEN_BRACKET to "[", AwtKeyEvent.VK_CLOSE_BRACKET to "]",
    AwtKeyEvent.VK_BACK_SLASH to "\\", AwtKeyEvent.VK_MINUS to "-", AwtKeyEvent.VK_EQUALS to "=", AwtKeyEvent.VK_BACK_QUOTE to "`"
)

private data class ParsedShortcut(val keyCode: Int, val ctrl: Boolean, val meta: Boolean, val alt: Boolean, val shift: Boolean)

private fun parseShortcut(binding: String, mac: Boolean): ParsedShortcut? {
    val parts = binding.split('+').map(String::trim).filter(String::isNotEmpty)
    val key = parts.lastOrNull() ?: return null
    val keyCode = namedShortcutKeys.entries.firstOrNull { it.key.equals(key, true) }?.value
        ?: key.singleOrNull()?.let { AwtKeyEvent.getExtendedKeyCodeForChar(it.uppercaseChar().code) }?.takeIf { it != AwtKeyEvent.VK_UNDEFINED }
        ?: return null
    val modifiers = parts.dropLast(1).map(String::lowercase)
    val primary = "primary" in modifiers
    return ParsedShortcut(keyCode, "ctrl" in modifiers || primary && !mac, "meta" in modifiers || primary && mac, "alt" in modifiers, "shift" in modifiers)
}

private fun shortcutMatches(keyCode: Int, control: Boolean, meta: Boolean, alt: Boolean, shift: Boolean, binding: String, mac: Boolean): Boolean =
    parseShortcut(binding, mac) == ParsedShortcut(keyCode, control, meta, alt, shift)

/** A binding as a menu accelerator, so the menu shows and follows the user's shortcut. */
internal fun menuShortcut(binding: String?): KeyShortcut? = binding?.let { parseShortcut(it, isMac) }?.let {
    KeyShortcut(Key(it.keyCode), ctrl = it.ctrl, meta = it.meta, alt = it.alt, shift = it.shift)
}

/** Whether two bindings are the same keys on this platform, e.g. Primary+F and Ctrl+F outside macOS. */
internal fun sameShortcut(first: String, second: String, mac: Boolean = isMac): Boolean =
    parseShortcut(first, mac)?.let { it == parseShortcut(second, mac) } == true

/**
 * The stored binding for a key press, or null for a key [shortcutMatches] cannot match or, apart from F1 to F12, one
 * without a modifier, which would take the key from typing. Primary is Cmd on macOS and Ctrl elsewhere, so a binding recorded on one platform works on the others.
 */
internal fun shortcutBinding(keyCode: Int, control: Boolean, meta: Boolean, alt: Boolean, shift: Boolean, mac: Boolean = isMac): String? {
    val key = namedShortcutKeys.entries.firstOrNull { it.value == keyCode }?.key
        ?: punctuationShortcutKeys[keyCode]
        ?: keyCode.takeIf { it in AwtKeyEvent.VK_A..AwtKeyEvent.VK_Z || it in AwtKeyEvent.VK_0..AwtKeyEvent.VK_9 }?.toChar()?.toString()
        ?: return null
    val functionKey = keyCode in AwtKeyEvent.VK_F1..AwtKeyEvent.VK_F12
    if (!control && !meta && !alt && !shift && !functionKey) return null
    return listOfNotNull(
        "Primary".takeIf { if (mac) meta else control },
        "Ctrl".takeIf { mac && control },
        "Meta".takeIf { !mac && meta },
        "Alt".takeIf { alt },
        "Shift".takeIf { shift },
        key
    ).joinToString("+")
}

/** A stored binding as written on this platform's keyboard, e.g. Primary+Shift+C is Cmd+Shift+C on macOS. */
internal fun shortcutLabel(binding: String, mac: Boolean = isMac): String =
    binding.split('+').map(String::trim).filter(String::isNotEmpty).joinToString("+") { part ->
        when (part.lowercase()) {
            "primary" -> if (mac) "Cmd" else "Ctrl"
            "meta" -> if (mac) "Cmd" else "Meta"
            "ctrl" -> "Ctrl"
            "alt" -> if (mac) "Option" else "Alt"
            "shift" -> "Shift"
            "arrowleft" -> "Left"
            "arrowright" -> "Right"
            "arrowup" -> "Up"
            "arrowdown" -> "Down"
            "pageup" -> "Page Up"
            "pagedown" -> "Page Down"
            "home" -> "Home"
            "end" -> "End"
            else -> part.uppercase()
        }
    }

internal fun conflictingMacSystemShortcutActions(bindings: Collection<String>): Array<String> = listOf(
    Triple("hide:", AwtKeyEvent.VK_H, booleanArrayOf(false, true, false, false)),
    Triple("hideOtherApplications:", AwtKeyEvent.VK_H, booleanArrayOf(false, true, true, false)),
    Triple("terminate:", AwtKeyEvent.VK_Q, booleanArrayOf(false, true, false, false)),
    Triple("performMiniaturize:", AwtKeyEvent.VK_M, booleanArrayOf(false, true, false, false)),
    Triple("performClose:", AwtKeyEvent.VK_W, booleanArrayOf(false, true, false, false)),
    Triple("toggleFullScreen:", AwtKeyEvent.VK_F, booleanArrayOf(true, true, false, false))
).filter { (_, keyCode, modifiers) ->
    bindings.any { shortcutMatches(keyCode, modifiers[0], modifiers[1], modifiers[2], modifiers[3], it, mac = true) }
}.map { it.first }.toTypedArray()

