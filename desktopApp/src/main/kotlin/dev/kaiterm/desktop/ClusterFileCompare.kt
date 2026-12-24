package dev.kaiterm.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal enum class ClusterCompareSource { FILES, SCREEN_BUFFER }
internal data class ClusterFileCompareRequest(val sessions: List<LocalTerminalSession>, val source: ClusterCompareSource)
@Stable
internal class ClusterFileCompareTab(val id: String, val title: String, val request: ClusterFileCompareRequest) {
    var path by mutableStateOf("")
    var loading by mutableStateOf(false)
    var result by mutableStateOf<ClusterFileCompareResult?>(null)
    var referenceIndex by mutableIntStateOf(0)
    var targetIndex by mutableIntStateOf(1)
}
internal data class ClusterFileCompareContent(val session: LocalTerminalSession, val text: String? = null, val error: String? = null)
internal data class ClusterFileCompareResult(val label: String, val contents: List<ClusterFileCompareContent>)
internal enum class SideBySideDiffKind { SAME, REMOVED, ADDED, CHANGED }
internal data class SideBySideDiffRow(val left: String?, val right: String?, val kind: SideBySideDiffKind)
internal data class NumberedSideBySideDiffRow(val leftLine: Int?, val rightLine: Int?, val row: SideBySideDiffRow)

internal fun sideBySideDiff(left: String, right: String): List<SideBySideDiffRow> {
    val leftLines = left.split('\n')
    val rightLines = right.split('\n')
    val rows = mutableListOf<SideBySideDiffRow>()
    var leftIndex = 0
    var rightIndex = 0
    while (leftIndex < leftLines.size || rightIndex < rightLines.size) {
        val leftLine = leftLines.getOrNull(leftIndex)
        val rightLine = rightLines.getOrNull(rightIndex)
        when {
            leftLine == null -> { rows += SideBySideDiffRow(null, rightLine, SideBySideDiffKind.ADDED); rightIndex++ }
            rightLine == null -> { rows += SideBySideDiffRow(leftLine, null, SideBySideDiffKind.REMOVED); leftIndex++ }
            leftLine == rightLine -> { rows += SideBySideDiffRow(leftLine, rightLine, SideBySideDiffKind.SAME); leftIndex++; rightIndex++ }
            else -> {
                val nextOnRight = (rightIndex + 1 until minOf(rightLines.size, rightIndex + 13)).firstOrNull { rightLines[it] == leftLine }
                val nextOnLeft = (leftIndex + 1 until minOf(leftLines.size, leftIndex + 13)).firstOrNull { leftLines[it] == rightLine }
                when {
                    nextOnRight != null && (nextOnLeft == null || nextOnRight - rightIndex <= nextOnLeft - leftIndex) -> {
                        repeat(nextOnRight - rightIndex) { rows += SideBySideDiffRow(null, rightLines[rightIndex++], SideBySideDiffKind.ADDED) }
                    }
                    nextOnLeft != null -> repeat(nextOnLeft - leftIndex) { rows += SideBySideDiffRow(leftLines[leftIndex++], null, SideBySideDiffKind.REMOVED) }
                    else -> { rows += SideBySideDiffRow(leftLine, rightLine, SideBySideDiffKind.CHANGED); leftIndex++; rightIndex++ }
                }
            }
        }
    }
    return rows
}

internal fun numberDiffRows(rows: List<SideBySideDiffRow>): List<NumberedSideBySideDiffRow> {
    var leftLine = 1
    var rightLine = 1
    return rows.map { row ->
        NumberedSideBySideDiffRow(if (row.left == null) null else leftLine++, if (row.right == null) null else rightLine++, row)
    }
}

internal fun changedRange(text: String, other: String): IntRange? {
    var prefix = 0
    while (prefix < text.length && prefix < other.length && text[prefix] == other[prefix]) prefix++
    var suffix = 0
    while (suffix < text.length - prefix && suffix < other.length - prefix && text[text.lastIndex - suffix] == other[other.lastIndex - suffix]) suffix++
    return (prefix until text.length - suffix).takeIf { !it.isEmpty() }
}

private fun highlightedDiffText(text: String, other: String, highlight: Color): AnnotatedString = buildAnnotatedString {
    val changed = changedRange(text, other)
    if (changed == null) append(text)
    else {
        append(text.substring(0, changed.first))
        withStyle(SpanStyle(background = highlight)) { append(text.substring(changed)) }
        append(text.substring(changed.last + 1))
    }
}

