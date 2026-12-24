package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TerminalLayoutTest {
    @Test
    fun combinesAllVisibleTabsAndSeparatesEveryPaneBackIntoTabs() {
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.tabs += TerminalTab("one", "One", TerminalLayout.Pane("1"))
            state.tabs += TerminalTab("two", "Two", TerminalLayout.Split(SplitDirection.HORIZONTAL, TerminalLayout.Pane("2"), TerminalLayout.Pane("3")))
            state.tabs += TerminalTab("three", "Three", TerminalLayout.Pane("4"))

            state.splitAllTabs("two")

            assertEquals(listOf("two"), state.tabs.map(TerminalTab::id))
            assertEquals(listOf("2", "3", "1", "4"), sessionIds(state.tabs.single().layout))

            state.unsplitTab("two")

            assertEquals(listOf("2", "3", "1", "4"), state.tabs.map { sessionIds(it.layout).single() })
        } finally {
            state.close()
        }
    }

    @Test
    fun createsBalancedClusterGrid() {
        val layout = assertIs<TerminalLayout.Split>(balancedSplitLayout((1..5).map(Int::toString)))
        val firstRow = assertIs<TerminalLayout.Split>(layout.first)
        val secondRow = assertIs<TerminalLayout.Split>(layout.second)

        assertEquals(SplitDirection.VERTICAL, layout.direction)
        assertEquals(listOf("1", "2", "3"), sessionIds(firstRow))
        assertEquals(listOf("4", "5"), sessionIds(secondRow))
        assertEquals(SplitDirection.HORIZONTAL, firstRow.direction)
        assertEquals(SplitDirection.HORIZONTAL, secondRow.direction)
        assertEquals(0.5f, layout.initialRatio)
        assertEquals(2f / 3f, firstRow.initialRatio)
        assertEquals(0.5f, secondRow.initialRatio)
    }

    @Test
    fun redistributesSpaceAfterClosingOneOfThreeHorizontalPanes() {
        val layout = TerminalLayout.Split(
            SplitDirection.HORIZONTAL,
            TerminalLayout.Split(SplitDirection.HORIZONTAL, TerminalLayout.Pane("1"), TerminalLayout.Pane("2")),
            TerminalLayout.Pane("3"),
            2f / 3f
        )

        val remaining = assertIs<TerminalLayout.Split>(remove(layout, "1"))

        assertEquals(listOf("2", "3"), sessionIds(remaining))
        assertEquals(0.5f, remaining.initialRatio)
    }

    @Test
    fun swapAndFlipActOnTheInnermostSplitHoldingTheTerminal() {
        val inner = TerminalLayout.Split(SplitDirection.VERTICAL, TerminalLayout.Pane("b"), TerminalLayout.Pane("c"), 0.3f)
        val layout = TerminalLayout.Split(SplitDirection.HORIZONTAL, TerminalLayout.Pane("a"), inner)

        val swapped = assertIs<TerminalLayout.Split>(updateInnermostSplit(layout, "c") { it.copy(first = it.second, second = it.first, initialRatio = 1f - it.initialRatio) })
        assertEquals(listOf("a", "c", "b"), sessionIds(swapped))
        assertEquals(SplitDirection.HORIZONTAL, swapped.direction)
        assertEquals(0.7f, assertIs<TerminalLayout.Split>(swapped.second).initialRatio)

        val flipped = assertIs<TerminalLayout.Split>(updateInnermostSplit(layout, "a") { it.copy(direction = SplitDirection.VERTICAL) })
        assertEquals(SplitDirection.VERTICAL, flipped.direction)
        assertEquals(SplitDirection.VERTICAL, assertIs<TerminalLayout.Split>(flipped.second).direction)
    }
}

class TerminalPopoutTest {
    @Test
    fun aPoppedOutTabLeavesTheTabBarAndTheNextTabBecomesActive() {
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.newTerminal(); state.newTerminal(); state.newTerminal()
            val (first, second, third) = state.tabs.toList()
            state.activate(second)
            state.popOut(second.id)
            assertEquals(listOf(first.id, third.id), state.visibleTabs.map { it.id })
            assertEquals(third.id, state.activeTabId)

            // Selecting the popped-out window must leave the main window on its own tab.
            state.focused(state.session(sessionIds(second.layout).first())!!)
            assertEquals(third.id, state.activeTabId)
            assertEquals(sessionIds(second.layout).first(), state.activeSessionId)

            // Moving the first tab "right" steps over the hidden one.
            state.moveTab(first.id, 1)
            assertEquals(listOf(second.id, third.id, first.id), state.tabs.map { it.id })

            state.reattach(second.id)
            assertEquals(listOf(second.id, third.id, first.id), state.visibleTabs.map { it.id })
            assertEquals(second.id, state.activeTabId)
        } finally {
            state.close()
        }
    }
}
