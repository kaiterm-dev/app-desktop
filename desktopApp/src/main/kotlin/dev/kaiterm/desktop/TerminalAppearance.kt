package dev.kaiterm.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.Font

internal val terminalFontFamilies = listOf(
    "Anonymous Pro", "B612", "Courier Prime", "Cousine", "Cutive", "DejaVu Sans", "DM", "Fira",
    "Fragment", "Hack", "IBM Plex", "Inconsolata", "Intel One", "JetBrains", "Lekton", "Liberation",
    "Libertinus", "Noto Sans", "Oxygen", "PT", "Roboto", "Share Tech", "Source Code Pro", "Space",
    "Syne", "Ubuntu", "VT323"
)

private val terminalFontFiles = mapOf(
    "Anonymous Pro" to "AnonymousPro.ttf", "B612" to "B612.ttf", "Courier Prime" to "CourierPrime.ttf",
    "Cousine" to "Cousine.ttf", "Cutive" to "Cutive.ttf", "DejaVu Sans" to "DejaVuSans.ttf",
    "DM" to "DM.ttf", "Fira" to "Fira.ttf", "Fragment" to "Fragment.ttf", "Hack" to "Hack.ttf",
    "IBM Plex" to "IBMPlex.ttf", "Inconsolata" to "Inconsolata.ttf", "Intel One" to "IntelOne.ttf",
    "JetBrains" to "JetBrains.ttf", "Lekton" to "Lekton.ttf", "Liberation" to "Liberation.ttf",
    "Libertinus" to "Libertinus.ttf", "Noto Sans" to "NotoSans.ttf", "Oxygen" to "Oxygen.ttf",
    "PT" to "PT.ttf", "Roboto" to "Roboto.ttf", "Share Tech" to "ShareTech.ttf",
    "Source Code Pro" to "SourceCodePro.ttf", "Space" to "Space.ttf", "Syne" to "Syne.ttf",
    "Ubuntu" to "Ubuntu.ttf", "VT323" to "VT323.ttf"
)

internal data class TerminalTheme(
    val name: String,
    val colors: List<String>,
    val background: String,
    val foreground: String
)

internal data class TerminalAppearance(
    val fontFamily: String = "Noto Sans",
    val fontSize: Float = 14f,
    val themeName: String = "KaiTerm Dark",
    val cursorShape: String = "block",
    val scrollbackLines: Int = -1,
    val scrollOnKeystroke: Boolean = true,
    val scrollbarVisible: Boolean = true,
    val audibleBell: Boolean = false,
    // Extra characters, besides JediTerm's defaults (whitespace, quotes, brackets, $, <>), where a double-click selection stops.
    val wordSeparators: String = "=;"
)

private val terminalThemes by lazy {
    val text = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream("themes.json")) {
        "themes.json is missing."
    }.bufferedReader().use { it.readText() }
    Json.parseToJsonElement(text).jsonArray.mapNotNull { element ->
        val value = element.jsonObject
        val name = value["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        TerminalTheme(
            name = name,
            colors = (1..16).map { index -> value["color_${index.toString().padStart(2, '0')}"]?.jsonPrimitive?.contentOrNull ?: "#000000" },
            background = value["background"]?.jsonPrimitive?.contentOrNull ?: "#101214",
            foreground = value["foreground"]?.jsonPrimitive?.contentOrNull ?: "#e6edf3"
        )
    }
}

internal fun terminalTheme(name: String): TerminalTheme =
    terminalThemes.firstOrNull { it.name == name }
        ?: terminalThemes.firstOrNull { it.name == "KaiTerm Dark" }
        ?: TerminalTheme("KaiTerm Dark", List(16) { "#000000" }, "#101214", "#e6edf3")

internal fun terminalFont(family: String, size: Float): Font {
    val resource = terminalFontFiles[family]?.let { "fonts/$it" }
    val bundled = resource?.let { path ->
        runCatching {
            checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(path)).use { stream ->
                Font.createFont(Font.TRUETYPE_FONT, stream)
            }
        }.onFailure { error ->
            System.err.println("Could not load terminal font \"$family\" from $path: ${error.message}")
        }.getOrNull()
    }
    return (bundled ?: Font(family.ifBlank { Font.MONOSPACED }, Font.PLAIN, size.toInt())).deriveFont(size)
}

internal fun terminalScrollbackCapacity(lines: Int): Int =
    if (lines == -1) 100_000 else lines.coerceAtLeast(0)
