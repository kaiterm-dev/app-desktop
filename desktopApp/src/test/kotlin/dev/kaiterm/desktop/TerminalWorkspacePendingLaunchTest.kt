package dev.kaiterm.desktop

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TerminalWorkspacePendingLaunchTest {
    @Test
    fun duplicateShortcutOpensTheTabToTheRightOfTheCurrentTab() {
        val resolve = CountDownLatch(1)
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.openPending(PendingTerminalLaunch("First") { resolve.await(); error("unreachable") })
            val current = state.openPending(PendingTerminalLaunch("Current") { resolve.await(); error("unreachable") })
            state.openPending(PendingTerminalLaunch("Last") { resolve.await(); error("unreachable") })
            state.activeSessionId = current.id

            state.runShortcut("duplicate_terminal")

            assertEquals(listOf("First", "Current", "Current", "Last"), state.tabs.map(TerminalTab::title))
        } finally {
            state.close()
            resolve.countDown()
        }
    }

    @Test
    fun rejectsClustersAndSplitTabsWithMoreThanFortyConnections() {
        val launches = (1..41).map { index -> PendingTerminalLaunch("Host $index") { error("unreachable") } }
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            assertEquals("Clusters support up to 40 connections.", state.openPendingConnections(launches, "tabs", "Cluster"))
            assertEquals("Split tabs support up to 40 connections.", state.openPendingConnections(launches, "split"))
            assertTrue(state.tabs.isEmpty())
        } finally {
            state.close()
        }
    }

    @Test
    fun opensAPendingConnectionBesideTheCurrentTerminal() {
        val resolve = CountDownLatch(1)
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            val current = state.openPending(PendingTerminalLaunch("Current") { resolve.await(); error("unreachable") })
            val opened = checkNotNull(state.openPendingSplit(current.id, SplitDirection.HORIZONTAL, PendingTerminalLaunch("Other") { resolve.await(); error("unreachable") }))

            val layout = state.tabs.single().layout as TerminalLayout.Split
            assertEquals(SplitDirection.HORIZONTAL, layout.direction)
            assertEquals(listOf(current.id, opened.id), sessionIds(layout))
            assertEquals(opened.id, state.activeSessionId)
        } finally {
            state.close()
            resolve.countDown()
        }
    }

    @Test
    fun contextMenuActionRequiresExplicitVisibility() {
        fun action(showInContextMenu: Boolean? = null) = buildJsonObject {
            put("name", "SFTP Dolphin")
            showInContextMenu?.let { put("show_in_context_menu", it) }
            putJsonArray("commands") {
                add(buildJsonObject { put("command", "dolphin") })
            }
        }

        assertNull(action().toContextMenuAction(sql = false))
        assertNotNull(action(true).toContextMenuAction(sql = false))
        assertNull(action(false).toContextMenuAction(sql = false))
    }

    @Test
    fun connectionActionOverridesGlobalActionWithTheSameUuid() {
        val actions = mergedActions(
            buildJsonArray { add(buildJsonObject { put("uuid", "deploy"); put("show_in_context_menu", true) }) },
            buildJsonArray { add(buildJsonObject { put("uuid", "deploy"); put("show_in_context_menu", false) }) }
        )

        assertEquals(1, actions.size)
        assertFalse(actions.single()["show_in_context_menu"]!!.jsonPrimitive.booleanOrNull!!)
    }

    @Test
    fun desktopContextMenuKeepsGroupedActionsInAHeavyweightSubmenu() {
        val menu = JPopupMenu()
        DesktopContextMenuScope(menu).submenu("Open all (2)") {
            item("Split tab") {}
            item("Separate tabs") {}
        }
        menu.useHeavyweightPopups()

        val submenu = menu.components.filterIsInstance<JMenu>().single()
        assertEquals(listOf("Split tab", "Separate tabs"), submenu.menuComponents.filterIsInstance<JMenuItem>().map { it.text })
        assertFalse(menu.isLightWeightPopupEnabled)
        assertFalse(submenu.popupMenu.isLightWeightPopupEnabled)
    }

    @Test
    fun tabContextMenuUsesAHeavyweightPopupAboveTheTerminal() {
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            val menu = state.tabContextMenu(TerminalTab("tab", "Host", TerminalLayout.Pane("session")))
            val submenus = menu.components.filterIsInstance<JMenu>()
            val labels = menu.components.filterIsInstance<JMenuItem>().map { it.text } +
                submenus.flatMap { it.menuComponents.filterIsInstance<JMenuItem>().map(JMenuItem::getText) }

            assertFalse(menu.isLightWeightPopupEnabled)
            assertTrue(submenus.all { !it.popupMenu.isLightWeightPopupEnabled })
            assertTrue("Create cluster from tab" in labels)
            assertTrue("Close tab" in labels)
        } finally {
            state.close()
        }
    }

    @Test
    fun focusedTerminalBecomesActive() {
        val resolve = CountDownLatch(1)
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.openPendingConnections((1..2).map { index ->
                PendingTerminalLaunch("Host $index") { resolve.await(); error("unreachable") }
            }, "split")
            val session = checkNotNull(state.session(sessionIds(state.tabs.single().layout).last()))

            state.focused(session)

            assertEquals(session.id, state.activeSessionId)
        } finally {
            state.close()
            resolve.countDown()
        }
    }

    @Test
    fun createsEveryClusterTabBeforeConnectionsResolve() {
        val resolve = CountDownLatch(1)
        val finished = CountDownLatch(5)
        val state = TerminalWorkspaceState("", TerminalCloseStrategy.ASK, TerminalAppearance())
        try {
            state.openPendingConnections((1..5).map { index ->
                PendingTerminalLaunch("Host $index") {
                    try {
                        resolve.await()
                        error("unreachable")
                    } finally {
                        finished.countDown()
                    }
                }
            }, "tabs", "Cluster")

            assertEquals(5, state.tabs.size)
            assertEquals((1..5).map { "Host $it" }, state.tabs.map(TerminalTab::title))
        } finally {
            state.close()
            resolve.countDown()
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        }
    }
}
