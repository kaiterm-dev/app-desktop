package dev.kaiterm.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import kotlin.test.Test
import kotlin.test.assertEquals

class FieldSizeTest {
    @Test
    fun everySingleLineFieldAndDropdownTriggerIsTheSameHeight() {
        val heights = linkedMapOf<String, Int>()
        fun Modifier.measured(name: String) = onSizeChanged { heights[name] = it.height }
        val scene = ImageComposeScene(400, 400) {
            KaiTermTheme(isDark = true) {
                Column {
                    DesktopOutlinedTextField("text", {}, Modifier.measured("plain text field"), singleLine = true)
                    DesktopOutlinedTextField("", {}, Modifier.measured("placeholder"), placeholder = { Text("Search") }, singleLine = true)
                    DesktopOutlinedTextField("x", {}, Modifier.measured("trailing arrow"), singleLine = true, trailingIcon = { DesktopDropdownArrow() })
                    DesktopOutlinedTextField("x", {}, Modifier.measured("editable dropdown (arrow button)"), singleLine = true, trailingIcon = { DesktopDropdownArrowButton({}) })
                    DesktopOutlinedTextField("x", {}, Modifier.measured("icon + arrow button"), singleLine = true,
                        leadingIcon = { Icon(phosphorIcon("folder"), null, Modifier.size(DesktopDimensions.IconSize)) }, trailingIcon = { DesktopDropdownArrowButton({}) })
                    DesktopDropdownTrigger("Choice", {}, Modifier.measured("dropdown trigger"))
                    DesktopDropdownTrigger("", {}, Modifier.measured("dropdown trigger, placeholder"), placeholder = "Choose…")
                }
            }
        }
        scene.render(); scene.render()
        scene.close()
        val expected = DesktopDimensions.FieldHeight.value.toInt()
        assertEquals(heights.keys.associateWith { expected }, heights.toMap(), "all single-line fields should be $expected px tall")
    }
}