@Composable
internal fun ClusterFileComparePage(state: TerminalWorkspaceState, tab: ClusterFileCompareTab, onClose: () -> Unit) {
    val request = tab.request
    val result = tab.result
    Column(Modifier.fillMaxSize().padding(DesktopDimensions.SpacingMd), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
            Text(if (request.source == ClusterCompareSource.FILES) "Compare remote files" else "Compare screen / buffer", style = DesktopTheme.typography.titleLarge)
            if (result == null && request.source == ClusterCompareSource.FILES) {
                Text("Read the same text file through each open shell terminal in this split. Files are limited to 8 KiB.", color = DesktopTheme.colorScheme.onSurfaceVariant)
                Text(request.sessions.joinToString("  •  ") { it.title }, maxLines = 2, overflow = TextOverflow.Ellipsis, color = DesktopTheme.colorScheme.onSurfaceVariant)
                DesktopOutlinedTextField(
                    value = tab.path,
                    onValueChange = { tab.path = it },
                    label = { Text("Remote file path") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { state.compareClusterRemoteFile(tab) }),
                    fieldModifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                    TextButton(onClick = onClose) { Text("Cancel") }
                    TextButton(onClick = { state.compareClusterRemoteFile(tab) }, enabled = tab.path.trim().isNotEmpty() && !tab.loading) {
                        Text(if (tab.loading) "Reading…" else "Compare")
                    }
                }
            } else if (result == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text("Reading terminal buffers…") }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onClick = onClose) { Text("Cancel") } }
            } else {
                Text(result.label, maxLines = 1, overflow = TextOverflow.Ellipsis, color = DesktopTheme.colorScheme.onSurfaceVariant)
                val successful = result.contents.indices.filter { result.contents[it].text != null }
                if (successful.size < 2) {
                    result.contents.forEach { content ->
                        Text("${content.session.title}: ${content.error ?: "No readable text returned."}", color = DesktopTheme.colorScheme.error)
                    }
                    Spacer(Modifier.weight(1f))
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                        Text("Reference", modifier = Modifier.align(Alignment.CenterVertically), style = DesktopTheme.typography.titleSmall)
                        successful.forEach { index ->
                            TextButton(onClick = {
                                tab.referenceIndex = index
                                if (tab.targetIndex == index) tab.targetIndex = successful.first { it != index }
                            }) { Text(result.contents[index].session.title) }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                        Text("Compare with", modifier = Modifier.align(Alignment.CenterVertically), style = DesktopTheme.typography.titleSmall)
                        successful.filter { it != tab.referenceIndex }.forEach { index ->
                            TextButton(onClick = { tab.targetIndex = index }) { Text(result.contents[index].session.title) }
                        }
                    }
                    val reference = result.contents.getOrNull(tab.referenceIndex)
                    val target = result.contents.getOrNull(tab.targetIndex)
                    if (reference?.text != null && target?.text != null) {
                        val rows = remember(reference.text, target.text) { numberDiffRows(sideBySideDiff(reference.text, target.text)) }
                        Row(Modifier.fillMaxWidth().padding(top = DesktopDimensions.SpacingSm)) {
                            Text(reference.session.title, Modifier.weight(1f), style = DesktopTheme.typography.titleSmall)
                            Spacer(Modifier.width(DesktopDimensions.SpacingSm))
                            Text(target.session.title, Modifier.weight(1f), style = DesktopTheme.typography.titleSmall)
                        }
                        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
                            LazyColumn(Modifier.fillMaxSize().border(1.dp, DesktopTheme.colorScheme.outline, RoundedCornerShape(4.dp))) {
                                items(rows.size) { index ->
                                    val numbered = rows[index]
                                    val row = numbered.row
                                    val (marker, tint, markerColor) = when (row.kind) {
                                        SideBySideDiffKind.REMOVED -> Triple("−", DesktopTheme.colorScheme.error.copy(alpha = 0.32f), DesktopTheme.colorScheme.error)
                                        SideBySideDiffKind.ADDED -> Triple("+", DesktopTheme.colorScheme.primary.copy(alpha = 0.32f), DesktopTheme.colorScheme.primary)
                                        SideBySideDiffKind.CHANGED -> Triple("≈", DesktopTheme.colorScheme.surfaceVariant, DesktopTheme.colorScheme.onSurface)
                                        SideBySideDiffKind.SAME -> Triple("", Color.Unspecified, DesktopTheme.colorScheme.onSurfaceVariant)
                                    }
                                    val leftText = if (row.kind == SideBySideDiffKind.CHANGED) highlightedDiffText(row.left.orEmpty(), row.right.orEmpty(), DesktopTheme.colorScheme.error.copy(alpha = 0.55f)) else AnnotatedString(row.left.orEmpty())
                                    val rightText = if (row.kind == SideBySideDiffKind.CHANGED) highlightedDiffText(row.right.orEmpty(), row.left.orEmpty(), DesktopTheme.colorScheme.primary.copy(alpha = 0.55f)) else AnnotatedString(row.right.orEmpty())
                                    Row(Modifier.fillMaxWidth().then(if (tint == Color.Unspecified) Modifier else Modifier.background(tint))) {
                                        Text(marker, Modifier.width(20.dp).padding(start = 5.dp), color = markerColor, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                                        Row(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                            Text(numbered.leftLine?.toString().orEmpty().padStart(4), Modifier.width(40.dp), color = DesktopTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                                            Text(leftText, Modifier.weight(1f), fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        Spacer(Modifier.width(DesktopDimensions.SpacingSm))
                                        Row(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                            Text(numbered.rightLine?.toString().orEmpty().padStart(4), Modifier.width(40.dp), color = DesktopTheme.colorScheme.onSurfaceVariant, fontFamily = FontFamily.Monospace)
                                            Text(rightText, Modifier.weight(1f), fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onClick = onClose) { Text("Close") } }
            }
    }
}

