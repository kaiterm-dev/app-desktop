package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.expandCommandVariables
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowScope
import java.awt.KeyboardFocusManager
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Cursor
import java.awt.event.KeyEvent
import org.jetbrains.compose.splitpane.ExperimentalSplitPaneApi
import org.jetbrains.compose.splitpane.HorizontalSplitPane
import org.jetbrains.compose.splitpane.VerticalSplitPane
import org.jetbrains.compose.splitpane.rememberSplitPaneState
import java.util.UUID
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import dev.kaiterm.shared.actions.actionCommands
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.roundToInt

internal data class TerminalTab(val id: String, val title: String, val layout: TerminalLayout, val poppedOut: Boolean = false, val titleBeforeCluster: String? = null)
internal data class FixedWorkspaceTab(val id: String, val title: String)
internal data class PendingTerminalLaunch(val title: String, val resolve: () -> TerminalLaunchSpec)
private const val MAX_CLUSTER_OR_SPLIT_CONNECTIONS = 40
private const val SCREEN_BUFFER_COMPARE_LINES = 1_000
private const val SCREEN_BUFFER_COMPARE_MAX_CHARS = 8 * 1024

private fun remoteChild(directory: String, name: String): String = when (directory) {
    ".", "" -> name
    "/" -> "/$name"
    else -> directory.trimEnd('/') + "/" + name
}
private fun remoteParent(directory: String): String = when (directory.trimEnd('/')) {
    "", ".", "/" -> "."
    else -> directory.trimEnd('/').substringBeforeLast('/', ".").ifBlank { "/" }
}

