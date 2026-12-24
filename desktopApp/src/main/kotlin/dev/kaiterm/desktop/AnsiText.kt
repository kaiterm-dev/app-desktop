package dev.kaiterm.desktop

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight

private val ansiSequence = Regex("\\u001B\\[([0-?]*)([ -/]*)([@-~])")
private val ansiColors = mapOf(
    30 to Color(0xFF101214), 31 to Color(0xFFFF6B6B), 32 to Color(0xFF57E389), 33 to Color(0xFFFFD166),
    34 to Color(0xFF7AA2FF), 35 to Color(0xFFD183FF), 36 to Color(0xFF4DD4D4), 37 to Color(0xFFD9DEE4),
    90 to Color(0xFF74808B), 91 to Color(0xFFFF8787), 92 to Color(0xFF69F0AE), 93 to Color(0xFFFFE08A),
    94 to Color(0xFF9BB8FF), 95 to Color(0xFFE0A3FF), 96 to Color(0xFF72EFDD), 97 to Color.White
)

internal fun ansiText(value: String, defaultColor: Color): AnnotatedString {
    val builder = AnnotatedString.Builder()
    var cursor = 0
    var color = defaultColor
    var bold = false
    fun append(text: String) {
        if (text.isEmpty()) return
        val start = builder.length
        builder.append(text)
        builder.addStyle(SpanStyle(color = color, fontWeight = if (bold) FontWeight.Bold else null), start, builder.length)
    }
    ansiSequence.findAll(value).forEach { match ->
        append(value.substring(cursor, match.range.first))
        if (match.groupValues[3] == "m") {
            val codes = match.groupValues[1].split(';').map { it.toIntOrNull() ?: 0 }
            codes.forEach { code -> when {
                code == 0 -> { color = defaultColor; bold = false }
                code == 1 -> bold = true
                code == 22 -> bold = false
                code == 39 -> color = defaultColor
                code in ansiColors -> color = ansiColors.getValue(code)
            } }
        }
        cursor = match.range.last + 1
    }
    append(value.substring(cursor))
    return builder.toAnnotatedString()
}

