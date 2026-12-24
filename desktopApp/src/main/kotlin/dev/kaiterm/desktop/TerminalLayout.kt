package dev.kaiterm.desktop

internal enum class SplitDirection { HORIZONTAL, VERTICAL }
internal sealed interface TerminalLayout {
    data class Pane(val sessionId: String) : TerminalLayout
    data class Split(val direction: SplitDirection, val first: TerminalLayout, val second: TerminalLayout, val initialRatio: Float = 0.5f) : TerminalLayout
}

internal fun contains(layout: TerminalLayout, id: String): Boolean = when (layout) {
    is TerminalLayout.Pane -> layout.sessionId == id
    is TerminalLayout.Split -> contains(layout.first, id) || contains(layout.second, id)
}
internal fun firstSession(layout: TerminalLayout): String = when (layout) { is TerminalLayout.Pane -> layout.sessionId; is TerminalLayout.Split -> firstSession(layout.first) }
internal fun sessionIds(layout: TerminalLayout): List<String> = when (layout) { is TerminalLayout.Pane -> listOf(layout.sessionId); is TerminalLayout.Split -> sessionIds(layout.first) + sessionIds(layout.second) }

internal fun balancedSplitLayout(sessionIds: List<String>): TerminalLayout {
    require(sessionIds.isNotEmpty())
    val columns = kotlin.math.ceil(kotlin.math.sqrt(sessionIds.size.toDouble())).toInt()
    val rows = sessionIds.chunked(columns).map { row -> evenSplit(row.map { TerminalLayout.Pane(it) }, SplitDirection.HORIZONTAL) }
    return evenSplit(rows, SplitDirection.VERTICAL)
}
internal fun balancedTabLayout(layouts: List<TerminalLayout>): TerminalLayout {
    require(layouts.isNotEmpty())
    val columns = kotlin.math.ceil(kotlin.math.sqrt(layouts.size.toDouble())).toInt()
    val rows = layouts.chunked(columns).map { evenSplit(it, SplitDirection.HORIZONTAL) }
    return evenSplit(rows, SplitDirection.VERTICAL)
}
private fun evenSplit(layouts: List<TerminalLayout>, direction: SplitDirection): TerminalLayout =
    layouts.drop(1).foldIndexed(layouts.first()) { index, current, next ->
        TerminalLayout.Split(direction, current, next, (index + 1f) / (index + 2f))
    }
internal fun replace(layout: TerminalLayout, id: String, transform: (TerminalLayout.Pane) -> TerminalLayout): TerminalLayout = when (layout) {
    is TerminalLayout.Pane -> if (layout.sessionId == id) transform(layout) else layout
    is TerminalLayout.Split -> layout.copy(first = replace(layout.first, id, transform), second = replace(layout.second, id, transform))
}
internal fun swapped(split: TerminalLayout.Split) = split.copy(first = split.second, second = split.first, initialRatio = 1f - split.initialRatio)
internal fun flipped(split: TerminalLayout.Split) = split.copy(
    direction = if (split.direction == SplitDirection.HORIZONTAL) SplitDirection.VERTICAL else SplitDirection.HORIZONTAL
)
/** Applies [transform] to the innermost split that directly holds the pane [id]. */
internal fun updateInnermostSplit(layout: TerminalLayout, id: String, transform: (TerminalLayout.Split) -> TerminalLayout.Split): TerminalLayout = when (layout) {
    is TerminalLayout.Pane -> layout
    is TerminalLayout.Split ->
        if ((layout.first as? TerminalLayout.Pane)?.sessionId == id || (layout.second as? TerminalLayout.Pane)?.sessionId == id) transform(layout)
        else layout.copy(first = updateInnermostSplit(layout.first, id, transform), second = updateInnermostSplit(layout.second, id, transform))
}
internal fun remove(layout: TerminalLayout, id: String): TerminalLayout? = when (layout) {
    is TerminalLayout.Pane -> if (layout.sessionId == id) null else layout
    is TerminalLayout.Split -> {
        val first = remove(layout.first, id); val second = remove(layout.second, id)
        when {
            first == null -> second
            second == null -> first
            else -> {
                val firstSize = splitSize(first, layout.direction)
                val secondSize = splitSize(second, layout.direction)
                layout.copy(first = first, second = second, initialRatio = firstSize.toFloat() / (firstSize + secondSize))
            }
        }
    }
}
private fun splitSize(layout: TerminalLayout, direction: SplitDirection): Int =
    if (layout is TerminalLayout.Split && layout.direction == direction) {
        splitSize(layout.first, direction) + splitSize(layout.second, direction)
    } else 1
