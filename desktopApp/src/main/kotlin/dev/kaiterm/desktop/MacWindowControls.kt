package dev.kaiterm.desktop

import java.awt.Window
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object MacWindowControls {
    private val available = runCatching {
        val library = Files.createTempFile("kaiterm-window-controls", ".dylib")
        MacWindowControls::class.java.getResourceAsStream("/macos/libkaiterm-window-controls.dylib")!!.use {
            Files.copy(it, library, StandardCopyOption.REPLACE_EXISTING)
        }
        library.toFile().deleteOnExit()
        System.load(library.toString())
    }.isSuccess

    fun suppressDefaultShortcuts(actions: Array<String>) {
        if (available) suppressDefaultShortcutsNative(actions)
    }

    fun setAppAppearance(dark: Boolean) {
        if (available) setAppAppearanceNative(dark)
    }

    fun performWindowDrag(window: Window) {
        if (available) performWindowDragNative(window)
    }

    fun setWindowMovable(window: Window, movable: Boolean) {
        if (available) setWindowMovableNative(window, movable)
    }

    fun loadOrCreateSecretKey(): ByteArray {
        check(available) { "macOS Keychain integration is unavailable." }
        return loadOrCreateSecretKeyNative()
    }

    private external fun suppressDefaultShortcutsNative(actions: Array<String>)
    private external fun setAppAppearanceNative(dark: Boolean)
    private external fun performWindowDragNative(window: Window)
    private external fun setWindowMovableNative(window: Window, movable: Boolean)
    private external fun loadOrCreateSecretKeyNative(): ByteArray
}
