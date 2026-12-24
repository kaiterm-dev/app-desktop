package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class ClusterFileCompareTest {
    @Test
    fun alignsNearbyInsertedAndRemovedLines() {
        val rows = sideBySideDiff("one\ntwo\nthree", "one\nadded\ntwo")

        assertEquals(
            listOf(
                SideBySideDiffRow("one", "one", SideBySideDiffKind.SAME),
                SideBySideDiffRow(null, "added", SideBySideDiffKind.ADDED),
                SideBySideDiffRow("two", "two", SideBySideDiffKind.SAME),
                SideBySideDiffRow("three", null, SideBySideDiffKind.REMOVED)
            ),
            rows
        )
    }

    @Test
    fun marksUnmatchedLinesAsChanged() {
        assertEquals(
            listOf(SideBySideDiffRow("before", "after", SideBySideDiffKind.CHANGED)),
            sideBySideDiff("before", "after")
        )
    }

    @Test
    fun numbersEachSideWithoutCountingInsertedOrRemovedRows() {
        val numbered = numberDiffRows(
            listOf(
                SideBySideDiffRow("one", "one", SideBySideDiffKind.SAME),
                SideBySideDiffRow(null, "added", SideBySideDiffKind.ADDED),
                SideBySideDiffRow("two", "two", SideBySideDiffKind.SAME)
            )
        )

        assertEquals(listOf(1, null, 2), numbered.map(NumberedSideBySideDiffRow::leftLine))
        assertEquals(listOf(1, 2, 3), numbered.map(NumberedSideBySideDiffRow::rightLine))
    }

    @Test
    fun findsOnlyTheChangedSpanWithinALine() {
        assertEquals(7..9, changedRange("prefix old suffix", "prefix new suffix"))
        assertEquals(null, changedRange("same", "same"))
    }
}
