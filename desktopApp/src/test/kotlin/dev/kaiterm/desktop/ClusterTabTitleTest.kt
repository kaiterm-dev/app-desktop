package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClusterTabTitleTest {
    private fun withState(block: (TerminalWorkspaceState) -> Unit) {
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.tabs += TerminalTab("t1", "Host", TerminalLayout.Split(SplitDirection.HORIZONTAL, TerminalLayout.Pane("a"), TerminalLayout.Pane("b")))
            block(state)
        } finally {
            state.close()
        }
    }

    private fun createCluster(state: TerminalWorkspaceState, sessionIds: List<String>, name: String, renameTab: Boolean) {
        state.requestCluster(sessionIds, renameTab)
        state.clusterName = name
        state.createCluster()
    }

    @Test
    fun clusterFromTabRenamesTabAndBreakingRestoresIt() = withState { state ->
        createCluster(state, listOf("a", "b"), "Web", renameTab = true)
        assertEquals("Web", state.tabs.single().title)
        state.breakCluster("Web")
        assertEquals("Host", state.tabs.single().title)
        assertEquals(null, state.tabs.single().titleBeforeCluster)
    }

    @Test
    fun clusterFromSinglePaneKeepsTabTitle() = withState { state ->
        createCluster(state, listOf("a"), "Web", renameTab = false)
        assertEquals("Host", state.tabs.single().title)
    }

    @Test
    fun tabLeavingClusterRestoresTitle() = withState { state ->
        createCluster(state, listOf("a", "b"), "Web", renameTab = true)
        state.leaveClusters(state.tabs.single())
        assertEquals("Host", state.tabs.single().title)
        assertFalse(state.tabHasCluster(state.tabs.single()))
    }

    @Test
    fun rememberedTitleSurvivesSecondClusterCreation() = withState { state ->
        createCluster(state, listOf("a", "b"), "Web", renameTab = true)
        createCluster(state, listOf("a", "b"), "Db", renameTab = true)
        assertEquals("Db", state.tabs.single().title)
        state.breakCluster("Db")
        assertEquals("Host", state.tabs.single().title)
    }

    @Test
    fun renameTabChangesTitleAndIgnoresBlankNames() = withState { state ->
        val tab = state.tabs.single()
        state.requestRenameTab(tab)
        assertEquals("Host", state.tabName)
        state.tabName = "  "
        state.renameTab()
        assertEquals("Host", state.tabs.single().title)
        state.tabName = " Database "
        state.renameTab()
        assertEquals("Database", state.tabs.single().title)
        assertEquals(null, state.renamingTabId)
    }

    @Test
    fun chosenNameSurvivesLeavingTheCluster() = withState { state ->
        createCluster(state, listOf("a", "b"), "Web", renameTab = true)
        state.requestRenameTab(state.tabs.single())
        state.tabName = "Frontends"
        state.renameTab()
        state.leaveClusters(state.tabs.single())
        assertEquals("Frontends", state.tabs.single().title)
    }

    @Test
    fun splitNameValidation() {
        assertTrue(splitNameError(" ".trim(), cluster = false, clusterNames = emptyList()).isNotEmpty())
        assertEquals("", splitNameError("Web", cluster = false, clusterNames = listOf("Web")))
        assertTrue(splitNameError("Web", cluster = true, clusterNames = listOf("Web")).isNotEmpty())
        assertEquals("", splitNameError("Db", cluster = true, clusterNames = listOf("Web")))
    }
}