@Stable
internal class TerminalWorkspaceState(
    shellProgram: String,
    closeStrategy: TerminalCloseStrategy,
    private var appearance: TerminalAppearance,
    retainHistoryOnReconnect: Boolean = false,
    private val store: DesktopWorkspaceStore? = null
) : TerminalSessionEvents, AutoCloseable {
    private var shellProgram = shellProgram
    private var closeStrategy = closeStrategy
    private var retainHistoryOnReconnect = retainHistoryOnReconnect
    val tabs = mutableStateListOf<TerminalTab>()
    private val sessions = mutableStateMapOf<String, LocalTerminalSession>()
    private val clusters = mutableStateMapOf<String, String>()
    private val fileTransferScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val transfers = SessionFileTransfers(store, fileTransferScope)
    val aiControllers = mutableStateMapOf<String, AiChatController>()
    private val popoutFocusRequests = mutableStateMapOf<String, Int>()
    var activeTabId by mutableStateOf<String?>(null)
    var activeSessionId by mutableStateOf<String?>(null)
    var closeConfirmation by mutableStateOf<LocalTerminalSession?>(null)
    var closeTabConfirmation by mutableStateOf<TerminalTab?>(null)
    var errorMessage by mutableStateOf<String?>(null)
    private var nextClusterFileCompareTabNumber by mutableIntStateOf(1)
    val clusterFileCompareTabs = mutableStateListOf<ClusterFileCompareTab>()
    var pendingClusterSessionIds by mutableStateOf<List<String>?>(null)
    var clusterName by mutableStateOf("")
    var renamingTabId by mutableStateOf<String?>(null)
    var tabName by mutableStateOf("")
    private var renameTabOnCluster = false
    var onOpenAsSftp: (LocalTerminalSession) -> Unit = {}

    fun updateAppearance(value: TerminalAppearance) {
        appearance = value
        sessions.values.forEach { it.updateAppearance(value) }
    }

    fun updateSettings(shellProgram: String, closeStrategy: TerminalCloseStrategy, retainHistoryOnReconnect: Boolean) {
        this.shellProgram = shellProgram
        this.closeStrategy = closeStrategy
        this.retainHistoryOnReconnect = retainHistoryOnReconnect
    }

    fun refreshActions(document: JsonObject) {
        val config = document["config"] as? JsonObject ?: JsonObject(emptyMap())
        val connections = (document["connections"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        sessions.values.forEach { session ->
            val connection = connections.firstOrNull { it["uuid"]?.jsonPrimitive?.contentOrNull == session.launchSpec.actionVariables["uuid"] }
                ?: return@forEach
            val field = if (session.launchSpec.protocol == "mysql") "sql_actions" else "ssh_actions"
            val actions = mergedActions(config[field], connection[field])
                .filter(::actionSupportedHere)
            session.updateActions(actions)
        }
    }

    fun newTerminal(): LocalTerminalSession {
        val localShell = parseLocalShellProgram(shellProgram)
        val session = createSession(TerminalLaunchSpec("Local", localShellCommand(localShell), environment = localShell.environment, startupActions = localShellIntegration()))
        val tab = TerminalTab(UUID.randomUUID().toString(), session.title, TerminalLayout.Pane(session.id))
        tabs += tab
        activeTabId = tab.id
        activeSessionId = session.id
        return session
    }

    fun runShortcut(command: String) {
        val selectedSessionId = focusedSessionId() ?: activeSessionId
        when (command) {
            "split_horizontal" -> selectedSessionId?.let { splitNewTerminal(it, SplitDirection.HORIZONTAL) }
            "split_vertical" -> selectedSessionId?.let { splitNewTerminal(it, SplitDirection.VERTICAL) }
            "swap_split" -> selectedSessionId?.let(::swapSplit)
            "toggle_split_direction" -> selectedSessionId?.let(::toggleSplitDirection)
            "search_terminal" -> selectedSessionId?.let(sessions::get)?.performAction("Find")
            "copy_terminal" -> selectedSessionId?.let(sessions::get)?.performAction("Copy")
            "paste_terminal" -> selectedSessionId?.let(sessions::get)?.performAction("Paste")
            "select_all_terminal" -> selectedSessionId?.let(sessions::get)?.performAction("Select All")
            "duplicate_terminal" -> selectedSessionId?.let { sessionId ->
                duplicateTerminal(sessionId) { spec, resolve -> openTabToRight(sessionId, spec, resolve) }
            }
            "open_local_terminal" -> newTerminal()
            "switch_tab_previous" -> switchTab(-1)
            "switch_tab_next" -> switchTab(1)
        }
    }

    private fun focusedSessionId(): String? {
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return null
        return sessions.entries.firstOrNull { (_, session) ->
            owner === session.component || SwingUtilities.isDescendingFrom(owner, session.component)
        }?.key
    }

    // Tabs shown in the tab bar: a popped-out tab lives in its own window and is not listed.
    val visibleTabs: List<TerminalTab> get() = tabs.filter { !it.poppedOut }

    private fun switchTab(direction: Int) {
        val visible = visibleTabs
        if (visible.size < 2) return
        val current = visible.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
        activate(visible[(current + direction + visible.size) % visible.size])
    }

    fun open(launchSpec: TerminalLaunchSpec, resolveLaunchSpec: (() -> TerminalLaunchSpec)? = null): LocalTerminalSession {
        val session = createSession(launchSpec, resolveLaunchSpec)
        val tab = TerminalTab(UUID.randomUUID().toString(), session.title, TerminalLayout.Pane(session.id))
        tabs += tab
        activeTabId = tab.id
        activeSessionId = session.id
        if (resolveLaunchSpec != null) session.startPending()
        return session
    }

    fun openPending(launch: PendingTerminalLaunch): LocalTerminalSession =
        open(TerminalLaunchSpec(launch.title, emptyList()), launch.resolve)

    fun openPendingSplit(targetSessionId: String, direction: SplitDirection, launch: PendingTerminalLaunch): LocalTerminalSession? {
        if (hasAi(targetSessionId)) return null
        val index = tabs.indexOfFirst { contains(it.layout, targetSessionId) }
        if (index < 0) return null
        val session = createSession(TerminalLaunchSpec(launch.title, emptyList()), launch.resolve)
        val tab = tabs[index]
        tabs[index] = tab.copy(layout = replace(tab.layout, targetSessionId) {
            TerminalLayout.Split(direction, it, TerminalLayout.Pane(session.id))
        })
        activeTabId = tab.id
        activeSessionId = session.id
        session.startPending()
        return session
    }

    // staggerMillis: pause between starting one connection and the next (the "Connections and commands stagger").
    fun openPendingConnections(launches: List<PendingTerminalLaunch>, openMode: String, clusterName: String? = null, staggerMillis: Long = 0, splitTitle: String? = null): String? {
        if (launches.size > MAX_CLUSTER_OR_SPLIT_CONNECTIONS) {
            val limitMessage = when {
                clusterName != null -> "Clusters support up to $MAX_CLUSTER_OR_SPLIT_CONNECTIONS connections."
                openMode == "split" -> "Split tabs support up to $MAX_CLUSTER_OR_SPLIT_CONNECTIONS connections."
                else -> null
            }
            if (limitMessage != null) return limitMessage
        }
        val sessions = launches.map { createSession(TerminalLaunchSpec(it.title, emptyList()), it.resolve) }
        openSessions(sessions, openMode, clusterName, splitTitle)
        if (staggerMillis <= 0) { sessions.forEach(LocalTerminalSession::startPending); return null }
        Thread.ofVirtual().name("kaiterm-connection-stagger").start {
            sessions.forEachIndexed { index, session ->
                if (index > 0) Thread.sleep(staggerMillis)
                SwingUtilities.invokeLater(session::startPending)
            }
        }
        return null
    }

    private fun openSessions(opened: List<LocalTerminalSession>, openMode: String, clusterName: String?, splitTitle: String? = null) {
        if (opened.isEmpty()) return
        clusterName?.let { name -> opened.forEach { clusters[it.id] = name } }
        if (openMode == "tabs") {
            opened.forEach { session -> tabs += TerminalTab(UUID.randomUUID().toString(), session.title, TerminalLayout.Pane(session.id)) }
            tabs.lastOrNull()?.let { activeTabId = it.id; activeSessionId = firstSession(it.layout) }
        } else {
            val layout = balancedSplitLayout(opened.map { it.id })
            val tab = TerminalTab(UUID.randomUUID().toString(), splitTitle ?: clusterName ?: "Connections", layout)
            tabs += tab
            activeTabId = tab.id
            activeSessionId = opened.first().id
        }
    }

    private fun createSession(launchSpec: TerminalLaunchSpec, resolveLaunchSpec: (() -> TerminalLaunchSpec)? = null): LocalTerminalSession {
        val id = UUID.randomUUID().toString()
        val session = LocalTerminalSession(id, launchSpec, closeStrategy, appearance, retainHistoryOnReconnect, this, resolveLaunchSpec)
        sessions[id] = session
        return session
    }

    fun hasAi(sessionId: String) = aiControllers.containsKey(sessionId)
    private fun layoutHasAi(layout: TerminalLayout) = sessionIds(layout).any(::hasAi)

    fun splitNewTerminal(targetSessionId: String, direction: SplitDirection) {
        if (hasAi(targetSessionId)) return
        val index = tabs.indexOfFirst { contains(it.layout, targetSessionId) }
        if (index < 0) return
        duplicateTerminal(targetSessionId) { launchSpec, resolve -> addSplitTerminal(targetSessionId, direction, launchSpec, resolve) }
    }

    private fun duplicateTerminal(
        targetSessionId: String,
        openDuplicate: (TerminalLaunchSpec, (() -> TerminalLaunchSpec)?) -> Unit
    ) {
        val source = sessions[targetSessionId] ?: return
        val directory = source.currentDirectory()
        val resolver = source.resolveLaunchSpec
        // A connection resolves its settings again every time it opens, so the duplicate also picks up edits made since the source opened.
        if (resolver == null) openDuplicate(source.launchSpec.duplicateForSplit(directory), null)
        else openDuplicate(TerminalLaunchSpec(source.launchSpec.title, emptyList())) { resolver().inDirectory(directory) }
    }

    private fun openTabToRight(targetSessionId: String, launchSpec: TerminalLaunchSpec, resolveLaunchSpec: (() -> TerminalLaunchSpec)?) {
        val index = tabs.indexOfFirst { contains(it.layout, targetSessionId) }
        if (index < 0) return
        val session = createSession(launchSpec, resolveLaunchSpec)
        tabs.add(index + 1, TerminalTab(UUID.randomUUID().toString(), session.title, TerminalLayout.Pane(session.id)))
        activeTabId = tabs[index + 1].id
        activeSessionId = session.id
        if (resolveLaunchSpec != null) session.startPending()
    }

    private fun addSplitTerminal(
        targetSessionId: String,
        direction: SplitDirection,
        launchSpec: TerminalLaunchSpec,
        resolveLaunchSpec: (() -> TerminalLaunchSpec)?
    ) {
        val index = tabs.indexOfFirst { contains(it.layout, targetSessionId) }
        if (index < 0) return
        val session = createSession(launchSpec, resolveLaunchSpec)
        val tab = tabs[index]
        tabs[index] = tab.copy(layout = replace(tab.layout, targetSessionId) {
            TerminalLayout.Split(direction, it, TerminalLayout.Pane(session.id))
        })
        activeSessionId = session.id
        if (resolveLaunchSpec != null) session.startPending()
    }

    fun session(id: String) = sessions[id]
    fun attachAi(sessionId: String, controller: AiChatController) { aiControllers[sessionId] = controller }
    /** Moves the tab one listed position towards [offset]; false when it is already at that end. */
    fun moveTab(tabId: String, offset: Int): Boolean {
        val from = tabs.indexOfFirst { it.id == tabId }
        if (from < 0 || offset == 0) return false
        // Step over popped-out tabs: they are not in the tab bar, so one step means the next listed tab.
        val step = if (offset > 0) 1 else -1
        var to = from + step
        while (to in tabs.indices && tabs[to].poppedOut) to += step
        if (to !in tabs.indices) return false
        tabs.add(to, tabs.removeAt(from))
        return true
    }
    fun tabConnected(tab: TerminalTab): Boolean = sessionIds(tab.layout).mapNotNull(sessions::get).all { it.connected }
    fun hasDisconnected(): Boolean = sessions.values.any { it.connectionStatus() == "closed" }
    fun clearDisconnected() = sessions.values.filter { it.connectionStatus() == "closed" }.toList().forEach(::closeSession)
    fun runSidebarAction(action: DesktopAction): String {
        val session = (focusedSessionId() ?: activeSessionId)?.let(sessions::get)
            ?: return "Open a terminal before running ${action.name}."
        if (session.launchSpec.protocol in setOf("sftp", "ftp")) return "Actions are not supported by file transfer terminals."
        if (action.sql != (session.launchSpec.database != null)) return "This action is not supported by the selected terminal."
        session.runAction(action.copy(command = action.command.map { expandActionVariables(it, session.launchSpec.actionVariables) },
            entries = action.entries.map { it.copy(command = expandActionVariables(it.command, session.launchSpec.actionVariables)) }))
        return "Ran ${action.name}."
    }
    private fun runContextMenuAction(session: LocalTerminalSession, action: DesktopAction) {
        val cluster = clusters[session.id]
        val targets = if (cluster == null) listOf(session) else clusters.filterValues { it == cluster }.keys.mapNotNull(sessions::get)
        targets.forEach { it.runAction(action) }
    }

    private fun comparableSplitSessions(session: LocalTerminalSession, requireShell: Boolean = false): List<LocalTerminalSession>? {
        val tab = tabFor(session.id) ?: return null
        val ids = sessionIds(tab.layout)
        if (ids.size !in 2..4) return null
        val members = ids.mapNotNull(sessions::get)
        return members.takeIf { it.size == ids.size && (!requireShell || it.all { member -> member.launchSpec.fileTransfer == null && member.launchSpec.database == null }) }
    }

    private fun requestClusterFileCompare(session: LocalTerminalSession) {
        val members = comparableSplitSessions(session, requireShell = true) ?: return
        addClusterFileCompareTab(members, ClusterCompareSource.FILES)
    }

    private fun addClusterFileCompareTab(sessions: List<LocalTerminalSession>, source: ClusterCompareSource) {
        val number = nextClusterFileCompareTabNumber++
        clusterFileCompareTabs += ClusterFileCompareTab("compare-$number", "Compare $number", ClusterFileCompareRequest(sessions, source))
    }

    fun clusterFileCompareTab(id: String?): ClusterFileCompareTab? = clusterFileCompareTabs.firstOrNull { it.id == id }

    fun dismissClusterFileCompare(id: String) {
        clusterFileCompareTabs.removeAll { it.id == id }
    }

    fun compareClusterRemoteFile(tab: ClusterFileCompareTab) {
        val path = tab.path.trim()
        if (path.isEmpty() || tab.loading) return
        tab.loading = true
        fileTransferScope.launch {
            val contents = tab.request.sessions.map { member -> async {
                runCatching { readSessionTextFile(member, path) }
                    .fold({ ClusterFileCompareContent(member, text = it) }, { ClusterFileCompareContent(member, error = it.message ?: "Could not read file.") })
            } }.awaitAll()
            SwingUtilities.invokeLater {
                if (tab in clusterFileCompareTabs) {
                    tab.loading = false
                    tab.result = ClusterFileCompareResult(path, contents)
                    val successful = contents.indices.filter { contents[it].text != null }
                    tab.referenceIndex = successful.firstOrNull() ?: 0
                    tab.targetIndex = successful.firstOrNull { it != tab.referenceIndex } ?: tab.referenceIndex
                }
            }
        }
    }

    fun requestClusterScreenBufferCompare(session: LocalTerminalSession): String {
        val members = requireNotNull(comparableSplitSessions(session)) { "Compare needs two to four terminals in the same split tab." }
        val number = nextClusterFileCompareTabNumber++
        val tab = ClusterFileCompareTab("compare-$number", "Compare $number", ClusterFileCompareRequest(members, ClusterCompareSource.SCREEN_BUFFER))
        clusterFileCompareTabs += tab
        tab.loading = true
        fileTransferScope.launch {
            val contents = members.map { member -> async {
                runCatching { member.readText(SCREEN_BUFFER_COMPARE_LINES).takeLast(SCREEN_BUFFER_COMPARE_MAX_CHARS) }
                    .fold({ ClusterFileCompareContent(member, text = it) }, { ClusterFileCompareContent(member, error = it.message ?: "Could not read terminal buffer.") })
            } }.awaitAll()
            SwingUtilities.invokeLater {
                if (tab in clusterFileCompareTabs) {
                    tab.loading = false
                    tab.result = ClusterFileCompareResult("Screen / buffer (last $SCREEN_BUFFER_COMPARE_LINES lines)", contents)
                    tab.referenceIndex = 0
                    tab.targetIndex = 1
                }
            }
        }
        return tab.id
    }
    fun activate(tab: TerminalTab, sessionId: String? = firstSession(tab.layout)) {
        activeTabId = tab.id
        activeSessionId = sessionId
        sessionId?.let { sessions[it]?.focus() }
    }

    fun splitWithTab(targetTabId: String, otherTabId: String, direction: SplitDirection) {
        if (targetTabId == otherTabId) return
        val targetIndex = tabs.indexOfFirst { it.id == targetTabId }
        val other = tabs.firstOrNull { it.id == otherTabId } ?: return
        if (targetIndex < 0) return
        val target = tabs[targetIndex]
        if (layoutHasAi(target.layout) || layoutHasAi(other.layout)) return
        tabs[targetIndex] = target.copy(layout = TerminalLayout.Split(direction, target.layout, other.layout), poppedOut = false)
        tabs.removeAll { it.id == otherTabId }
        activeTabId = target.id
        activeSessionId = firstSession(other.layout)
    }

    fun splitPaneWithTab(targetSessionId: String, otherTabId: String, direction: SplitDirection) {
        if (hasAi(targetSessionId)) return
        val targetIndex = tabs.indexOfFirst { contains(it.layout, targetSessionId) }
        val other = tabs.firstOrNull { it.id == otherTabId } ?: return
        if (targetIndex < 0 || tabs[targetIndex].id == otherTabId || layoutHasAi(other.layout)) return
        val target = tabs[targetIndex]
        tabs[targetIndex] = target.copy(layout = replace(target.layout, targetSessionId) {
            TerminalLayout.Split(direction, it, other.layout)
        }, poppedOut = false)
        tabs.removeAll { it.id == otherTabId }
        activeTabId = target.id
        activeSessionId = firstSession(other.layout)
    }

    fun unsplit(sessionId: String) {
        val index = tabs.indexOfFirst { contains(it.layout, sessionId) }
        if (index < 0 || tabs[index].layout is TerminalLayout.Pane) return
        val source = tabs[index]
        val remaining = remove(source.layout, sessionId) ?: return
        tabs[index] = source.copy(layout = remaining, poppedOut = false).withClusterTitleRestored()
        val newTab = TerminalTab(UUID.randomUUID().toString(), sessions[sessionId]?.title ?: "Terminal", TerminalLayout.Pane(sessionId))
        tabs.add(index + 1, newTab)
        activate(newTab, sessionId)
    }

    fun splitAllTabs(targetTabId: String) {
        val targetIndex = tabs.indexOfFirst { it.id == targetTabId }
        val openTabs = tabs.toList()
        if (targetIndex < 0 || openTabs.size < 2 || openTabs.any { layoutHasAi(it.layout) }) return
        val target = tabs[targetIndex]
        val layouts = listOf(target.layout) + openTabs.filter { it.id != target.id }.map(TerminalTab::layout)
        val merged = target.copy(layout = balancedTabLayout(layouts), poppedOut = false)
        tabs[targetIndex] = merged
        tabs.removeAll { it.id != target.id }
        activate(merged)
    }

    fun unsplitTab(tabId: String) {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0 || tabs[index].layout is TerminalLayout.Pane) return
        val source = tabs[index]
        val splitTabs = sessionIds(source.layout).mapIndexed { position, sessionId ->
            if (position == 0) source.copy(layout = TerminalLayout.Pane(sessionId), poppedOut = false).withClusterTitleRestored()
            else TerminalTab(UUID.randomUUID().toString(), sessions[sessionId]?.title ?: "Terminal", TerminalLayout.Pane(sessionId))
        }
        tabs.removeAt(index)
        tabs.addAll(index, splitTabs)
        activate(splitTabs.first())
    }

    // Terminal level: acts on the innermost split holding this terminal. Tab level: on the tab's outermost split.
    fun swapSplit(sessionId: String) = updateLayoutOf(sessionId) { updateInnermostSplit(it, sessionId, ::swapped) }
    fun toggleSplitDirection(sessionId: String) = updateLayoutOf(sessionId) { updateInnermostSplit(it, sessionId, ::flipped) }
    fun swapTabSplit(tabId: String) = updateTab(tabId) { it.copy(layout = (it.layout as? TerminalLayout.Split)?.let(::swapped) ?: it.layout) }
    fun toggleTabSplitDirection(tabId: String) = updateTab(tabId) { it.copy(layout = (it.layout as? TerminalLayout.Split)?.let(::flipped) ?: it.layout) }
    private fun updateLayoutOf(sessionId: String, transform: (TerminalLayout) -> TerminalLayout) {
        val index = tabs.indexOfFirst { contains(it.layout, sessionId) }
        if (index >= 0) tabs[index] = tabs[index].copy(layout = transform(tabs[index].layout))
    }

    fun popOut(tabId: String) {
        val others = visibleTabs.filter { it.id != tabId }
        val position = visibleTabs.indexOfFirst { it.id == tabId }
        updateTab(tabId) { it.copy(poppedOut = true) }
        // The tab leaves the tab bar, so move the main window on to a neighbouring tab.
        if (activeTabId == tabId) (others.getOrNull(position) ?: others.lastOrNull())?.let(::activate)
    }
    fun focusPopout(tabId: String) { popoutFocusRequests[tabId] = (popoutFocusRequests[tabId] ?: 0) + 1 }
    fun popoutFocusRequest(tabId: String): Int = popoutFocusRequests[tabId] ?: 0
    fun reattach(tabId: String) {
        popoutFocusRequests.remove(tabId)
        updateTab(tabId) { it.copy(poppedOut = false) }
        tabs.firstOrNull { it.id == tabId }?.let(::activate)
    }
    fun requestCluster(sessionIds: List<String>, renameTab: Boolean = false) {
        pendingClusterSessionIds = sessionIds
        renameTabOnCluster = renameTab
        clusterName = ""
    }
    fun createCluster() {
        val name = clusterName.trim()
        val targetSessionIds = pendingClusterSessionIds ?: return
        if (name.isBlank() || name in clusters.values) return
        targetSessionIds.forEach { clusters[it] = name }
        if (renameTabOnCluster) {
            tabs.firstOrNull { sessionIds(it.layout).toSet() == targetSessionIds.toSet() }?.let { tab ->
                updateTab(tab.id) { it.copy(title = name, titleBeforeCluster = it.titleBeforeCluster ?: it.title) }
            }
        }
        dismissClusterDialog()
    }
    fun dismissClusterDialog() {
        pendingClusterSessionIds = null
        clusterName = ""
    }
    fun requestRenameTab(tab: TerminalTab) {
        renamingTabId = tab.id
        tabName = tab.title
    }
    fun renameTab() {
        val id = renamingTabId ?: return
        val name = tabName.trim()
        if (name.isEmpty()) return
        // A chosen name replaces a cluster's name, so leaving the cluster later does not bring back an older title.
        updateTab(id) { it.copy(title = name, titleBeforeCluster = null) }
        dismissRenameTabDialog()
    }
    fun renameTabOf(sessionId: String, name: String) {
        tabFor(sessionId)?.let { tab -> updateTab(tab.id) { it.copy(title = name, titleBeforeCluster = null) } }
    }
    fun dismissRenameTabDialog() {
        renamingTabId = null
        tabName = ""
    }
    fun joinTabToCluster(tab: TerminalTab, name: String) = sessionIds(tab.layout).forEach { clusters[it] = name }
    fun leaveClusters(tab: TerminalTab) {
        sessionIds(tab.layout).forEach(clusters::remove)
        updateTab(tab.id) { it.withClusterTitleRestored() }
    }
    private fun leaveCluster(session: LocalTerminalSession) {
        clusters.remove(session.id)
        tabFor(session.id)?.takeUnless(::tabHasCluster)?.let { tab -> updateTab(tab.id) { it.withClusterTitleRestored() } }
    }
    fun clusterNames(): List<String> = clusters.values.distinct().sorted()
    fun tabHasCluster(tab: TerminalTab) = sessionIds(tab.layout).any(clusters::containsKey)
    fun breakCluster(name: String) {
        clusters.entries.removeIf { it.value == name }
        tabs.filter { it.titleBeforeCluster != null && it.title == name }.forEach { tab -> updateTab(tab.id) { it.withClusterTitleRestored() } }
    }
    private fun TerminalTab.withClusterTitleRestored() = titleBeforeCluster?.let { copy(title = it, titleBeforeCluster = null) } ?: this

    fun requestCloseTab(tab: TerminalTab) {
        val connected = sessionIds(tab.layout).mapNotNull(sessions::get).filter { it.connected }
        if (connected.isNotEmpty()) closeTabConfirmation = tab
        else closeTab(tab.id)
    }

    fun confirmCloseSession() {
        val session = closeConfirmation ?: return
        closeConfirmation = null
        closeSession(session)
    }
    fun confirmCloseTab() { closeTabConfirmation?.let { closeTab(it.id) }; closeTabConfirmation = null }

    fun restart(session: LocalTerminalSession) = session.restart()
    fun closeDisconnected(session: LocalTerminalSession) = closeSession(session)

    private fun closeSession(session: LocalTerminalSession) {
        val tabIndex = tabs.indexOfFirst { contains(it.layout, session.id) }
        if (tabIndex < 0) return
        val tab = tabs[tabIndex]
        val remaining = remove(tab.layout, session.id)
        clusters.remove(session.id)
        session.close()
        sessions.remove(session.id)
        aiControllers.remove(session.id)?.dispose()
        if (remaining == null) tabs.removeAt(tabIndex) else {
            val updated = tab.copy(layout = remaining)
            tabs[tabIndex] = if (tabHasCluster(updated)) updated else updated.withClusterTitleRestored()
        }
        if (tab.poppedOut && remaining != null) {
            // A pane closed inside a popped-out window: the main window keeps its tab.
            activeSessionId = firstSession(remaining)
        } else {
            val mainTab = activeTabId?.takeIf { id -> id != tab.id && tabs.any { it.id == id && !it.poppedOut } }
            activeTabId = mainTab ?: nearestVisibleTab(tabIndex)?.id
            activeSessionId = activeTabId?.let { id -> tabs.firstOrNull { it.id == id }?.layout?.let(::firstSession) }
        }
        focusActiveSession()
    }

    private fun closeTab(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        val wasActive = activeTabId == tabId
        sessionIds(tab.layout).forEach(clusters::remove)
        sessionIds(tab.layout).forEach { aiControllers.remove(it)?.dispose() }
        sessionIds(tab.layout).mapNotNull(sessions::remove).forEach(AutoCloseable::close)
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        if (wasActive) activeTabId = nearestVisibleTab(index)?.id
        activeSessionId = activeTabId?.let { id -> tabs.firstOrNull { it.id == id }?.layout?.let(::firstSession) }
        focusActiveSession()
    }

    // The tab-bar tab closest to a list position, skipping popped-out tabs (they have their own window).
    private fun nearestVisibleTab(index: Int): TerminalTab? =
        tabs.withIndex().filter { !it.value.poppedOut }.minByOrNull { kotlin.math.abs(it.index - index) }?.value

    private fun focusActiveSession() = SwingUtilities.invokeLater {
        activeSessionId?.let { sessions[it]?.focus() }
    }

    override fun focused(session: LocalTerminalSession) {
        activeSessionId = session.id
        // Focusing a popped-out window must not change which tab the main window shows.
        tabFor(session.id)?.takeUnless { it.poppedOut }?.let { activeTabId = it.id }
    }
    override fun close(session: LocalTerminalSession, confirm: Boolean) { if (confirm && session.connected) closeConfirmation = session else closeSession(session) }
    override fun failed(session: LocalTerminalSession, message: String) { errorMessage = message }
    override fun disconnectPromptInput(session: LocalTerminalSession, keyCode: Int): Boolean {
        if (!session.waitingForDecision) return false
        return when (keyCode) {
            KeyEvent.VK_ENTER -> { restart(session); true }
            KeyEvent.VK_ESCAPE -> { closeDisconnected(session); true }
            else -> false
        }
    }
    override fun input(session: LocalTerminalSession, data: String) {
        val cluster = clusters[session.id] ?: return
        clusters.filterValues { it == cluster }.keys.filter { it != session.id }
            .mapNotNull(sessions::get).forEach { it.send(data) }
    }

    override fun openContextMenu(session: LocalTerminalSession, menu: JPopupMenu) {
        menu.item("Copy") { session.performAction("Copy") }
        menu.item("Paste") { session.performAction("Paste") }
        menu.item("Search") { session.performAction("Find") }
        if (!hasAi(session.id)) {
            menu.addSeparator()
            val protocol = session.launchSpec.protocol
            if (protocol == "ssh") {
                menu.item("Open as SFTP") { onOpenAsSftp(session) }
                menu.add(JMenu("Transfers").apply {
                    add(JMenuItem("Upload file...").apply { addActionListener { transfers.uploadFile(session) } })
                    add(JMenuItem("Download file...").apply { addActionListener { transfers.downloadFile(session) } })
                    add(JMenuItem("Transfers...").apply { addActionListener { transfers.showTransfers() } })
                })
            }
            comparableSplitSessions(session)?.let {
                menu.add(JMenu("Compare").apply {
                    add(JMenuItem("Compare files...").apply {
                        isEnabled = comparableSplitSessions(session, requireShell = true) != null
                        addActionListener { requestClusterFileCompare(session) }
                    })
                    add(JMenuItem("Compare screen / buffer").apply { addActionListener { requestClusterScreenBufferCompare(session) } })
                })
            }
            if (protocol != "sftp" && protocol != "ftp") menu.add(actionsMenu(session))
            menu.add(splitMenu("Split horizontally", session, SplitDirection.HORIZONTAL))
            menu.add(splitMenu("Split vertically", session, SplitDirection.VERTICAL))
            if (tabFor(session.id)?.layout !is TerminalLayout.Pane) {
                menu.item("Unsplit") { unsplit(session.id) }
                menu.item("Swap split panels") { swapSplit(session.id) }
                menu.item("Switch split direction") { toggleSplitDirection(session.id) }
            }
            menu.add(clusterMenu(session))
            val tab = tabFor(session.id)
            menu.item(if (tab?.poppedOut == true) "Focus popout window" else "Pop out tab") { tab?.let { if (it.poppedOut) focusPopout(it.id) else popOut(it.id) } }
            if (tab?.poppedOut == true) menu.item("Reattach tab") { reattach(tab.id) }
        }
        menu.addSeparator()
        menu.item("Clear terminal") { session.performAction("Clear Buffer") }
        menu.item("Reset terminal") { session.reset() }
        menu.item("Clear disconnected", enabled = hasDisconnected()) { clearDisconnected() }
        menu.item("Exit", danger = true) { close(session, true) }
        menu.useHeavyweightPopups()
    }

    private fun actionsMenu(session: LocalTerminalSession): JMenu = JMenu("Actions").apply {
        val actions = session.launchSpec.actions.mapNotNull { it.toContextMenuAction(session.launchSpec.protocol == "mysql") }
        if (actions.isEmpty()) {
            add(JMenuItem("No actions configured").apply { isEnabled = false })
            return@apply
        }
        fun menuLabel(action: DesktopAction) = if (action.sql) action.name else "${action.name} (${if (action.execution == "local") "Local" else "Remote"})"
        fun populate(target: JMenu, folder: String) {
            actions.filter { it.folder == folder }.sortedBy { it.name.lowercase() }.forEach { action ->
                target.add(JMenuItem(menuLabel(action)).apply { addActionListener { runContextMenuAction(session, action) } })
            }
            actions.mapNotNull { a ->
                if (folder.isBlank()) a.folder.substringBefore('/').takeIf(String::isNotBlank)
                else if (a.folder.startsWith("$folder/")) a.folder.removePrefix("$folder/").substringBefore('/').let { "$folder/$it" }
                else null
            }.distinct().sortedBy { it.lowercase() }.forEach { childPath ->
                val childMenu = JMenu(childPath.substringAfterLast('/'))
                populate(childMenu, childPath)
                target.add(childMenu)
            }
        }
        populate(this, "")
    }

    internal fun tabContextMenu(tab: TerminalTab) = JPopupMenu().apply {
        item("Rename tab...") { requestRenameTab(tab) }
        val tabHasAi = sessionIds(tab.layout).any(::hasAi)
        if (!tabHasAi) {
            val splittableOthers = tabs.filter { it.id != tab.id && sessionIds(it.layout).none(::hasAi) }
            add(tabSplitMenu("Split horizontally", tab, splittableOthers, SplitDirection.HORIZONTAL))
            add(tabSplitMenu("Split vertically", tab, splittableOthers, SplitDirection.VERTICAL))
            if (tab.layout is TerminalLayout.Split) {
                item("Swap split panels") { swapTabSplit(tab.id) }
                item("Switch split direction") { toggleTabSplitDirection(tab.id) }
                item("Unsplit terminals into tabs") { unsplitTab(tab.id) }
            }
            item("Split all tabs", enabled = tabs.size > 1 && tabs.none { layoutHasAi(it.layout) }) { splitAllTabs(tab.id) }
        }
        add(tabClusterMenu(tab))
        item(if (tab.poppedOut) "Focus popout window" else "Pop out tab") { if (tab.poppedOut) focusPopout(tab.id) else popOut(tab.id) }
        if (tab.poppedOut) item("Reattach tab") { reattach(tab.id) }
        addSeparator()
        item("Clear disconnected", enabled = hasDisconnected()) { clearDisconnected() }
        item("Close tab", danger = true) { requestCloseTab(tab) }
    }.also { it.useHeavyweightPopups() }

    private fun tabSplitMenu(label: String, tab: TerminalTab, others: List<TerminalTab>, direction: SplitDirection) = JMenu(label).apply {
        if (others.isEmpty()) add(javax.swing.JMenuItem("No other tabs").apply { isEnabled = false })
        others.forEach { other -> add(javax.swing.JMenuItem(other.title).apply {
            addActionListener { splitWithTab(tab.id, other.id, direction) }
        }) }
    }

    private fun tabClusterMenu(tab: TerminalTab) = JMenu("Cluster").apply {
        val names = clusterNames()
        add(javax.swing.JMenuItem("Create cluster from tab").apply { addActionListener { requestCluster(sessionIds(tab.layout), renameTab = true) } })
        names.forEach { name -> add(javax.swing.JMenuItem("Join tab to \"$name\"").apply { addActionListener { joinTabToCluster(tab, name) } }) }
        if (tabHasCluster(tab)) add(javax.swing.JMenuItem("Tab leaves cluster").apply { addActionListener { leaveClusters(tab) } })
        if (names.isNotEmpty()) addSeparator()
        names.forEach { name -> add(javax.swing.JMenuItem("Break cluster \"$name\"").apply { addActionListener { breakCluster(name) } }) }
    }

    fun showTabContextMenu(tab: TerminalTab, window: java.awt.Window) {
        val screenPoint = MouseInfo.getPointerInfo()?.location ?: return
        SwingUtilities.invokeLater {
            val position = Point(screenPoint)
            SwingUtilities.convertPointFromScreen(position, window)
            tabContextMenu(tab).show(window, position.x, position.y)
        }
    }

    private fun splitMenu(label: String, session: LocalTerminalSession, direction: SplitDirection) = JMenu(label).apply {
        add(javax.swing.JMenuItem("Same connection").apply {
            addActionListener { splitNewTerminal(session.id, direction) }
        })
        val others = tabs.filter { !contains(it.layout, session.id) }
        others.forEach { other -> add(javax.swing.JMenuItem(other.title).apply {
            addActionListener { splitPaneWithTab(session.id, other.id, direction) }
        }) }
    }

    private fun clusterMenu(session: LocalTerminalSession) = JMenu("Cluster").apply {
        val tab = tabFor(session.id)
        val names = clusters.values.distinct().sorted()
        if (clusters[session.id] == null) {
            add(javax.swing.JMenuItem("Create cluster from terminal").apply { addActionListener { requestCluster(listOf(session.id)) } })
            if (tab != null && sessionIds(tab.layout).size > 1) add(javax.swing.JMenuItem("Create cluster from tab").apply {
                addActionListener { requestCluster(sessionIds(tab.layout), renameTab = true) }
            })
            names.forEach { name ->
                add(javax.swing.JMenuItem("Join terminal to \"$name\"").apply { addActionListener { clusters[session.id] = name } })
                if (tab != null && sessionIds(tab.layout).size > 1) add(javax.swing.JMenuItem("Join tab to \"$name\"").apply {
                    addActionListener { joinTabToCluster(tab, name) }
                })
            }
        } else {
            add(javax.swing.JMenuItem("Terminal leaves cluster").apply { addActionListener { leaveCluster(session) } })
            if (tab != null && sessionIds(tab.layout).any(clusters::containsKey)) add(javax.swing.JMenuItem("Tab leaves cluster").apply {
                addActionListener { leaveClusters(tab) }
            })
        }
        if (names.isNotEmpty()) addSeparator()
        names.forEach { name -> add(javax.swing.JMenuItem("Break cluster \"$name\"").apply {
            addActionListener { breakCluster(name) }
        }) }
    }

    private fun tabFor(sessionId: String) = tabs.firstOrNull { contains(it.layout, sessionId) }
    private fun updateTab(id: String, transform: (TerminalTab) -> TerminalTab) { tabs.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { tabs[it] = transform(tabs[it]) } }
    override fun close() { fileTransferScope.cancel(); sessions.values.forEach(AutoCloseable::close); sessions.clear(); tabs.clear(); aiControllers.values.forEach(AiChatController::dispose); aiControllers.clear() }
}

internal fun JPopupMenu.useHeavyweightPopups() {
    isLightWeightPopupEnabled = false
    components.filterIsInstance<JMenu>().forEach { it.popupMenu.useHeavyweightPopups() }
}

// Fills in {name}, {host}... through the shared expander; secret placeholders are left for the launch to resolve.
internal fun expandActionVariables(command: String, variables: Map<String, String>): String =
    expandCommandVariables(listOf(command), variables) { field, slug -> "{$field $slug}" }.single()

@Composable
internal fun TerminalWorkspace(state: TerminalWorkspaceState, accentColor: Color, window: java.awt.Window,
    windowScope: WindowScope, tabStartInset: Dp, tabEndInset: Dp, toggleMaximized: () -> Unit,
    headerSpansWindow: Boolean, windowDragEnabled: Boolean,
    modifier: Modifier = Modifier) {
    Column(modifier.background(DesktopTheme.colorScheme.background)) {
        if (headerSpansWindow) Spacer(Modifier.height(DesktopDimensions.TitleBarHeight))
        else TerminalTabStrip(state, accentColor, window, windowScope, tabStartInset, tabEndInset, toggleMaximized, windowDragEnabled)
        val active = state.tabs.firstOrNull { it.id == state.activeTabId && !it.poppedOut }
        if (active == null) {
            LaunchedEffect(state.activeTabId) { state.visibleTabs.firstOrNull()?.let(state::activate) }
            Spacer(Modifier.weight(1f))
        } else {
            TerminalLayoutView(active.layout, state, Modifier.weight(1f).automationTarget("terminal"))
            LaunchedEffect(active.id, state.activeSessionId) { state.activeSessionId?.let(state::session)?.focus() }
        }
    }
}

// The windows that belong to the workspace -- popped-out tabs and the close/cluster prompts -- kept separate from
// the tab content so they stay alive when the main window shows its empty state (e.g. every tab is popped out).
@Composable
internal fun TerminalWorkspaceSupplementaryWindows(state: TerminalWorkspaceState) {
    state.tabs.filter { it.poppedOut }.forEach { tab ->
        key(tab.id) {
            Window(
                onCloseRequest = { state.reattach(tab.id) },
                title = "KaiTerm - ${tab.title}",
                icon = appIconPainter()
            ) {
                val popoutWindow = this.window
                val focusRequest = state.popoutFocusRequest(tab.id)
                LaunchedEffect(focusRequest) { if (focusRequest > 0) { popoutWindow.toFront(); popoutWindow.requestFocus() } }
                TerminalLayoutView(tab.layout, state, Modifier.fillMaxSize().background(DesktopTheme.colorScheme.background))
            }
        }
    }
    state.closeConfirmation?.let { session ->
        TerminalPromptWindow(
            title = "Close terminal?",
            message = "Close \"${session.title}\"? This will end the open terminal session.",
            confirmLabel = "Close",
            onConfirm = state::confirmCloseSession,
            onDismiss = { state.closeConfirmation = null }
        )
    }
    state.closeTabConfirmation?.let { tab ->
        val count = sessionIds(tab.layout).mapNotNull(state::session).count { it.connected }
        TerminalPromptWindow(
            title = "Close tab?",
            message = "This will end $count open terminal session${if (count == 1) "" else "s"}.",
            confirmLabel = "Close",
            onConfirm = state::confirmCloseTab,
            onDismiss = { state.closeTabConfirmation = null }
        )
    }
    state.errorMessage?.let { message ->
        TerminalPromptWindow(
            title = "Connection failed",
            message = message,
            confirmLabel = "OK",
            onConfirm = { state.errorMessage = null },
            onDismiss = { state.errorMessage = null },
            showDismiss = false
        )
    }
    state.transfers.fileTransferMessage?.let { message ->
        TerminalPromptWindow(
            title = "File transfer",
            message = message,
            confirmLabel = "OK",
            onConfirm = { state.transfers.fileTransferMessage = null },
            onDismiss = { state.transfers.fileTransferMessage = null },
            showDismiss = false
        )
    }
    state.transfers.remoteDownloadBrowser?.let { browser ->
        PopupWindow(onDismiss = { state.transfers.remoteDownloadBrowser = null }, width = 520.dp, height = 460.dp) {
            Text("Download remote file", style = DesktopTheme.typography.titleLarge)
            Text(browser.directory, maxLines = 1, overflow = TextOverflow.Ellipsis, color = DesktopTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                TextButton(onClick = { state.transfers.browseRemoteDownloadDirectory(remoteParent(browser.directory)) }, enabled = !browser.loading && browser.directory != ".") { Text("Up") }
                TextButton(onClick = { state.transfers.browseRemoteDownloadDirectory(browser.directory) }, enabled = !browser.loading) { Text("Refresh") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { state.transfers.remoteDownloadBrowser = null }) { Text("Cancel") }
            }
            when {
                browser.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Loading remote files...") }
                browser.error != null -> Text("Could not list remote files: ${browser.error}", color = DesktopTheme.colorScheme.error)
                else -> LazyColumn(Modifier.fillMaxSize().border(1.dp, DesktopTheme.colorScheme.outline, RoundedCornerShape(4.dp))) {
                    items(browser.entries.size) { index ->
                        val entry = browser.entries[index]
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                val path = remoteChild(browser.directory, entry.name)
                                if (entry.directory) state.transfers.browseRemoteDownloadDirectory(path) else state.transfers.selectRemoteDownload(path)
                            }.padding(horizontal = DesktopDimensions.SpacingMd, vertical = DesktopDimensions.SpacingSm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(if (entry.directory) "Folder" else "File", modifier = Modifier.width(58.dp), color = DesktopTheme.colorScheme.onSurfaceVariant)
                            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TerminalWorkspaceWindows(state: TerminalWorkspaceState) {
    if (state.transfers.transferManagerOpen) {
        PopupWindow(onDismiss = { state.transfers.transferManagerOpen = false }, width = 560.dp, height = 360.dp) {
            Text("Transfers", style = DesktopTheme.typography.titleLarge)
            if (state.transfers.runningFileTransfers.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text("No transfers are running.") }
            } else LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                items(state.transfers.runningFileTransfers.size) { index ->
                    val transfer = state.transfers.runningFileTransfers[index]
                    Row(Modifier.fillMaxWidth().padding(vertical = DesktopDimensions.SpacingSm), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (transfer.direction == SessionFileTransferDirection.DOWNLOAD) "Downloading" else "Uploading", style = DesktopTheme.typography.titleSmall)
                            Text("${transfer.source}  to  ${transfer.destination}", maxLines = 1, overflow = TextOverflow.Ellipsis, color = DesktopTheme.colorScheme.onSurfaceVariant)
                            Text(transfer.session.title, style = DesktopTheme.typography.titleSmall, color = DesktopTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { state.transfers.interruptFileTransfer(transfer) }) { Text("Interrupt") }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { TextButton(onClick = { state.transfers.transferManagerOpen = false }) { Text("Close") } }
        }
    }
    state.renamingTabId?.let {
        PopupWindow(state::dismissRenameTabDialog, 360.dp) {
            val focusRequester = remember { FocusRequester() }
            val canSubmit = state.tabName.trim().isNotEmpty()
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Text("Rename Tab", style = DesktopTheme.typography.titleLarge)
            DesktopOutlinedTextField(
                value = state.tabName,
                onValueChange = { state.tabName = it },
                label = { Text("Name") },
                singleLine = true,
                fieldModifier = Modifier.focusRequester(focusRequester),
                selectAllInitially = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canSubmit) state.renameTab() })
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                TextButton(onClick = state::dismissRenameTabDialog) { Text("Cancel") }
                TextButton(onClick = state::renameTab, enabled = canSubmit) { Text("Rename") }
            }
        }
    }
    if (state.pendingClusterSessionIds != null) {
        PopupWindow(state::dismissClusterDialog, 360.dp) {
            val focusRequester = remember { FocusRequester() }
            val canSubmit = state.clusterName.trim().isNotEmpty() && state.clusterName.trim() !in state.clusterNames()
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Text("New Cluster", style = DesktopTheme.typography.titleLarge)
            DesktopOutlinedTextField(
                value = state.clusterName,
                onValueChange = { state.clusterName = it },
                label = { Text("Name") },
                singleLine = true,
                fieldModifier = Modifier.focusRequester(focusRequester),
                selectAllInitially = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canSubmit) state.createCluster() })
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                TextButton(onClick = state::dismissClusterDialog) { Text("Cancel") }
                TextButton(
                    onClick = state::createCluster,
                    enabled = canSubmit
                ) { Text("Save") }
            }
        }
    }
}

@Composable
internal fun TerminalPromptWindow(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    showDismiss: Boolean = true,
    checkboxLabel: String? = null,
    checked: Boolean = false,
    onCheckedChange: (Boolean) -> Unit = {}
) {
    PopupWindow(onDismiss, 380.dp) {
        Text(title, style = DesktopTheme.typography.titleLarge)
        Text(message)
        if (checkboxLabel != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DesktopCheckbox(checked, onCheckedChange)
                Text(checkboxLabel, Modifier.padding(start = DesktopDimensions.SpacingSm))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
            if (showDismiss) TextButton(onClick = onDismiss) { Text("Cancel") }
            TextButton(onClick = onConfirm) { Text(confirmLabel) }
        }
    }
}

private val TabWidth = 132.dp
private val TabSpacing = 6.dp
private val TabDragWidth = 24.dp
private val TabScrollButtonsWidth = 56.dp

/**
 * A tab dragged along the tab bar: it follows the pointer while the tabs it passes slide aside, and the order changes only on
 * release. Moving tabs mid-drag would shift the dragged tab under the pointer and the list's scroll anchor with it.
 */
private class TabReorder(private val state: TerminalWorkspaceState, private val listState: LazyListState) {
    var slot = 1f
    private var tabId by mutableStateOf<String?>(null)
    private var distance by mutableFloatStateOf(0f)
    private var settlingId by mutableStateOf<String?>(null)
    private val settle = Animatable(0f)
    val dragging get() = tabId != null
    private val from get() = state.visibleTabs.indexOfFirst { it.id == tabId }
    private val target get() = from.let { if (it < 0) -1 else (it + (distance / slot).roundToInt()).coerceIn(0, state.visibleTabs.lastIndex) }

    fun isLifted(id: String) = id == tabId || id == settlingId

    /** The lifted tab's offset from its slot, or null for any other tab. */
    fun offset(id: String): Float? = when (id) { tabId -> distance; settlingId -> settle.value; else -> null }

    /** How far the tab at [index] slides aside to make room for the dragged tab. */
    fun shift(index: Int): Float {
        val from = from
        val target = target
        return when {
            from < 0 || index == from -> 0f
            index in (from + 1)..target -> -slot
            index in target until from -> slot
            else -> 0f
        }
    }

    fun start(id: String) { tabId = id; distance = 0f }

    fun drag(delta: Float) {
        val from = from.takeIf { it >= 0 } ?: return
        distance = (distance + delta).coerceIn(-from * slot, (state.visibleTabs.lastIndex - from) * slot)
    }

    suspend fun stop() {
        val id = tabId ?: return
        val moves = target - from
        val remaining = distance - moves * slot
        // Keep the scroll position: the list would otherwise follow its first visible tab if that one moved.
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        repeat(kotlin.math.abs(moves)) { state.moveTab(id, moves) }
        if (moves != 0) listState.requestScrollToItem(firstIndex, firstOffset)
        tabId = null
        distance = 0f
        settlingId = id
        settle.snapTo(remaining)
        settle.animateTo(0f, spring())
        if (settlingId == id) settlingId = null
    }
}

internal data class TabStripSizing(val tabViewportWidth: Dp, val showScrollButtons: Boolean)

internal fun tabStripSizing(availableWidth: Dp, tabCount: Int): TabStripSizing {
    val tabsWidth = TabWidth * tabCount + TabSpacing * (tabCount - 1).coerceAtLeast(0)
    val showScrollButtons = tabsWidth > availableWidth - TabDragWidth
    val scrollButtonsWidth = if (showScrollButtons) TabScrollButtonsWidth else 0.dp
    return TabStripSizing(
        tabViewportWidth = tabsWidth.coerceAtMost((availableWidth - TabDragWidth - scrollButtonsWidth).coerceAtLeast(0.dp)),
        showScrollButtons = showScrollButtons
    )
}

internal fun activeTabNeedsScroll(index: Int, visibleIndices: List<Int>): Boolean =
    index >= 0 && index !in visibleIndices

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun TerminalTabStrip(state: TerminalWorkspaceState, accentColor: Color, window: java.awt.Window,
    windowScope: WindowScope, tabStartInset: Dp, tabEndInset: Dp, toggleMaximized: () -> Unit,
    windowDragEnabled: Boolean = true,
    fixedTabs: List<FixedWorkspaceTab> = emptyList(), activeFixedTabId: String? = null,
    onFixedTabSelected: (FixedWorkspaceTab) -> Unit = {}, onFixedTabClosed: (FixedWorkspaceTab) -> Unit = {},
    onTerminalTabSelected: () -> Unit = {}, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    val visibleTabs = state.visibleTabs
    val slot = with(androidx.compose.ui.platform.LocalDensity.current) { (TabWidth + TabSpacing).toPx() }
    val reorder = remember(state, listState) { TabReorder(state, listState) }.also { it.slot = slot }
    LaunchedEffect(state.activeTabId, visibleTabs.size) {
        val index = visibleTabs.indexOfFirst { it.id == state.activeTabId }
        if (index < 0) return@LaunchedEffect
        val visibleIndices = snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }
            .first { it.isNotEmpty() }
        if (activeTabNeedsScroll(index, visibleIndices)) listState.animateScrollToItem(index)
    }
    BoxWithConstraints(modifier.fillMaxWidth().height(DesktopDimensions.TitleBarHeight)) {
        val fixedWidth = (TabWidth + TabSpacing) * fixedTabs.size
        val sizing = tabStripSizing((maxWidth - tabStartInset - tabEndInset - fixedWidth).coerceAtLeast(0.dp), visibleTabs.size)
        if (windowDragEnabled) windowScope.WindowDragArea(Modifier.matchParentSize().combinedClickable(interactionSource = null, indication = null, onDoubleClick = toggleMaximized, onClick = {}))
        Row(
            Modifier.fillMaxSize().padding(start = tabStartInset, end = tabEndInset),
            verticalAlignment = Alignment.CenterVertically
        ) {
            fixedTabs.forEach { tab ->
                FixedWorkspaceTabButton(tab, tab.id == activeFixedTabId, accentColor, onFixedTabSelected, onFixedTabClosed)
                Spacer(Modifier.width(TabSpacing))
            }
            LazyRow(Modifier.width(sizing.tabViewportWidth).fillMaxHeight(), state = listState, horizontalArrangement = Arrangement.spacedBy(TabSpacing), verticalAlignment = Alignment.CenterVertically) {
                itemsIndexed(visibleTabs, key = { _, tab -> tab.id }) { index, tab -> TerminalTabButton(tab, index, reorder, state, accentColor, window, activeFixedTabId == null, onTerminalTabSelected) }
            }
            if (windowDragEnabled) windowScope.WindowDragArea(Modifier.weight(1f).fillMaxHeight().combinedClickable(interactionSource = null, indication = null, onDoubleClick = toggleMaximized, onClick = {}))
            else Spacer(Modifier.weight(1f).fillMaxHeight())
            if (sizing.showScrollButtons) {
                IconButton(
                    onClick = {
                        scrollScope.launch {
                            listState.animateScrollToItem((listState.firstVisibleItemIndex - 1).coerceAtLeast(0))
                        }
                    },
                    enabled = listState.canScrollBackward,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(phosphorIcon("caret-left"), "Scroll tabs left", Modifier.size(18.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = {
                        scrollScope.launch {
                            listState.animateScrollToItem((listState.firstVisibleItemIndex + 1).coerceAtMost(visibleTabs.lastIndex))
                        }
                    },
                    enabled = listState.canScrollForward,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(phosphorIcon("caret-right"), "Scroll tabs right", Modifier.size(18.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun TerminalTabButton(tab: TerminalTab, index: Int, reorder: TabReorder, state: TerminalWorkspaceState, accentColor: Color, window: java.awt.Window, terminalTabsActive: Boolean, onSelected: () -> Unit) {
    val active = terminalTabsActive && tab.id == state.activeTabId
    val shape = DesktopShapes.Medium
    val dragShadow = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    val lifted = reorder.isLifted(tab.id)
    val shift by animateFloatAsState(reorder.shift(index))
    val dragScope = rememberCoroutineScope()
    val currentTab by rememberUpdatedState(tab)
    // Pulling a tab this far above or below the tab bar pops it out into its own window.
    val popOutDistance = with(androidx.compose.ui.platform.LocalDensity.current) { 40.dp.toPx() }
    Tab(selected = active, onClick = { onSelected(); if (tab.poppedOut) state.focusPopout(tab.id) else state.activate(tab) },
        modifier = Modifier.zIndex(if (lifted) 1f else 0f)
        .graphicsLayer {
            translationX = reorder.offset(tab.id) ?: if (reorder.dragging) shift else 0f
            if (lifted) { shadowElevation = dragShadow; this.shape = shape }
        }
        .width(TabWidth).height(30.dp)
        .clip(shape)
        .background(if (active || lifted) DesktopTheme.colorScheme.surfaceVariant else Color.Transparent)
        .then(if (active) Modifier.border(1.dp, DesktopTheme.colorScheme.outline, shape) else Modifier)
        // One gesture for both directions: separate horizontal and vertical draggables made the vertical one take over (and
        // cancel the reorder) whenever the pointer drifted vertically mid-drag.
        .pointerInput(tab.id, reorder) {
            var verticalDrag = 0f
            fun finish() {
                dragScope.launch { reorder.stop() }
                if (kotlin.math.abs(verticalDrag) >= popOutDistance && !currentTab.poppedOut) state.popOut(currentTab.id)
            }
            detectDragGestures(
                onDragStart = { verticalDrag = 0f; reorder.start(currentTab.id) },
                onDragEnd = ::finish,
                onDragCancel = ::finish
            ) { change, amount ->
                change.consume()
                reorder.drag(amount.x)
                verticalDrag += amount.y
            }
        }
        .onPointerEvent(PointerEventType.Press) { event -> if (event.buttons.isSecondaryPressed) state.showTabContextMenu(tab, window) }
    ) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
        Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(18.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(8.dp).background(if (state.tabConnected(tab)) StatusGreen else DesktopTheme.colorScheme.error, RoundedCornerShape(50)))
            }
            if (tab.poppedOut) Icon(phosphorIcon("arrow-square-out"), null, Modifier.size(13.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
            Text(tab.title, Modifier.weight(1f).padding(horizontal = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                fontSize = 12.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) DesktopTheme.colorScheme.onSurface else DesktopTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = { state.requestCloseTab(tab) }, Modifier.size(20.dp)) {
                Icon(phosphorIcon("x"), "Close tab", Modifier.size(14.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (active) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 38.dp).height(3.dp).background(accentColor, RoundedCornerShape(topStart = 50.dp, topEnd = 50.dp)))
      }
    }
}

@Composable
private fun FixedWorkspaceTabButton(
    tab: FixedWorkspaceTab,
    active: Boolean,
    accentColor: Color,
    onSelected: (FixedWorkspaceTab) -> Unit,
    onClosed: (FixedWorkspaceTab) -> Unit
) {
    val shape = DesktopShapes.Medium
    Tab(selected = active, onClick = { onSelected(tab) }, modifier = Modifier.width(TabWidth).height(30.dp)
        .clip(shape).background(if (active) DesktopTheme.colorScheme.surfaceVariant else Color.Transparent)
        .then(if (active) Modifier.border(1.dp, DesktopTheme.colorScheme.outline, shape) else Modifier)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
            Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tab.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    fontSize = 12.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (active) DesktopTheme.colorScheme.onSurface else DesktopTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = { onClosed(tab) }, Modifier.size(20.dp)) {
                    Icon(phosphorIcon("x"), "Close ${tab.title}", Modifier.size(14.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (active) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp).height(3.dp).background(accentColor, RoundedCornerShape(topStart = 50.dp, topEnd = 50.dp)))
        }
    }
}

@Composable
@OptIn(ExperimentalSplitPaneApi::class)
private fun TerminalLayoutView(layout: TerminalLayout, state: TerminalWorkspaceState, modifier: Modifier = Modifier) {
    when (layout) {
        is TerminalLayout.Pane -> state.session(layout.sessionId)?.let { session ->
            key(session.id) {
                val ai = state.aiControllers[session.id]
                if (ai == null) LocalTerminal(session, modifier.fillMaxSize())
                else Row(modifier.fillMaxSize()) {
                    LocalTerminal(session, Modifier.weight(1f).fillMaxHeight())
                    AiChatPanel(ai, modifier = Modifier.fillMaxHeight())
                }
            }
        }
        is TerminalLayout.Split -> {
            key(layout) {
                val splitState = rememberSplitPaneState(layout.initialRatio)
                if (layout.direction == SplitDirection.HORIZONTAL) HorizontalSplitPane(splitPaneState = splitState, modifier = modifier) {
                    first(100.dp) { TerminalLayoutView(layout.first, state, Modifier.fillMaxSize()) }
                    second(100.dp) { TerminalLayoutView(layout.second, state, Modifier.fillMaxSize()) }
                    splitter {
                        visiblePart { Box(Modifier.width(6.dp).fillMaxHeight().background(DesktopTheme.colorScheme.outlineVariant)) }
                        handle {
                            Box(Modifier.markAsHandle().width(12.dp).fillMaxHeight()
                                .pointerHoverIcon(PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR))))
                        }
                    }
                } else VerticalSplitPane(splitPaneState = splitState, modifier = modifier) {
                    first(100.dp) { TerminalLayoutView(layout.first, state, Modifier.fillMaxSize()) }
                    second(100.dp) { TerminalLayoutView(layout.second, state, Modifier.fillMaxSize()) }
                    splitter {
                        visiblePart { Box(Modifier.height(6.dp).fillMaxWidth().background(DesktopTheme.colorScheme.outlineVariant)) }
                        handle {
                            Box(Modifier.markAsHandle().height(12.dp).fillMaxWidth()
                                .pointerHoverIcon(PointerIcon(Cursor(Cursor.N_RESIZE_CURSOR))))
                        }
                    }
                }
            }
        }
    }
}

internal fun JsonObject.toContextMenuAction(sql: Boolean): DesktopAction? {
    val name = this["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val entries = actionCommands().filter { it.command.isNotBlank() }
    val showInContextMenu = this["show_in_context_menu"]?.jsonPrimitive?.booleanOrNull ?: false
    if (name.isBlank() || entries.isEmpty() || !showInContextMenu || !actionSupportedHere(this)) return null
    return DesktopAction(
        sql = sql,
        entries = entries,
        uuid = this["uuid"]?.jsonPrimitive?.contentOrNull?.ifBlank { name } ?: name,
        name = name,
        folder = (this["folder"]?.jsonPrimitive?.contentOrNull ?: "").trim('/'),
        icon = "",
        command = entries.map(dev.kaiterm.shared.actions.ActionCommand::command),
        execution = this["execution"]?.jsonPrimitive?.contentOrNull?.ifBlank { "remote" } ?: "remote"
    )
}
