package dev.kaiterm.desktop

import java.util.concurrent.CompletableFuture
import dev.kaiterm.shared.secrets.findSecretBySlug
import dev.kaiterm.shared.connection.connectionsInSelection
import dev.kaiterm.shared.connection.displayHost
import dev.kaiterm.shared.connection.matchesCluster
import dev.kaiterm.shared.connection.matchesConnection
import dev.kaiterm.shared.sync.DefaultSettings
import dev.kaiterm.shared.sync.SyncConflictException
import dev.kaiterm.shared.ai.AI_ENVIRONMENT_DISCOVERY_COMMAND
import dev.kaiterm.shared.ai.addConnectionAiMemory
import dev.kaiterm.shared.settings.staggerMillis
import dev.kaiterm.shared.actions.actionCommands
import dev.kaiterm.shared.actions.expandActionCommands
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.isShiftPressed as isPointerShiftPressed
import androidx.compose.ui.input.pointer.isCtrlPressed as isPointerCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed as isPointerMetaPressed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.Window
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.debounce
import kotlinx.serialization.json.*
import com.formdev.flatlaf.themes.FlatMacDarkLaf
import com.formdev.flatlaf.themes.FlatMacLightLaf
import com.formdev.flatlaf.FlatClientProperties
import org.jetbrains.skiko.SystemTheme
import org.jetbrains.skiko.currentSystemTheme
import org.jetbrains.compose.splitpane.ExperimentalSplitPaneApi
import org.jetbrains.compose.splitpane.HorizontalSplitPane
import org.jetbrains.compose.splitpane.rememberSplitPaneState
import java.awt.Cursor
import kotlin.math.roundToInt
import com.formdev.flatlaf.FlatDarkLaf
import com.formdev.flatlaf.FlatLightLaf
import androidx.compose.ui.res.painterResource
import java.awt.KeyboardFocusManager
import java.awt.Taskbar
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardOpenOption

internal val isMac = System.getProperty("os.name").startsWith("Mac", true)

private val borderColor: Color @Composable get() = DesktopTheme.colorScheme.outline
private val mutedTextColor: Color @Composable get() = DesktopTheme.colorScheme.onSurfaceVariant
private val WindowControlsWidth = 104.dp

internal data class WindowChromeLayout(val sidebarTopInset: Dp, val tabStartInset: Dp, val tabEndInset: Dp)

internal fun windowChromeLayout(sidebarOnRight: Boolean, controlsOnLeft: Boolean): WindowChromeLayout {
    val sidebarBelowHeader = sidebarOnRight != controlsOnLeft
    return WindowChromeLayout(
        sidebarTopInset = if (sidebarBelowHeader) DesktopDimensions.TitleBarHeight else 0.dp,
        tabStartInset = if (controlsOnLeft) WindowControlsWidth else DesktopDimensions.SpacingXs,
        tabEndInset = if (controlsOnLeft) DesktopDimensions.SpacingXs else WindowControlsWidth
    )
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun WindowScope.WindowDragArea(modifier: Modifier) {
    if (isMac) Box(modifier.onPointerEvent(PointerEventType.Press) { event ->
        if (event.buttons.isPrimaryPressed) MacWindowControls.performWindowDrag(window)
    }) else WindowDraggableArea(modifier)
}

@Composable
internal fun WindowControls(
    controlsOnLeft: Boolean,
    onMinimize: () -> Unit,
    onMaximize: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(modifier.height(DesktopDimensions.TitleBarHeight).padding(horizontal = DesktopDimensions.SpacingXs),
        verticalAlignment = Alignment.CenterVertically) {
        @Composable fun CloseButton() = IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
            Icon(phosphorIcon("x"), "Close", Modifier.size(16.dp), tint = DesktopTheme.colorScheme.error)
        }
        if (controlsOnLeft) CloseButton()
        IconButton(onClick = onMinimize, modifier = Modifier.size(30.dp)) {
            Icon(phosphorIcon("minus"), "Minimize", Modifier.size(16.dp), tint = DesktopTheme.colorScheme.onSurface)
        }
        IconButton(onClick = onMaximize, modifier = Modifier.size(30.dp)) {
            Icon(phosphorIcon("square"), "Maximize or restore", Modifier.size(14.dp), tint = DesktopTheme.colorScheme.onSurface)
        }
        if (!controlsOnLeft) CloseButton()
    }
}
private val doubleAddIcon by lazy {
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
        addPath(
            pathData = PathParser().parsePathString("M3 11h4V7h2v4h4v2H9v4H7v-4H3z M11 7h4V3h2v4h4v2h-4v4h-2V9h-4z").toNodes(),
            fill = SolidColor(Color.Black)
        )
    }.build()
}

// Skiko reads the OS appearance natively (macOS, Windows, Linux) without starting AWT, so it is safe to call before
// "apple.awt.application.appearance" is set.
private fun systemAppearanceIsDark(): Boolean = runCatching { currentSystemTheme == SystemTheme.DARK }.getOrDefault(false)

// FileChannel.tryLock() is a real OS advisory lock (flock/fcntl under the hood): exclusive across
// processes, and automatically released if the holding process dies or exits, same technique as
// DesktopSyncState's refresh lock. Scoped per config directory, so a --config-dir devel instance can
// still run alongside a normal one; the channel is returned (not closed) so the lock is held for the
// life of the process, and the caller must keep a reference to it.
private fun acquireSingleInstanceLock(configDirectory: java.nio.file.Path): FileChannel? {
    Files.createDirectories(configDirectory)
    val channel = FileChannel.open(configDirectory.resolve("instance.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
    val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
    if (lock == null) {
        channel.close()
        return null
    }
    return channel
}

@OptIn(FlowPreview::class)
fun main(args: Array<String>) {
    val uiScale = System.getenv("KAITERM_UI_SCALE")?.let {
        it.toFloatOrNull()?.takeIf { scale -> scale.isFinite() && scale > 0f }
            ?: error("Invalid UI scale: $it")
    } ?: 1f
    val automateIndex = args.indexOf("--automate")
    if (automateIndex >= 0) {
        val reply = runCatching {
            val command = args.getOrNull(automateIndex + 1) ?: error("Usage: --automate <command> [json-args]")
            val commandArgs = args.getOrNull(automateIndex + 2)?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
            Automation.request(DesktopWorkspaceStore(args).configDirectory, command, commandArgs)
        }.getOrElse { JsonObject(mapOf("ok" to JsonPrimitive(false), "error" to JsonPrimitive(it.message ?: it.toString()))) }
        println(reply)
        kotlin.system.exitProcess(if (reply["ok"]?.jsonPrimitive?.booleanOrNull == true) 0 else 1)
    }
    System.setProperty("apple.awt.application.name", "KaiTerm")
    if (System.getProperty("os.name").startsWith("Mac")) {
        // Without this, holding a letter key opens the accent popup instead of repeating the key.
        // The domain is the packaged app's bundle id, or the java binary's own id when started from Gradle.
        for (domain in listOf("KaiTerm", "com.jetbrains.jbr.java")) {
            runCatching { ProcessBuilder("defaults", "write", domain, "ApplePressAndHoldEnabled", "-bool", "false").start() }
        }
    }
    // JBR's native Wayland toolkit uses this as the app ID. Match the launcher or custom package desktop file.
    val appId = if (appPackageFormat in setOf("linux-appimage", "linux-flatpak")) "dev.kaiterm.desktop" else "KaiTerm"
    System.setProperty("awt.app.id", appId)
    val bootstrapStore = DesktopWorkspaceStore(args)
    HostKeys.init(bootstrapStore.configDirectory)
    val instanceLock = acquireSingleInstanceLock(bootstrapStore.configDirectory)
    if (instanceLock == null) {
        JOptionPane.showMessageDialog(
            null,
            "KaiTerm is already running using this config directory:\n${bootstrapStore.configDirectory}",
            "KaiTerm",
            JOptionPane.WARNING_MESSAGE
        )
        return
    }
    val foreignSecretBackend = bootstrapStore.foreignSecretBackend()
    if (foreignSecretBackend != null) {
        val sourceApp = "a different KaiTerm app"
        JOptionPane.showMessageDialog(
            null,
            "This configuration was created by $sourceApp, not this desktop app -- their saved passwords, key passphrases, " +
                "and API keys are each encrypted with that app's own local key, so this app can't read them.\n\n" +
                "To continue, either:\n" +
                "  • Close this app, open the config directory below with $sourceApp, then use Settings → Account & Data → " +
                "Export Backup to create a password-protected backup, and restore that backup here instead.\n" +
                "  • Start this app with a different config directory, e.g. --config-dir <path>, to begin with fresh settings.\n\n" +
                "KaiTerm will now close without changing anything in:\n${bootstrapStore.configDirectory}",
            "KaiTerm",
            JOptionPane.WARNING_MESSAGE
        )
        return
    }
    Automation.trackTargets = args.contains("--automation")
    if (Automation.trackTargets) {
        runCatching { Automation.start(bootstrapStore.configDirectory) }.onFailure { System.err.println("Could not start the automation socket: ${it.message}") }
    }
    McpServer.init(bootstrapStore)
    if (isMac && Taskbar.isTaskbarSupported()) {
        val taskbar = Taskbar.getTaskbar()
        if (taskbar.isSupported(Taskbar.Feature.ICON_IMAGE)) {
            taskbar.iconImage = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream("icons/1024x1024.png")) {
                "KaiTerm application icon is missing."
            }.use(ImageIO::read)
        }
    }
    val splash = StartupSplash.show()
    // The splash keeps the process alive, so a failure here would otherwise leave it spinning forever with no visible error.
    try {
        enableSystemCertificateAuthorities()
        val configuredMode = bootstrapStore.loadSettings()["config"]?.jsonObject?.get("color_mode")?.jsonPrimitive?.contentOrNull
        val mac = isMac
        val darkAtStartup = when (configuredMode) {
            "dark" -> true
            "light" -> false
            else -> systemAppearanceIsDark()
        }
        if (mac) {
            System.setProperty("apple.awt.application.appearance", if (darkAtStartup) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua")
        }
        System.setProperty("skiko.rendering.laf.global", "false")
        when {
            mac && darkAtStartup -> FlatMacDarkLaf.setup()
            mac -> FlatMacLightLaf.setup()
            darkAtStartup -> FlatDarkLaf.setup()
            else -> FlatLightLaf.setup()
        }
    } catch (error: Throwable) {
        splash.close()
        JOptionPane.showMessageDialog(null, "KaiTerm failed to start:\n$error", "KaiTerm", JOptionPane.ERROR_MESSAGE)
        throw error
    }
    application {
    val store = remember { bootstrapStore }
    val cache = remember { store.loadCache() }
    val cachedX = cache["window_x"]?.jsonPrimitive?.intOrNull
    val cachedY = cache["window_y"]?.jsonPrimitive?.intOrNull
    val sizeOverride = store.windowSizeOverride
    val usesCustomWindowChrome = remember { !(store.loadSettings()["config"]?.jsonObject?.get("use_system_window_decorations")?.jsonPrimitive?.booleanOrNull ?: false) }
    val windowState = rememberWindowState(
        width = (sizeOverride?.first ?: cache["window_width"]?.jsonPrimitive?.intOrNull ?: 1100).dp,
        height = (sizeOverride?.second ?: cache["window_height"]?.jsonPrimitive?.intOrNull ?: 720).dp,
        position = if (cachedX != null && cachedY != null) WindowPosition.Absolute(cachedX.dp, cachedY.dp) else WindowPosition.PlatformDefault,
        placement = if (cache["window_maximized"]?.jsonPrimitive?.booleanOrNull == true) WindowPlacement.Maximized else WindowPlacement.Floating
    )
    // A --size override is a one-off for this launch, persisting it to cache.json would make it the
    // new remembered size and silently override the user's normal window size on every future launch.
    if (sizeOverride == null) {
        LaunchedEffect(windowState) {
            snapshotFlow { windowCacheValues(windowState) }
                .debounce(350)
                .collect(store::updateCache)
        }
    }
    var closeRequested by remember { mutableStateOf(false) }
    fun exit() {
        if (sizeOverride == null) store.updateCache(windowCacheValues(windowState))
        exitApplication()
    }
    Window(
        onCloseRequest = { closeRequested = true },
        title = "KaiTerm",
        icon = appIconPainter(),
        state = windowState,
        visible = true,
        alwaysOnTop = false,
        undecorated = !isMac && usesCustomWindowChrome
    ) {
        var contentReady by remember { mutableStateOf(false) }
        if (isMac && usesCustomWindowChrome) DisposableEffect(window) {
            // The tab bar sits in the title bar: stop macOS dragging the window from it, so tabs can be dragged. The empty parts of
            // the bar start the drag themselves (WindowDragArea).
            MacWindowControls.setWindowMovable(window, false)
            window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
            window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
            window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
            window.rootPane.putClientProperty(FlatClientProperties.MACOS_WINDOW_BUTTONS_SPACING, FlatClientProperties.MACOS_WINDOW_BUTTONS_SPACING_MEDIUM)
            onDispose {}
        }
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density * uiScale, density.fontScale)) {
            KaiTermApp(store, closeRequested, { closeRequested = false }, ::exit, window, usesCustomWindowChrome, { closeRequested = true },
                { windowState.placement = if (windowState.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized },
                { windowState.isMinimized = true },
                onFirstLayout = { contentReady = true })
        }
        LaunchedEffect(Unit) {
            val update = withContext(Dispatchers.IO) { checkForUpdate(skippedUpdateVersion(store)) }
            if (update != null) promptForUpdate(update, store, window)
        }
        // Close as soon as the app's first real layout pass happens; the delay is only a safety net
        // in case that signal never fires for some reason.
        LaunchedEffect(contentReady) {
            if (!contentReady) delay(2_000)
            splash.close()
        }
    }
}
}

private fun windowCacheValues(state: androidx.compose.ui.window.WindowState): Map<String, JsonElement> = buildMap {
    put("window_width", JsonPrimitive(state.size.width.value.toInt()))
    put("window_height", JsonPrimitive(state.size.height.value.toInt()))
    put("window_maximized", JsonPrimitive(state.placement == WindowPlacement.Maximized))
    (state.position as? WindowPosition.Absolute)?.let { position ->
        put("window_x", JsonPrimitive(position.x.value.toInt()))
        put("window_y", JsonPrimitive(position.y.value.toInt()))
    }
}

@Composable
@Suppress("DEPRECATION")
internal fun appIconPainter() = painterResource("kaiterm.svg")

@Composable
@OptIn(ExperimentalSplitPaneApi::class)
private fun FrameWindowScope.KaiTermApp(
    store: DesktopWorkspaceStore,
    closeRequested: Boolean,
    closeRequestHandled: () -> Unit,
    exitApplication: () -> Unit,
    window: androidx.compose.ui.awt.ComposeWindow,
    usesCustomWindowChrome: Boolean,
    requestClose: () -> Unit,
    toggleMaximized: () -> Unit,
    minimize: () -> Unit,
    onFirstLayout: () -> Unit
) {
    var document by remember { mutableStateOf(store.loadSettings()) }
    val dataService = remember { DesktopDataService(store.configDirectory) }
    val tunnelManager = remember { TunnelManager() }
    val fleetRunManager = remember { FleetRunManager() }
    val colorMode = remember(document) { document["config"]?.jsonObject?.get("color_mode")?.jsonPrimitive?.contentOrNull.orEmpty() }
    val darkMode = when (colorMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val settings = remember(document, darkMode) { DesktopSettings.from(document, darkMode) }
    dev.kaiterm.shared.actions.HistoryHiding.enabled = document["config"]?.jsonObject?.boolean("hide_commands_from_history", true) ?: true
    SideEffect { dataService.useDarkDialogs = darkMode }
    LaunchedEffect(darkMode) {
        if (darkMode) FlatMacDarkLaf.setup() else FlatMacLightLaf.setup()
        if (isMac) {
            MacWindowControls.setAppAppearance(darkMode)
            window.rootPane.putClientProperty("apple.awt.windowAppearance", if (darkMode) "NSAppearanceNameDarkAqua" else "NSAppearanceNameAqua")
        }
    }
    val connections = remember(document) { document.connections() }
    val clusters = remember(document) { document.clusters() }
    val sidebarActions = remember(document) { document.sidebarActions() }
    val aiConfigurations = remember(document) { document.aiConfigurations() }
    val closedFolders = remember {
        mutableStateMapOf<String, Boolean>().apply {
            (store.loadCache()["tree_closed_nodes"] as? JsonArray).orEmpty().forEach { value ->
                value.jsonPrimitive.contentOrNull?.let { put(it, true) }
            }
        }
    }
    fun toggleFolder(path: String) {
        closedFolders[path] = closedFolders[path] != true
        store.updateCache(mapOf("tree_closed_nodes" to JsonArray(closedFolders.filterValues { it }.keys.sorted().map(::JsonPrimitive))))
    }
    fun setFolderClosed(path: String, closed: Boolean) {
        closedFolders[path] = closed
        store.updateCache(mapOf("tree_closed_nodes" to JsonArray(closedFolders.filterValues { it }.keys.sorted().map(::JsonPrimitive))))
    }
    var treeVisible by remember { mutableStateOf(store.loadCache()["connection_tree_collapsed"]?.jsonPrimitive?.booleanOrNull != true) }
    var sidebarWidth by remember {
        mutableFloatStateOf(normalizeSidebarWidth(store.loadCache()["sidebar_width"]?.jsonPrimitive?.floatOrNull))
    }
    fun saveSidebarWidth() = store.updateCache(mapOf("sidebar_width" to JsonPrimitive(sidebarWidth.toInt())))
    var selectedConnection by remember { mutableStateOf<DesktopConnection?>(null) }
    var selectedConnectionUuids by remember { mutableStateOf(emptySet<String>()) }
    var selectionAnchorUuid by remember { mutableStateOf<String?>(null) }
    var selectedCluster by remember { mutableStateOf<DesktopCluster?>(null) }
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(connections) {
        val available = connections.map(DesktopConnection::uuid).toSet()
        selectedConnectionUuids = selectedConnectionUuids intersect available
        selectedConnection = connections.firstOrNull { it.uuid == selectedConnection?.uuid } ?: connections.firstOrNull { it.uuid in selectedConnectionUuids }
        if (selectionAnchorUuid !in available) selectionAnchorUuid = null
    }
    val terminalState = remember {
        TerminalWorkspaceState(settings.shellProgram, settings.closeStrategy, settings.terminalAppearance, settings.retainTerminalHistoryOnReconnect, store)
    }
    LaunchedEffect(terminalState, settings.shellProgram, settings.closeStrategy, settings.retainTerminalHistoryOnReconnect, settings.terminalAppearance) {
        terminalState.updateSettings(settings.shellProgram, settings.closeStrategy, settings.retainTerminalHistoryOnReconnect)
        terminalState.updateAppearance(settings.terminalAppearance)
    }
    val focusedConnectionUuid = terminalState.activeSessionId?.let(terminalState::session)?.launchSpec?.actionVariables?.get("uuid")
    LaunchedEffect(focusedConnectionUuid, connections) {
        val connection = connections.firstOrNull { it.uuid == focusedConnectionUuid } ?: return@LaunchedEffect
        selectedConnection = connection
        selectedConnectionUuids = setOf(connection.uuid)
        selectionAnchorUuid = connection.uuid
        selectedCluster = null
        connection.folder.trim('/').split('/').filter(String::isNotBlank).runningFold("") { path, segment ->
            if (path.isBlank()) segment else "$path/$segment"
        }.filter { closedFolders[it] == true }.forEach { closedFolders[it] = false }
        store.updateCache(mapOf(
            "tree_closed_nodes" to JsonArray(closedFolders.filterValues { it }.keys.sorted().map(::JsonPrimitive))
        ))
    }
    DisposableEffect(terminalState) { onDispose(terminalState::close) }
    DisposableEffect(tunnelManager) { onDispose(tunnelManager::close) }
    DisposableEffect(fleetRunManager) { onDispose(fleetRunManager::close) }
    var status by remember { mutableStateOf("") }
    var settingsOpen by remember { mutableStateOf(false) }
    var settingsCategory by remember { mutableStateOf<String?>(null) }
    var settingsDirty by remember { mutableStateOf(false) }
    var confirmSettingsClose by remember { mutableStateOf(false) }
    var syncBusy by remember { mutableStateOf(false) }
    var syncConflictMessage by remember { mutableStateOf<String?>(null) }
    var syncStateVersion by remember { mutableIntStateOf(0) }
    val syncReady = syncStateVersion.let { dataService.canSync }
    val syncErrorMessage = syncStateVersion.let { dataService.syncErrorMessage }
    val scope = rememberCoroutineScope()
    val connectionScope = key(terminalState) { rememberCoroutineScope() }
    var connectionEditorOpen by remember { mutableStateOf(false) }
    var connectionEditorCategory by remember { mutableStateOf("general") }
    var editedConnection by remember { mutableStateOf<DesktopConnection?>(null) }
    var newConnectionFolder by remember { mutableStateOf("") }
    var pendingConnectionDelete by remember { mutableStateOf<DesktopConnection?>(null) }
    var pendingConnectionsDelete by remember { mutableStateOf<List<DesktopConnection>?>(null) }
    var renamedFolder by remember { mutableStateOf<String?>(null) }
    var pendingSplitName by remember { mutableStateOf<SplitNamePrompt?>(null) }
    var pendingFolderMerge by remember { mutableStateOf<Pair<String, String>?>(null) }
    var bulkEdit by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var clusterEditorOpen by remember { mutableStateOf(false) }
    var editedCluster by remember { mutableStateOf<DesktopCluster?>(null) }
    var pendingClusterDelete by remember { mutableStateOf<DesktopCluster?>(null) }
    var tunnelManagerOpen by remember { mutableStateOf(false) }
    var runbookManagerOpen by remember { mutableStateOf(false) }
    var activeWorkspaceTab by remember { mutableStateOf<String?>(null) }
    var tunnelStateVersion by remember { mutableIntStateOf(0) }
    var searchRequest by remember { mutableIntStateOf(0) }
    var restoreCollapsedTreeAfterSearch by remember { mutableStateOf(false) }
    var quitConfirmation by remember { mutableStateOf(false) }
    var dontAskQuitAgain by remember { mutableStateOf(false) }
    var lastBackgroundSyncAt by remember { mutableStateOf(0L) }
    fun openWorkspaceTab(id: String) {
        when (id) {
            "settings" -> settingsOpen = true
            "tunnels" -> tunnelManagerOpen = true
            "runbooks" -> runbookManagerOpen = true
        }
        activeWorkspaceTab = id
    }
    fun closeWorkspaceTab(id: String) {
        if (id == "settings" && settingsDirty) {
            confirmSettingsClose = true
            return
        }
        when (id) {
            "settings" -> { settingsOpen = false; settingsDirty = false }
            "tunnels" -> tunnelManagerOpen = false
            "runbooks" -> runbookManagerOpen = false
            else -> if (id.startsWith("compare-")) terminalState.dismissClusterFileCompare(id)
        }
        if (activeWorkspaceTab == id) activeWorkspaceTab = null
    }
    LaunchedEffect(terminalState.clusterFileCompareTabs.lastOrNull()?.id) {
        terminalState.clusterFileCompareTabs.lastOrNull()?.let { activeWorkspaceTab = it.id }
    }
    suspend fun performBackgroundSync(minIntervalMs: Long = 0L) {
        if (!syncReady || store.autoSyncDisabled) return
        val now = System.currentTimeMillis()
        if (now - lastBackgroundSyncAt < minIntervalMs) return
        lastBackgroundSyncAt = now
        dataService.markLocalChange(document)
        runCatching { dataService.sync(document, store::saveSettings) }
            .onSuccess { downloaded ->
                if (downloaded != null) document = downloaded
                if (status.contains("sync", ignoreCase = true)) status = ""
                syncStateVersion++
            }
            .onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                status = it.message ?: "Cloud sync failed."
                if (it is SyncConflictException) syncConflictMessage = it.message
                syncStateVersion++
            }
    }
    LaunchedEffect(document, syncReady) {
        if (!syncReady) return@LaunchedEffect
        delay(750)
        performBackgroundSync()
    }
    LaunchedEffect(syncReady) {
        if (!syncReady) return@LaunchedEffect
        while (true) {
            delay(300_000)
            performBackgroundSync()
        }
    }
    DisposableEffect(syncReady, window) {
        if (!syncReady) return@DisposableEffect onDispose {}
        val listener = object : java.awt.event.WindowFocusListener {
            override fun windowGainedFocus(event: java.awt.event.WindowEvent) {
                scope.launch { performBackgroundSync(minIntervalMs = 30_000) }
            }
            override fun windowLostFocus(event: java.awt.event.WindowEvent) = Unit
        }
        window.addWindowFocusListener(listener)
        onDispose { window.removeWindowFocusListener(listener) }
    }
    LaunchedEffect(closeRequested) {
        if (!closeRequested) return@LaunchedEffect
        closeRequestHandled()
        val skipQuitPrompt = store.loadCache()["skip_quit_confirmation"]?.jsonPrimitive?.booleanOrNull == true
        if (terminalState.tabs.isEmpty() || skipQuitPrompt) exitApplication() else quitConfirmation = true
    }
    // The saved SSH connection as an SFTP one, with the SSH options the SFTP settings share.
    fun asSftp(value: JsonObject): JsonObject = JsonObject(value + mapOf(
        "type" to JsonPrimitive("sftp"),
        "sftp_compression" to (value["ssh_compression"] ?: JsonPrimitive(false)),
        "sftp_timeout" to (value["ssh_timeout"] ?: JsonPrimitive(30)),
        "sftp_proxy_jump" to (value["ssh_proxy_jump"] ?: JsonNull),
        "sftp_additional_options" to (value["ssh_additional_options"] ?: JsonArray(emptyList())),
        "sftp_before_connection" to (value["ssh_before_connection"] ?: JsonArray(emptyList()))
    ) + listOf(
        "host_key_checking", "known_hosts_file", "keepalive_interval", "keepalive_count",
        "ciphers", "macs", "kex_algorithms", "host_key_algorithms", "address_family", "agent_socket"
    ).mapNotNull { suffix -> value["ssh_$suffix"]?.let { "sftp_$suffix" to it } })
    // Reads the saved connection again so settings edited since the tab opened apply, which is also what a restart does.
    fun resolveConnectionLaunch(connection: DesktopConnection, sftp: Boolean = false): TerminalLaunchSpec {
        val freshDocument = store.loadSettings()
        val freshValue = (freshDocument["connections"] as? JsonArray).orEmpty()
            .filterIsInstance<JsonObject>().firstOrNull { it.string("uuid") == connection.uuid } ?: connection.value
        return SshConnectionResolver(freshDocument, store.configDirectory).resolve(if (sftp) asSftp(freshValue) else freshValue)
    }
    fun openConnection(connection: DesktopConnection, sftp: Boolean = false) {
        status = "Opening ${connection.name}..."
        terminalState.openPending(PendingTerminalLaunch(connection.name.ifBlank { "Connection" }) { resolveConnectionLaunch(connection, sftp) })
    }
    fun openConnectionInSplit(connection: DesktopConnection, targetSessionId: String, direction: SplitDirection) {
        status = "Opening ${connection.name}..."
        checkNotNull(terminalState.openPendingSplit(targetSessionId, direction, PendingTerminalLaunch(connection.name.ifBlank { "Connection" }) { resolveConnectionLaunch(connection) })) {
            "The active terminal cannot be split."
        }
    }
    fun openConnectionWithAi(connection: DesktopConnection, configuration: JsonObject) {
        status = "Opening ${connection.name}..."
        val session = terminalState.openPending(PendingTerminalLaunch(connection.name.ifBlank { "Connection" }) { resolveConnectionLaunch(connection) })
        // Attach the panel straight away so the tab visibly opens in AI mode; it shows what it is waiting for until it is ready.
        val controller = AiChatController(
            configurationName = configuration.string("name").ifBlank { "AI" },
            connectionName = connection.name.ifBlank { connection.host },
            terminalSession = session,
            persistMemory = { text ->
                document = addConnectionAiMemory(document, connection.uuid, text, java.time.Instant.now().toString()) { java.util.UUID.randomUUID().toString() }
                store.saveSettings(document)
            }
        )
        terminalState.attachAi(session.id, controller)
        connectionScope.launch {
            val deadline = System.currentTimeMillis() + 30_000
            while (!session.connected && System.currentTimeMillis() < deadline) delay(150)
            if (!session.connected) {
                controller.failed("Could not start the AI assistant: the connection did not become ready.")
                return@launch
            }
            // Discover after the post-connection actions, so it sees the user and environment they set up (su -, cd, ...) and
            // cannot be typed into a login prompt. If the shell prompt is never recognised, discover anyway after a minute.
            controller.preparing("Waiting for post-connection actions")
            val actionsDeadline = System.currentTimeMillis() + 60_000
            while (!session.startupActionsFinished() && System.currentTimeMillis() < actionsDeadline) delay(150)
            try {
                controller.preparing("Checking the remote environment")
                // Bounded so a discovery that never reports back still opens the assistant, just without environment details.
                val discovery = withTimeoutOrNull(30_000) {
                    withContext(Dispatchers.IO) {
                        session.runAiCommand(AI_ENVIRONMENT_DISCOVERY_COMMAND, hideOutput = true)
                    }
                }
                controller.ready(newAiChatSession(
                    configuration = configuration,
                    apiKey = configuration.string("api_key"),
                    connection = connection.value,
                    discoveryOutput = discovery?.output.orEmpty(),
                    discoveryOk = discovery?.ok == true
                ))
            } catch (throwable: Throwable) {
                controller.failed(throwable.message ?: "Could not start the AI assistant.")
            }
        }
    }
    fun connectionStaggerMillis(): Long =
        (document["config"] as? JsonObject ?: JsonObject(emptyMap())).staggerMillis()
    fun openConnections(items: List<DesktopConnection>, openMode: String, clusterBaseName: String? = null, splitTitle: String? = null) {
        if (items.isEmpty()) return
        status = "Opening ${items.size} connection${if (items.size == 1) "" else "s"}..."
        val launches = items.sortedWith(compareBy({ it.folder.lowercase() }, { it.name.lowercase() })).map { connection ->
            PendingTerminalLaunch(connection.name.ifBlank { "Connection" }) { resolveConnectionLaunch(connection) }
        }
        val clusterName = clusterBaseName?.let { base -> uniqueClusterName(base, terminalState.clusterNames()) }
        terminalState.openPendingConnections(launches, openMode, clusterName, connectionStaggerMillis(), splitTitle)?.let { status = it }
    }
    fun deleteConnections(items: List<DesktopConnection>) {
        val deleted = items.map(DesktopConnection::uuid).toSet()
        val remaining = (document["connections"] as? JsonArray).orEmpty().filterNot { (it as? JsonObject)?.string("uuid") in deleted }
        val updatedClusters = (document["clusters"] as? JsonArray).orEmpty().map { value ->
            val cluster = value as? JsonObject ?: return@map value
            JsonObject(cluster + ("connection_uuids" to JsonArray((cluster["connection_uuids"] as? JsonArray).orEmpty().filterNot { it.jsonPrimitive.contentOrNull in deleted })))
        }
        document = JsonObject(document + mapOf("connections" to JsonArray(remaining), "clusters" to JsonArray(updatedClusters)))
        store.saveSettings(document)
        selectedConnectionUuids -= deleted
        if (selectedConnection?.uuid in deleted) selectedConnection = connections.firstOrNull { it.uuid in selectedConnectionUuids }
    }
    fun connectionAction(action: String, connection: DesktopConnection) {
        when (action) {
            "start" -> openConnection(connection)
            "sftp" -> openConnection(connection, sftp = true)
            "edit" -> { editedConnection = connection; connectionEditorOpen = true }
            "clone" -> {
                val cloneUuid = java.util.UUID.randomUUID().toString()
                editedConnection = connection.copy(uuid = cloneUuid, value = JsonObject(connection.value + mapOf(
                    "uuid" to JsonPrimitive(cloneUuid),
                    "name" to JsonPrimitive("${connection.name} Copy")
                )))
                connectionEditorOpen = true
            }
            "delete" -> pendingConnectionDelete = connection
        }
    }
    LaunchedEffect(terminalState, connections) {
        terminalState.onOpenAsSftp = { session ->
            connections.firstOrNull { it.uuid == session.launchSpec.actionVariables["uuid"] }?.let { connectionAction("sftp", it) }
        }
    }
    fun clusterConnections(cluster: DesktopCluster): List<DesktopConnection> {
        val byUuid = connections.associateBy(DesktopConnection::uuid)
        return connectionsInSelection(cluster.connectionUuids, cluster.folderPaths.toList(), connections.map(DesktopConnection::value)).mapNotNull { byUuid[(it["uuid"] as? JsonPrimitive)?.content.orEmpty()] }
    }
    fun clusterAction(action: String, cluster: DesktopCluster) {
        when (action) {
            "start" -> {
                val members = clusterConnections(cluster)
                status = "Opening ${cluster.name}..."
                terminalState.openPendingConnections(members.map { connection ->
                    PendingTerminalLaunch(connection.name.ifBlank { "Connection" }) { resolveConnectionLaunch(connection) }
                }, cluster.openMode, cluster.name, connectionStaggerMillis())?.let { status = it }
            }
            "edit" -> { editedCluster = cluster; clusterEditorOpen = true }
            "clone" -> {
                editedCluster = cluster.copy(
                    uuid = java.util.UUID.randomUUID().toString(),
                    name = "${cluster.name} Copy"
                )
                clusterEditorOpen = true
            }
            "delete" -> pendingClusterDelete = cluster
        }
    }
    fun renameFolder(source: String, target: String) {
        fun replace(path: String) = replaceFolderPrefix(path, source, target)
        document = renameFolderInDocument(document, source, target)
        val renamedClosedFolders = closedFolders.filterValues { it }.keys.map(::replace)
        closedFolders.clear()
        renamedClosedFolders.forEach { closedFolders[it] = true }
        store.saveSettings(document)
        store.updateCache(mapOf("tree_closed_nodes" to JsonArray(renamedClosedFolders.sorted().map(::JsonPrimitive))))
    }
    fun moveConnectionsToFolder(uuids: Set<String>, folder: String) {
        if (uuids.isEmpty()) return
        document = moveConnectionsInDocument(document, uuids, folder)
        store.saveSettings(document)
    }
    fun moveFolderToFolder(sourcePath: String, parentPath: String) {
        val source = sourcePath.trim('/')
        val parent = parentPath.trim('/')
        val folderName = source.substringAfterLast('/')
        if (source.isBlank() || folderName.isBlank()) return
        if (parent == source || parent.startsWith("$source/")) {
            status = "Folders cannot be moved into themselves or their subfolders."
            return
        }
        val target = listOf(parent, folderName).filter(String::isNotBlank).joinToString("/")
        if (target != source) renameFolder(source, target)
    }
    fun promptSplitName(items: List<DesktopConnection>, defaultName: String, cluster: Boolean) {
        if (items.isEmpty()) return
        pendingSplitName = SplitNamePrompt(items, if (cluster) uniqueClusterName(defaultName, terminalState.clusterNames()) else defaultName, cluster)
    }
    fun folderAction(action: String, path: String) {
        val items = connectionsInFolder(connections, path)
        when (action) {
            "add" -> { editedConnection = null; newConnectionFolder = path; connectionEditorOpen = true }
            "rename" -> renamedFolder = path
            "open_split" -> promptSplitName(items, "Connections", cluster = false)
            "open_tabs" -> openConnections(items, "tabs")
            "cluster_split" -> promptSplitName(items, path.substringAfterLast('/').ifBlank { "Folder" }, cluster = true)
            "cluster_tabs" -> openConnections(items, "tabs", path.substringAfterLast('/').ifBlank { "Folder" })
            "bulk" -> bulkEdit = "Bulk Edit: $path" to items.map(DesktopConnection::uuid)
            "delete" -> pendingConnectionsDelete = items
        }
    }
    fun selectedAction(action: String) {
        val items = connections.filter { it.uuid in selectedConnectionUuids }
        when (action) {
            "open_split" -> promptSplitName(items, "Connections", cluster = false)
            "open_tabs" -> openConnections(items, "tabs")
            "cluster_split" -> promptSplitName(items, "Selected connections", cluster = true)
            "cluster_tabs" -> openConnections(items, "tabs", "Selected connections")
            "bulk" -> bulkEdit = "Bulk Edit: Selected connections" to items.map(DesktopConnection::uuid)
            "delete" -> pendingConnectionsDelete = items
        }
    }
    fun selectConnection(connection: DesktopConnection, range: Boolean, toggle: Boolean, context: Boolean, visibleUuids: List<String>) {
        selectedCluster = null
        selectedFolder = null
        if (context && connection.uuid in selectedConnectionUuids) {
            selectedConnection = connection
            return
        }
        selectedConnectionUuids = when {
            range && selectionAnchorUuid in visibleUuids -> {
                val from = visibleUuids.indexOf(selectionAnchorUuid)
                val to = visibleUuids.indexOf(connection.uuid)
                visibleUuids.subList(minOf(from, to), maxOf(from, to) + 1).toSet()
            }
            toggle -> selectedConnectionUuids.toMutableSet().apply {
                if (!add(connection.uuid)) remove(connection.uuid)
            }
            else -> setOf(connection.uuid)
        }
        if (!range || selectionAnchorUuid !in visibleUuids) selectionAnchorUuid = connection.uuid
        selectedConnection = if (connection.uuid in selectedConnectionUuids) connection else connections.firstOrNull { it.uuid in selectedConnectionUuids }
    }
    fun footerAction(action: String) {
        when (action) {
            "Local terminal" -> terminalState.newTerminal()
            "Add connection" -> { editedConnection = null; newConnectionFolder = ""; connectionEditorOpen = true }
            "Add cluster" -> { editedCluster = null; clusterEditorOpen = true }
            "Sync now" -> if (!syncReady || syncErrorMessage != null) {
                settingsCategory = "sync"
                openWorkspaceTab("settings")
            } else scope.launch {
                syncBusy = true
                runCatching { dataService.sync(document, store::saveSettings) }
                    .onSuccess { downloaded ->
                        if (downloaded != null) document = downloaded
                        status = "Cloud settings synchronized."
                    }
                    .onFailure {
                        status = it.message ?: "Cloud sync failed."
                        if (it is SyncConflictException) syncConflictMessage = it.message
                    }
                syncBusy = false
                syncStateVersion++
            }
            "Tunnel manager" -> openWorkspaceTab("tunnels")
            "Fleet runbooks" -> openWorkspaceTab("runbooks")
            else -> status = "$action is not available yet"
        }
    }
    fun importConnectionsCsv() {
        if (javax.swing.JOptionPane.showConfirmDialog(
                null,
                "Import external connections from CSV? New secrets and connections will be added to local settings.",
                "Import Connections",
                javax.swing.JOptionPane.OK_CANCEL_OPTION
            ) != javax.swing.JOptionPane.OK_OPTION
        ) return
        scope.launch {
            val (_, merged, skippedRows) = dataService.importCsv(document) ?: return@launch
            store.saveSettings(merged)
            document = merged
            status = if (skippedRows > 0) "Imported connections CSV (skipped $skippedRows row${if (skippedRows == 1) "" else "s"})." else "Imported connections CSV."
        }
    }
    fun exportConnectionsCsv() {
        if (javax.swing.JOptionPane.showConfirmDialog(
                null,
                "Download all connections and credentials as an unencrypted CSV file? Anyone with the file can read its passwords and private keys.",
                "Export Connections",
                javax.swing.JOptionPane.OK_CANCEL_OPTION
            ) != javax.swing.JOptionPane.OK_OPTION
        ) return
        scope.launch {
            val file = dataService.exportCsv(document) ?: return@launch
            status = "Connections CSV saved to ${file.name}."
        }
    }
    if (isMac) {
        LaunchedEffect(settings.keyboardShortcuts) {
            MacWindowControls.suppressDefaultShortcuts(conflictingMacSystemShortcutActions(settings.keyboardShortcuts.values))
        }
        LaunchedEffect(Unit) {
            val desktop = java.awt.Desktop.getDesktop()
            if (desktop.isSupported(java.awt.Desktop.Action.APP_ABOUT)) desktop.setAboutHandler {
                settingsCategory = "about"; openWorkspaceTab("settings")
            }
            if (desktop.isSupported(java.awt.Desktop.Action.APP_PREFERENCES)) desktop.setPreferencesHandler {
                settingsCategory = null; openWorkspaceTab("settings")
            }
            if (desktop.isSupported(java.awt.Desktop.Action.APP_QUIT_HANDLER)) desktop.setQuitHandler { _, response ->
                requestClose()
                response.cancelQuit()
            }
        }
        MenuBar {
            Menu("File") {
                Item("New Local Terminal", shortcut = menuShortcut(settings.keyboardShortcuts["open_local_terminal"]), onClick = { terminalState.newTerminal() })
                Item("New Connection…", shortcut = KeyShortcut(Key.N, meta = true), onClick = { editedConnection = null; newConnectionFolder = ""; connectionEditorOpen = true })
                Item("New Cluster…", shortcut = KeyShortcut(Key.N, meta = true, shift = true), onClick = { editedCluster = null; clusterEditorOpen = true })
                Separator()
                Item("Import Connections (CSV)…", onClick = ::importConnectionsCsv)
                Item("Export Connections (CSV)…", onClick = ::exportConnectionsCsv)
                Separator()
                Item("Clear Disconnected", onClick = { terminalState.clearDisconnected() })
            }
            Menu("Edit") {
                Item("Copy", shortcut = menuShortcut(settings.keyboardShortcuts["copy_terminal"]), onClick = { terminalState.runShortcut("copy_terminal") })
                Item("Paste", shortcut = menuShortcut(settings.keyboardShortcuts["paste_terminal"]), onClick = { terminalState.runShortcut("paste_terminal") })
                Item("Select All", onClick = { terminalState.runShortcut("select_all_terminal") })
            }
            Menu("Connection") {
                Item("Edit Selected", onClick = { selectedConnection?.let { connectionAction("edit", it) } ?: selectedCluster?.let { clusterAction("edit", it) } })
                Item("Focus Search", onClick = {
                    if (!treeVisible) { treeVisible = true; restoreCollapsedTreeAfterSearch = true }
                    searchRequest++
                })
                Item("Toggle Sidebar", onClick = {
                    treeVisible = !treeVisible
                    store.updateCache(mapOf("connection_tree_collapsed" to JsonPrimitive(!treeVisible)))
                })
                Separator()
                Item("Split Horizontally", onClick = { terminalState.runShortcut("split_horizontal") })
                Item("Split Vertically", onClick = { terminalState.runShortcut("split_vertical") })
                Item("Swap Split Panels", onClick = { terminalState.runShortcut("swap_split") })
                Item("Switch Split Direction", onClick = { terminalState.runShortcut("toggle_split_direction") })
                Item("Duplicate Terminal", onClick = { terminalState.runShortcut("duplicate_terminal") })
                Separator()
                Item("Search Terminal Output", onClick = { terminalState.runShortcut("search_terminal") })
            }
            Menu("Tools") {
                Item("Tunnel Manager…", onClick = { openWorkspaceTab("tunnels") })
                Item("Fleet Runbooks…", onClick = { openWorkspaceTab("runbooks") })
                Separator()
                Item("Sync Now", onClick = { footerAction("Sync now") })
            }
            Menu("Window") {
                Item("Minimize", onClick = minimize)
                Separator()
                Item("Bring to Front", onClick = { window.toFront() })
            }
        }
    }
    fun runShortcutCommand(command: String) {
        when (command) {
            "edit_selected" -> selectedConnection?.let { connectionAction("edit", it) } ?: selectedCluster?.let { clusterAction("edit", it) }
            "focus_search" -> {
                if (!treeVisible) { treeVisible = true; restoreCollapsedTreeAfterSearch = true }
                searchRequest++
            }
            "toggle_connection_tree" -> {
                treeVisible = !treeVisible
                store.updateCache(mapOf("connection_tree_collapsed" to JsonPrimitive(!treeVisible)))
            }
            else -> terminalState.runShortcut(command)
        }
    }
    DisposableEffect(settings.keyboardShortcuts, activeWorkspaceTab, connectionEditorOpen, clusterEditorOpen, selectedConnection, selectedCluster,
        pendingConnectionsDelete, renamedFolder, pendingSplitName, pendingFolderMerge, bulkEdit) {
        val dispatcher = java.awt.KeyEventDispatcher { event ->
            if (KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow !== window || event.id != AwtKeyEvent.KEY_PRESSED || activeWorkspaceTab != null || connectionEditorOpen || clusterEditorOpen ||
                pendingConnectionDelete != null || pendingConnectionsDelete != null || renamedFolder != null || pendingSplitName != null || pendingFolderMerge != null || bulkEdit != null ||
                pendingClusterDelete != null || quitConfirmation || terminalState.closeConfirmation != null ||
                terminalState.closeTabConfirmation != null || terminalState.pendingClusterSessionIds != null || terminalState.renamingTabId != null) return@KeyEventDispatcher false
            // A bound shortcut always wins over the focused terminal or text field; a binding that gets in the way is changed in Settings.
            val command = shortcutCommand(event, settings.keyboardShortcuts) ?: return@KeyEventDispatcher false
            runShortcutCommand(command)
            event.consume()
            true
        }
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
        onDispose { KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher) }
    }
    fun automationCommand(command: String, args: JsonObject): JsonElement {
        fun text(name: String) = args[name]?.jsonPrimitive?.contentOrNull
        fun required(name: String) = text(name) ?: error("Missing \"$name\".")
        fun connection(uuid: String) = connections.firstOrNull { it.uuid == uuid } ?: error("Unknown connection $uuid.")
        fun cluster(uuid: String) = clusters.firstOrNull { it.uuid == uuid } ?: error("Unknown cluster $uuid.")
        val dialogs = mapOf("settings" to settingsOpen, "connection" to connectionEditorOpen, "cluster" to clusterEditorOpen,
            "tunnels" to tunnelManagerOpen, "runbooks" to runbookManagerOpen)
        when (command) {
            "state" -> return buildJsonObject {
                put("sidebar", if (treeVisible) "expanded" else "collapsed")
                putJsonArray("dialogs") { dialogs.filterValues { it }.keys.forEach { add(it) } }
                putJsonArray("selected") { selectedConnectionUuids.forEach { add(it) } }
                putJsonArray("connections") {
                    connections.forEach { item -> addJsonObject { put("uuid", item.uuid); put("name", item.name); put("folder", item.folder); put("type", item.type) } }
                }
                putJsonArray("clusters") { clusters.forEach { item -> addJsonObject { put("uuid", item.uuid); put("name", item.name) } } }
                putJsonArray("tabs") {
                    terminalState.tabs.forEach { tab ->
                        addJsonObject {
                            put("id", tab.id); put("title", tab.title)
                            put("active", tab.id == terminalState.activeTabId); put("connected", terminalState.tabConnected(tab))
                        }
                    }
                }
                putJsonArray("workspace_tabs") {
                    terminalState.clusterFileCompareTabs.forEach { tab -> addJsonObject { put("id", tab.id); put("title", tab.title) } }
                }
            }
            "locate" -> {
                val targets = Automation.targets()
                return text("element")?.let { targets[it] ?: error("$it is not visible.") } ?: JsonObject(targets)
            }
            "select" -> {
                val selected = (args["connections"] as? JsonArray).orEmpty().map { connection(it.jsonPrimitive.content) }
                selectedCluster = null
                selectedFolder = null
                selectedConnectionUuids = selected.map(DesktopConnection::uuid).toSet()
                selectedConnection = selected.firstOrNull()
                selectionAnchorUuid = selected.lastOrNull()?.uuid
            }
            "sidebar" -> {
                treeVisible = args["visible"]?.jsonPrimitive?.booleanOrNull ?: error("Missing \"visible\".")
                store.updateCache(mapOf("connection_tree_collapsed" to JsonPrimitive(!treeVisible)))
            }
            "open" -> {
                val target = required("target")
                if (dialogs[target] == true) error("$target is already open.")
                when (target) {
                    "settings" -> { settingsCategory = text("category"); openWorkspaceTab("settings") }
                    "connection" -> {
                        editedConnection = text("uuid")?.let(::connection)
                        newConnectionFolder = ""
                        connectionEditorCategory = text("category") ?: "general"
                        connectionEditorOpen = true
                    }
                    "cluster" -> { editedCluster = text("uuid")?.let(::cluster); clusterEditorOpen = true }
                    "tunnels" -> openWorkspaceTab("tunnels")
                    "runbooks" -> openWorkspaceTab("runbooks")
                    else -> error("Unknown target $target.")
                }
            }
            "close" -> when (val target = required("target")) {
                "settings" -> closeWorkspaceTab("settings")
                "connection" -> { connectionEditorOpen = false; editedConnection = null; connectionEditorCategory = "general" }
                "cluster" -> { clusterEditorOpen = false; editedCluster = null }
                "tunnels" -> closeWorkspaceTab("tunnels")
                "runbooks" -> closeWorkspaceTab("runbooks")
                else -> if (terminalState.clusterFileCompareTab(target) != null) closeWorkspaceTab(target) else error("Unknown target $target.")
            }
            "connect" -> text("connection")?.let { connectionAction("start", connection(it)) } ?: clusterAction("start", cluster(required("cluster")))
            "shortcut" -> runShortcutCommand(required("id"))
            "menu" -> {
                val element = required("element")
                val x = args["x"]?.jsonPrimitive?.floatOrNull ?: error("Missing \"x\".")
                val y = args["y"]?.jsonPrimitive?.floatOrNull ?: error("Missing \"y\".")
                if (element !in Automation.targets()) error("$element is not visible.")
                Automation.menuLocation = java.awt.geom.Point2D.Float(x, y)
                if (element == "terminal") {
                    (terminalState.activeSessionId?.let(terminalState::session) ?: error("No terminal is active.")).showContextMenu()
                } else {
                    Automation.requestedMenu = element
                }
            }
            "close-menu" -> javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath()
            "terminal-search" -> (terminalState.activeSessionId?.let(terminalState::session) ?: error("No terminal is active.")).search(required("text"))
            "compare-screen-buffer" -> return JsonPrimitive(terminalState.requestClusterScreenBufferCompare(
                terminalState.activeSessionId?.let(terminalState::session) ?: error("No terminal is active.")
            ))
            "close-tab" -> {
                val tabId = text("tab") ?: terminalState.activeTabId
                val tab = terminalState.tabs.firstOrNull { it.id == tabId } ?: error("No such tab.")
                terminalState.requestCloseTab(tab)
                if (terminalState.closeTabConfirmation == tab) terminalState.confirmCloseTab()
            }
            else -> error("Unknown command $command.")
        }
        return JsonPrimitive(true)
    }
    val currentAutomationCommand by rememberUpdatedState<(String, JsonObject) -> CompletableFuture<JsonElement>> { command, args ->
        mcpCommand(
            command, args, connections, clusters, terminalState, connectionScope,
            document = { document },
            fileTransferParams = { checkNotNull(resolveConnectionLaunch(it, sftp = true).fileTransfer) { "\"${it.name}\" does not support file transfer." } },
            saveMemory = { target, text ->
                document = addConnectionAiMemory(document, target.uuid, text, java.time.Instant.now().toString(), source = "mcp") { java.util.UUID.randomUUID().toString() }
                store.saveSettings(document)
            },
            openConnection = { openConnection(it) },
            openConnectionInSplit = ::openConnectionInSplit
        )
            ?: CompletableFuture.completedFuture(automationCommand(command, args))
    }
    DisposableEffect(Unit) {
        Automation.handler = { command, args -> currentAutomationCommand(command, args) }
        onDispose { Automation.handler = null }
    }
    val autoStartedTunnels = remember { mutableSetOf<String>() }
    LaunchedEffect(document) {
        (document["config"]?.jsonObject?.get("tunnels") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { it["auto_start"]?.jsonPrimitive?.booleanOrNull == true && autoStartedTunnels.add(it.string("uuid")) }
            .forEach { tunnel ->
                scope.launch {
                    try { tunnelManager.start(tunnel, document, store.configDirectory) }
                    catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                    catch (failure: Exception) { status = failure.message ?: "Could not start tunnel" }
                    finally { tunnelStateVersion++ }
                }
            }
    }

    var firstLayoutReported by remember { mutableStateOf(false) }
    KaiTermTheme(isDark = darkMode) {
        TerminalWorkspaceSupplementaryWindows(terminalState)
        TerminalWorkspaceWindows(terminalState)
        DesktopSurface(modifier = Modifier.fillMaxSize().onGloballyPositioned {
            if (!firstLayoutReported) { firstLayoutReported = true; onFirstLayout() }
        }) {
            val controlsOnLeft = usesCustomWindowChrome && (isMac || settings.windowControlsOnLeft)
            val chromeLayout = if (usesCustomWindowChrome) windowChromeLayout(settings.sidebarOnRight, controlsOnLeft)
            else WindowChromeLayout(0.dp, DesktopDimensions.SpacingXs, DesktopDimensions.SpacingXs)
            val sidebarTopInset = chromeLayout.sidebarTopInset
            val workspaceHeaderModifier = if (settings.sidebarOnRight) {
                Modifier
            } else {
                val sidebarEnd = if (treeVisible) sidebarWidth.dp + 7.dp else DesktopDimensions.CollapsedSidebarWidth + 1.dp
                Modifier.padding(start = sidebarEnd)
            }
            @Composable
            fun Sidebar() {
                ConnectionSidebar(settings, connections, clusters, sidebarActions, treeVisible, terminalState.visibleTabs.isEmpty(), selectedConnection, selectedConnectionUuids, selectedCluster, closedFolders, focusedConnectionUuid, searchRequest, {
                    if (restoreCollapsedTreeAfterSearch) { treeVisible = false; restoreCollapsedTreeAfterSearch = false }
                }, ::toggleFolder,
                    {
                        treeVisible = !treeVisible
                        store.updateCache(mapOf("connection_tree_collapsed" to JsonPrimitive(!treeVisible)))
                    }, ::selectConnection, ::openConnection, { cluster -> selectedConnection = null; selectedConnectionUuids = emptySet(); selectionAnchorUuid = null; selectedCluster = cluster; selectedFolder = null; status = cluster.name }, { action ->
                        status = terminalState.runSidebarAction(action)
                    }, ::footerAction, { settingsCategory = null; openWorkspaceTab("settings") }, ::connectionAction, ::selectedAction, ::folderAction, ::clusterAction, syncReady, syncBusy, syncErrorMessage, aiConfigurations, ::openConnectionWithAi, ::moveConnectionsToFolder, ::moveFolderToFolder,
                    selectedFolder, { path -> selectedConnection = null; selectedConnectionUuids = emptySet(); selectionAnchorUuid = null; selectedCluster = null; selectedFolder = path }, ::setFolderClosed,
                    sidebarTopInset)
            }
            @Composable
            fun WorkspaceContent() {
                @Composable
                fun WorkspacePage(content: @Composable () -> Unit) {
                    Column(Modifier.fillMaxSize()) {
                        Spacer(Modifier.height(DesktopDimensions.TitleBarHeight))
                        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                    }
                }
                val compareTab = terminalState.clusterFileCompareTab(activeWorkspaceTab)
                if (compareTab != null) WorkspacePage { ClusterFileComparePage(terminalState, compareTab) { closeWorkspaceTab(compareTab.id) } }
                else when (activeWorkspaceTab) {
                    "settings" -> if (settingsOpen) WorkspacePage { GlobalSettingsPage(
                        document = document,
                        dataService = dataService,
                        initialCategory = settingsCategory,
                        onSyncStateChange = { syncStateVersion++ },
                        onDocumentChange = { store.saveSettings(it); document = it },
                        onSave = { store.saveSettings(it); document = it; terminalState.refreshActions(it); settingsOpen = false; activeWorkspaceTab = null },
                        onClose = { closeWorkspaceTab("settings") },
                        onDirtyChange = { settingsDirty = it }
                    ) }
                    "tunnels" -> if (tunnelManagerOpen) WorkspacePage { TunnelManagerPage(document, tunnelManager, tunnelStateVersion, onChanged = { tunnelStateVersion++ }, configDirectory = store.configDirectory) }
                    "runbooks" -> if (runbookManagerOpen) WorkspacePage { FleetRunbookPage(document, fleetRunManager, configDirectory = store.configDirectory) }
                    else -> Workspace(terminalState, status, settings.accentColor, window, this@KaiTermApp,
                        chromeLayout.tabStartInset, chromeLayout.tabEndInset,
                        toggleMaximized, sidebarTopInset > 0.dp || settingsOpen || tunnelManagerOpen || runbookManagerOpen || terminalState.clusterFileCompareTabs.isNotEmpty(),
                        usesCustomWindowChrome,
                        Modifier.fillMaxSize())
                }
            }
            Box(Modifier.fillMaxSize()) {
                if (treeVisible) {
                    BoxWithConstraints(Modifier.fillMaxSize().background(DesktopTheme.colorScheme.background)) {
                        key(settings.sidebarOnRight) {
                            val sidebarOnRight = settings.sidebarOnRight
                            val sidebarMinimum = DesktopDimensions.SidebarMinWidth.value
                            val splitRange = (maxWidth.value - sidebarMinimum - 100f - 7f).coerceAtLeast(1f)
                            val initialPosition = ((sidebarWidth - sidebarMinimum) / splitRange).coerceIn(0f, 1f)
                            val splitState = rememberSplitPaneState(if (sidebarOnRight) 1f - initialPosition else initialPosition)
                            LaunchedEffect(maxWidth) {
                                val fraction = ((sidebarWidth - sidebarMinimum) / splitRange).coerceIn(0f, 1f)
                                splitState.positionPercentage = if (sidebarOnRight) 1f - fraction else fraction
                            }
                            LaunchedEffect(splitState.positionPercentage) {
                                val fraction = if (sidebarOnRight) 1f - splitState.positionPercentage else splitState.positionPercentage
                                val width = sidebarMinimum + splitRange * fraction
                                val limitedWidth = normalizeSidebarWidth(width)
                                if (width != limitedWidth) {
                                    val limitedFraction = ((limitedWidth - sidebarMinimum) / splitRange).coerceIn(0f, 1f)
                                    splitState.positionPercentage = if (sidebarOnRight) 1f - limitedFraction else limitedFraction
                                } else sidebarWidth = limitedWidth
                            }
                            LaunchedEffect(sidebarWidth) {
                                delay(250)
                                saveSidebarWidth()
                            }
                            HorizontalSplitPane(splitPaneState = splitState, modifier = Modifier.fillMaxSize()) {
                                first(if (sidebarOnRight) 100.dp else DesktopDimensions.SidebarMinWidth) {
                                    if (sidebarOnRight) WorkspaceContent() else Sidebar()
                                }
                                second(if (sidebarOnRight) DesktopDimensions.SidebarMinWidth else 100.dp) {
                                    if (sidebarOnRight) Sidebar() else WorkspaceContent()
                                }
                                splitter {
                                    visiblePart {
                                        Box(Modifier.width(7.dp).fillMaxHeight().padding(top = sidebarTopInset), contentAlignment = Alignment.Center) {
                                            DesktopVerticalDivider(Modifier.fillMaxHeight().width(1.dp), borderColor)
                                        }
                                    }
                                    handle {
                                        Box(Modifier.markAsHandle().width(12.dp).fillMaxHeight()
                                            .padding(top = sidebarTopInset)
                                            .pointerHoverIcon(PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR))))
                                    }
                                }
                            }
                        }
                    }
                } else Row(Modifier.fillMaxSize().background(DesktopTheme.colorScheme.background)) {
                    if (!settings.sidebarOnRight) {
                        Sidebar()
                        AppVerticalDivider(Modifier.padding(top = sidebarTopInset))
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) { WorkspaceContent() }
                    if (settings.sidebarOnRight) {
                        AppVerticalDivider(Modifier.padding(top = sidebarTopInset))
                        Sidebar()
                    }
                }
                if (sidebarTopInset > 0.dp || settingsOpen || tunnelManagerOpen || runbookManagerOpen || terminalState.clusterFileCompareTabs.isNotEmpty()) {
                    val fixedTabs = buildList {
                        if (settingsOpen) add(FixedWorkspaceTab("settings", "Settings"))
                        if (tunnelManagerOpen) add(FixedWorkspaceTab("tunnels", "Tunnels"))
                        if (runbookManagerOpen) add(FixedWorkspaceTab("runbooks", "Runbooks"))
                        terminalState.clusterFileCompareTabs.forEach { add(FixedWorkspaceTab(it.id, it.title)) }
                    }
                    if (terminalState.tabs.isNotEmpty() || fixedTabs.isNotEmpty()) {
                        TerminalTabStrip(terminalState, settings.accentColor, window, this@KaiTermApp,
                            chromeLayout.tabStartInset, chromeLayout.tabEndInset, toggleMaximized,
                            usesCustomWindowChrome,
                            fixedTabs, activeWorkspaceTab,
                            onFixedTabSelected = { activeWorkspaceTab = it.id },
                            onFixedTabClosed = { closeWorkspaceTab(it.id) },
                            onTerminalTabSelected = { activeWorkspaceTab = null }, modifier = workspaceHeaderModifier)
                    } else {
                        if (usesCustomWindowChrome) WindowDragArea(Modifier.fillMaxWidth().height(DesktopDimensions.TitleBarHeight)
                            .combinedClickable(interactionSource = null, indication = null, onDoubleClick = toggleMaximized, onClick = {}))
                    }
                }
                if (usesCustomWindowChrome && !isMac) WindowControls(
                    controlsOnLeft = controlsOnLeft,
                    onMinimize = minimize,
                    onMaximize = toggleMaximized,
                    onClose = requestClose,
                    modifier = Modifier.align(if (controlsOnLeft) Alignment.TopStart else Alignment.TopEnd)
                )
            }
            if (confirmSettingsClose) {
                TerminalPromptWindow(
                    title = "Discard changes?",
                    message = "Your unsaved settings changes will be lost.",
                    confirmLabel = "Discard",
                    onConfirm = { confirmSettingsClose = false; settingsDirty = false; settingsOpen = false; activeWorkspaceTab = null },
                    onDismiss = { confirmSettingsClose = false }
                )
            }
            if (connectionEditorOpen) {
                ConnectionSettingsDialog(document, editedConnection?.value ?: newConnectionFolder.takeIf(String::isNotBlank)?.let { folder -> buildJsonObject { put("folder", folder) } }, onSave = { value ->
                    val current = (document["connections"] as? JsonArray).orEmpty()
                    val editedUuid = editedConnection?.uuid
                    val updated = JsonArray(if (editedUuid == null || current.none { (it as? JsonObject)?.string("uuid") == editedUuid }) current + value else current.map {
                        if ((it as? JsonObject)?.string("uuid") == editedUuid) value else it
                    })
                    val saved = JsonObject(document + ("connections" to updated))
                    store.saveSettings(saved)
                    document = saved
                    connectionEditorOpen = false
                    editedConnection = null
                    newConnectionFolder = ""
                }, onClose = { connectionEditorOpen = false; editedConnection = null; newConnectionFolder = ""; connectionEditorCategory = "general" }, initialCategory = connectionEditorCategory, onCreateSecret = { secret ->
                    val config = document["config"] as? JsonObject ?: JsonObject(emptyMap())
                    val secrets = (config["encrypted_entities"] as? JsonArray).orEmpty()
                    document = JsonObject(document + ("config" to JsonObject(config + ("encrypted_entities" to JsonArray(listOf(secret) + secrets)))))
                    store.saveSettings(document)
                })
            }
            pendingConnectionDelete?.let { connection ->
                TerminalPromptWindow(
                    title = "Delete connection?",
                    message = "Delete \"${connection.name}\"?",
                    confirmLabel = "Delete",
                    onConfirm = {
                        deleteConnections(listOf(connection))
                        pendingConnectionDelete = null
                    },
                    onDismiss = { pendingConnectionDelete = null }
                )
            }
            pendingConnectionsDelete?.let { items ->
                TerminalPromptWindow(
                    title = "Delete connections?",
                    message = "Delete ${items.size} connection${if (items.size == 1) "" else "s"}? This cannot be undone.",
                    confirmLabel = "Delete",
                    onConfirm = { deleteConnections(items); pendingConnectionsDelete = null },
                    onDismiss = { pendingConnectionsDelete = null }
                )
            }
            renamedFolder?.let { path ->
                FolderRenameDialog(path, onRename = { newName ->
                    val target = path.substringBeforeLast('/', "").let { parent -> listOf(parent, newName).filter(String::isNotBlank).joinToString("/") }
                    val existing = connections.map { it.folder.trim('/') }.any { it == target || it.startsWith("$target/") }
                    if (existing && target != path) pendingFolderMerge = path to target else renameFolder(path, target)
                    renamedFolder = null
                }, onClose = { renamedFolder = null })
            }
            pendingSplitName?.let { prompt ->
                SplitNameDialog(prompt, terminalState.clusterNames(), onConfirm = { name ->
                    if (prompt.cluster) openConnections(prompt.items, "split", name) else openConnections(prompt.items, "split", splitTitle = name)
                    pendingSplitName = null
                }, onClose = { pendingSplitName = null })
            }
            pendingFolderMerge?.let { (source, target) ->
                CompactAlertDialog(
                    onDismissRequest = { pendingFolderMerge = null },
                    title = { Text("Merge folders?") },
                    text = { Text("A folder named \"${target.substringAfterLast('/')}\" already exists here. Merge \"$source\" into \"$target\"?") },
                    confirmButton = { TextButton(onClick = { renameFolder(source, target); pendingFolderMerge = null }) { Text("Merge") } },
                    dismissButton = { TextButton(onClick = { pendingFolderMerge = null }) { Text("Cancel") } }
                )
            }
            bulkEdit?.let { (title, uuids) ->
                BulkConnectionEditDialog(document, title, uuids.size, onSave = { field, value ->
                    val selected = uuids.toSet()
                    val updated = (document["connections"] as? JsonArray).orEmpty().map { element ->
                        val connection = element as? JsonObject ?: return@map element
                        if (connection.string("uuid") !in selected) connection else {
                            var changed = JsonObject(connection + (field to value))
                            if (field == "identity_uuid" && value !is JsonNull) changed = JsonObject(changed + mapOf(
                                "auth_user" to JsonPrimitive(""), "auth_password" to JsonNull,
                                "auth_private_key" to JsonNull, "auth_key_passphrase" to JsonNull
                            ))
                            changed
                        }
                    }
                    val saved = JsonObject(document + ("connections" to JsonArray(updated)))
                    store.saveSettings(saved)
                    document = saved
                    bulkEdit = null
                }, onClose = { bulkEdit = null })
            }
            if (clusterEditorOpen) ClusterSettingsDialog(document, editedCluster, onSave = { value ->
                val current = (document["clusters"] as? JsonArray).orEmpty()
                val editedUuid = editedCluster?.uuid
                val updated = JsonArray(if (editedUuid == null || current.none { (it as? JsonObject)?.string("uuid") == editedUuid }) current + value else current.map { if ((it as? JsonObject)?.string("uuid") == editedUuid) value else it })
                val saved = JsonObject(document + ("clusters" to updated))
                store.saveSettings(saved)
                document = saved
                if (selectedCluster?.uuid == editedUuid) selectedCluster = document.clusters().firstOrNull { it.uuid == value.string("uuid") }
                clusterEditorOpen = false
                editedCluster = null
            }, onClose = { clusterEditorOpen = false; editedCluster = null })
            pendingClusterDelete?.let { cluster ->
                CompactAlertDialog(onDismissRequest = { pendingClusterDelete = null }, title = { Text("Delete cluster?") }, text = { Text("Delete \"${cluster.name}\"?") },
                    confirmButton = { TextButton(onClick = {
                        document = JsonObject(document + ("clusters" to JsonArray((document["clusters"] as? JsonArray).orEmpty().filterNot { (it as? JsonObject)?.string("uuid") == cluster.uuid })))
                        store.saveSettings(document)
                        if (selectedCluster?.uuid == cluster.uuid) selectedCluster = null
                        pendingClusterDelete = null
                    }) { Text("Delete", color = DesktopTheme.colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { pendingClusterDelete = null }) { Text("Cancel") } })
            }
            syncConflictMessage?.let { message ->
                CompactAlertDialog(
                    onDismissRequest = { },
                    title = { Text("Cloud sync conflict") },
                    text = { Text("$message Choose which copy of your settings to keep.") },
                    confirmButton = {
                        Button(onClick = {
                            syncConflictMessage = null
                            scope.launch {
                                syncBusy = true
                                runCatching { dataService.download("", document, store::saveSettings) }
                                    .onSuccess { downloaded ->
                                        document = downloaded
                                        status = "Cloud settings downloaded."
                                    }
                                    .onFailure { status = it.message ?: "Cloud sync failed." }
                                syncBusy = false
                                syncStateVersion++
                            }
                        }) { Text("Download Cloud") }
                    },
                    dismissButton = {
                        OutlinedButton(onClick = {
                            syncConflictMessage = null
                            scope.launch {
                                syncBusy = true
                                runCatching { dataService.upload(document, "", force = true) }
                                    .onSuccess { status = "Local settings uploaded." }
                                    .onFailure { status = it.message ?: "Cloud sync failed." }
                                syncBusy = false
                                syncStateVersion++
                            }
                        }) { Text("Upload Local") }
                    }
                )
            }
            if (quitConfirmation) {
                TerminalPromptWindow(
                    title = "Quit KaiTerm?",
                    message = "This will close all active terminal sessions.",
                    confirmLabel = "Quit",
                    onConfirm = {
                        if (dontAskQuitAgain) store.updateCache(mapOf("skip_quit_confirmation" to JsonPrimitive(true)))
                        exitApplication()
                    },
                    onDismiss = { quitConfirmation = false },
                    checkboxLabel = "Don't ask again",
                    checked = dontAskQuitAgain,
                    onCheckedChange = { dontAskQuitAgain = it }
                )
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun ConnectionSidebar(
    settings: DesktopSettings,
    connections: List<DesktopConnection>,
    clusters: List<DesktopCluster>,
    sidebarActions: List<DesktopAction>,
    visible: Boolean,
    focusTreeOnEmptyWorkspace: Boolean,
    selected: DesktopConnection?,
    selectedUuids: Set<String>,
    selectedCluster: DesktopCluster?,
    closedFolders: Map<String, Boolean>,
    focusedConnectionUuid: String?,
    searchRequest: Int,
    onSearchDismiss: () -> Unit,
    onToggleFolder: (String) -> Unit,
    onToggle: () -> Unit,
    onSelect: (DesktopConnection, Boolean, Boolean, Boolean, List<String>) -> Unit,
    onOpen: (DesktopConnection) -> Unit,
    onSelectCluster: (DesktopCluster) -> Unit,
    onSidebarAction: (DesktopAction) -> Unit,
    onAction: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onConnectionAction: (String, DesktopConnection) -> Unit,
    onSelectedAction: (String) -> Unit,
    onFolderAction: (String, String) -> Unit,
    onClusterAction: (String, DesktopCluster) -> Unit,
    syncReady: Boolean,
    syncBusy: Boolean,
    syncErrorMessage: String?,
    aiConfigurations: List<JsonObject> = emptyList(),
    onOpenWithAi: (DesktopConnection, JsonObject) -> Unit = { _, _ -> },
    onMoveConnectionsToFolder: (Set<String>, String) -> Unit = { _, _ -> },
    onMoveFolderToFolder: (String, String) -> Unit = { _, _ -> },
    selectedFolder: String? = null,
    onSelectFolder: (String) -> Unit = {},
    onSetFolderClosed: (String, Boolean) -> Unit = { _, _ -> },
    topInset: Dp = 0.dp
) {
    var query by remember { mutableStateOf("") }
    var searchVisible by remember { mutableStateOf(false) }
    var scrollSignal by remember { mutableStateOf(0) }
    var anyContextMenuOpen by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    val treeFocusRequester = remember { FocusRequester() }
    // A click on a row moves focus around inside the sidebar; that must not count as leaving the search, or the filter and
    // the sidebar close before a double click can open the connection.
    var lastSidebarPressAt by remember { mutableStateOf(0L) }
    fun closeSearch() {
        if (!searchVisible) return
        scrollSignal++
        query = ""
        searchVisible = false
        onSearchDismiss()
    }
    LaunchedEffect(focusTreeOnEmptyWorkspace, visible) {
        if (focusTreeOnEmptyWorkspace && visible) treeFocusRequester.requestFocus()
    }
    LaunchedEffect(searchVisible) { if (searchVisible) searchFocusRequester.requestFocus() }
    LaunchedEffect(anyContextMenuOpen) { if (!anyContextMenuOpen && searchVisible) searchFocusRequester.requestFocus() }
    LaunchedEffect(focusedConnectionUuid) {
        if (focusedConnectionUuid != null) closeSearch()
    }
    LaunchedEffect(searchRequest) {
        if (searchRequest > 0) { if (searchVisible) searchFocusRequester.requestFocus() else searchVisible = true }
    }
    val filteredConnections = remember(connections, query) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) connections else connections.filter { matchesConnection(it.value, needle) }
    }
    val filteredClusters = remember(clusters, connections, query) {
        val needle = query.trim().lowercase()
        val all = connections.map(DesktopConnection::value)
        if (needle.isEmpty()) clusters else clusters.filter { cluster ->
            matchesCluster(buildJsonObject {
                put("name", cluster.name); put("open_mode", cluster.openMode)
                put("connection_uuids", JsonArray(cluster.connectionUuids.map(::JsonPrimitive))); put("folder_paths", JsonArray(cluster.folderPaths.map(::JsonPrimitive)))
            }, all, needle)
        }
    }
    val visibleSidebarActions = if (query.isBlank()) sidebarActions else emptyList()
    val treeClosedFolders = if (query.isBlank()) closedFolders else emptyMap()
    val navigationItems = visibleTreeNavItems(filteredConnections, treeClosedFolders, query.isNotBlank()) +
        if (treeClosedFolders["clusters"] == true) emptyList() else filteredClusters.sortedBy { it.name.lowercase() }.map { "cluster:${it.uuid}" }

    // Search results in the order the tree draws them -- not the saved order of the connections list.
    val treeOrderedUuids = visibleConnectionUuids(filteredConnections, treeClosedFolders)
    LaunchedEffect(query) {
        if (query.isNotBlank()) {
            treeOrderedUuids.firstOrNull()?.let { first -> filteredConnections.firstOrNull { it.uuid == first } }
                ?.let { onSelect(it, false, false, false, treeOrderedUuids) }
                ?: filteredClusters.firstOrNull()?.let(onSelectCluster)
        }
    }

    fun currentNavKey(): String? = selected?.let { "connection:${it.uuid}" }
        ?: selectedFolder?.let { "folder:$it" }
        ?: selectedCluster?.let { "cluster:${it.uuid}" }

    fun selectNavItem(target: String) {
        when {
            target.startsWith("connection:") -> filteredConnections.firstOrNull { target == "connection:${it.uuid}" }
                ?.let { onSelect(it, false, false, false, treeOrderedUuids) }
            target.startsWith("folder:") -> onSelectFolder(target.removePrefix("folder:"))
            target.startsWith("cluster:") -> filteredClusters.firstOrNull { target == "cluster:${it.uuid}" }?.let(onSelectCluster)
        }
    }

    fun moveSelection(direction: Int) {
        if (navigationItems.isEmpty()) return
        val currentIndex = navigationItems.indexOf(currentNavKey())
        val nextIndex = if (currentIndex < 0) {
            if (direction > 0) 0 else navigationItems.lastIndex
        } else {
            (currentIndex + direction + navigationItems.size) % navigationItems.size
        }
        selectNavItem(navigationItems[nextIndex])
    }

    fun openSearchSelection() {
        val target = currentNavKey()?.takeIf(navigationItems::contains) ?: navigationItems.firstOrNull()
        when {
            target?.startsWith("connection:") == true ->
                filteredConnections.firstOrNull { target == "connection:${it.uuid}" }?.let(onOpen)
            target?.startsWith("folder:") == true -> onSelectFolder(target.removePrefix("folder:"))
            target != null -> filteredClusters.firstOrNull { target == "cluster:${it.uuid}" }?.let { onClusterAction("start", it) }
        }
        closeSearch()
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .then(if (visible) Modifier.fillMaxWidth() else Modifier.width(DesktopDimensions.CollapsedSidebarWidth))
            .padding(top = topInset)
            .background(DesktopTheme.colorScheme.surfaceContainer)
            .padding(DesktopDimensions.SpacingXs)
            .focusRequester(treeFocusRequester)
            .focusable()
            .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { lastSidebarPressAt = System.currentTimeMillis() }
            .onFocusChanged { state ->
                if (!state.hasFocus && !anyContextMenuOpen) {
                    // Focus moving around inside the sidebar after a row click is not leaving it; rows request focus themselves.
                    if (System.currentTimeMillis() - lastSidebarPressAt > 500) {
                        closeSearch()
                        connections.firstOrNull { it.uuid == focusedConnectionUuid }
                            ?.let { onSelect(it, false, false, false, treeOrderedUuids) }
                    }
                }
            }
            .onPreviewKeyEvent { event ->
                if (!visible || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (searchVisible) {
                    if (event.key == Key.Escape) { closeSearch(); return@onPreviewKeyEvent true }
                    return@onPreviewKeyEvent false
                }
                when (event.key) {
                    Key.DirectionDown -> { moveSelection(1); true }
                    Key.DirectionUp -> { moveSelection(-1); true }
                    Key.DirectionRight -> selectedFolder?.let { onSetFolderClosed(it, false); true } ?: false
                    Key.DirectionLeft -> selectedFolder?.let { onSetFolderClosed(it, true); true } ?: false
                    else -> {
                        val character = event.utf16CodePoint.toChar()
                        if (!event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && character != AwtKeyEvent.CHAR_UNDEFINED &&
                            !character.isISOControl() && !character.isWhitespace()) {
                            query += character
                            searchVisible = true
                            true
                        } else false
                    }
                }
            }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (!visible) Arrangement.Center else if (settings.sidebarOnRight) Arrangement.Start else Arrangement.End
        ) {
            val collapseIcon = if (settings.sidebarOnRight) phosphorIcon("caret-right") else phosphorIcon("caret-left")
            val expandIcon = if (settings.sidebarOnRight) phosphorIcon("caret-left") else phosphorIcon("caret-right")
            SidebarActionButton(
                icon = if (visible) collapseIcon else expandIcon,
                label = if (visible) "Collapse connection tree" else "Expand connection tree",
                onClick = onToggle
            )
        }

        if (visible) {
            if (searchVisible) {
                DesktopSearchField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth()
                        .padding(top = DesktopDimensions.SpacingXs, bottom = DesktopDimensions.SpacingSm),
                    fieldModifier = Modifier.focusRequester(searchFocusRequester)
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.Enter -> { openSearchSelection(); true }
                                Key.Escape -> { closeSearch(); true }
                                Key.DirectionDown -> { moveSelection(1); true }
                                Key.DirectionUp -> { moveSelection(-1); true }
                                else -> false
                            }
                        },
                    placeholder = { Text("Search connections", fontSize = 14.sp) },
                    leadingIcon = { Icon(phosphorIcon("magnifying-glass"), null, Modifier.size(DesktopDimensions.SmallIconSize), tint = mutedTextColor) },
                    selectAllRequest = searchRequest
                )
            }

            if (filteredConnections.isEmpty() && filteredClusters.isEmpty() && visibleSidebarActions.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        if (query.isBlank()) "No saved connections" else "No matching connections",
                        color = mutedTextColor,
                        fontSize = 12.sp
                    )
                }
            } else {
                ConnectionTree(filteredConnections, filteredClusters, visibleSidebarActions, settings, selected, selectedUuids, selectedCluster, treeClosedFolders, onToggleFolder, { connection, range, toggle, context, visibleUuids ->
                    treeFocusRequester.requestFocus()
                    onSelect(connection, range, toggle, context, visibleUuids)
                }, onOpen, { cluster ->
                    treeFocusRequester.requestFocus()
                    onSelectCluster(cluster)
                }, onSidebarAction, onConnectionAction, onSelectedAction, onFolderAction, onClusterAction, Modifier.weight(1f), aiConfigurations, onOpenWithAi, onMoveConnectionsToFolder, onMoveFolderToFolder, scrollSignal, { anyContextMenuOpen = it },
                    selectedFolder, { path -> treeFocusRequester.requestFocus(); onSelectFolder(path) })
            }
            if (selectedUuids.size > 1) Text("${selectedUuids.size} selected", color = mutedTextColor, fontSize = 11.sp, modifier = Modifier.padding(top = DesktopDimensions.SpacingXs))
            DesktopHorizontalDivider(color = borderColor, modifier = Modifier.padding(top = 8.dp))
        } else {
            CollapsedSidebarActions(sidebarActions, settings.accentColor, onSidebarAction)
            Spacer(Modifier.weight(1f))
        }
        SidebarActions(visible, settings.sidebarOnRight, onAction, onOpenSettings, syncReady, syncBusy, syncErrorMessage)
    }
}


@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun ConnectionRow(
    connection: DesktopConnection,
    settings: DesktopSettings,
    selected: Boolean,
    onClick: (range: Boolean, toggle: Boolean, context: Boolean) -> Unit,
    onOpen: () -> Unit,
    onAction: (String) -> Unit,
    onSelectedAction: (String) -> Unit,
    selectedCount: Int,
    aiConfigurations: List<JsonObject> = emptyList(),
    onOpenWithAi: (JsonObject) -> Unit = {},
    isDragging: Boolean = false,
    isDropTarget: Boolean = false,
    dragModifier: Modifier = Modifier,
    scrollSignal: Int = 0,
    onMenuOpenChanged: (Boolean) -> Unit = {}
) {
    var menuOpen by remember { mutableStateOf(false) }
    var rangeAtPress by remember(connection.uuid) { mutableStateOf(false) }
    var toggleAtPress by remember(connection.uuid) { mutableStateOf(false) }
    // pointerInput keeps its first handler until its key changes, so the gestures read the latest callbacks through state.
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnOpen by rememberUpdatedState(onOpen)
    fun setMenuOpen(open: Boolean) { menuOpen = open; onMenuOpenChanged(open) }
    LaunchedEffect(Automation.requestedMenu) {
        if (Automation.requestedMenu == "connection:${connection.uuid}") { Automation.requestedMenu = null; setMenuOpen(true) }
    }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(selected, scrollSignal) { if (selected) bringIntoViewRequester.bringIntoView() }
    Box {
      Row(
          modifier = Modifier
              .fillMaxWidth()
              .alpha(if (isDragging) 0.4f else 1f)
              .then(dragModifier)
              .bringIntoViewRequester(bringIntoViewRequester)
              .automationTarget("connection:${connection.uuid}")
              .background(if (isDropTarget) settings.accentColor.copy(alpha = 0.35f) else if (selected) settings.accentColor.copy(alpha = 0.18f) else Color.Transparent, DesktopShapes.Small)
              .onPointerEvent(PointerEventType.Press) { event ->
                  if (event.buttons.isSecondaryPressed) {
                      setMenuOpen(true)
                      onClick(false, false, true)
                  } else {
                      rangeAtPress = event.keyboardModifiers.isPointerShiftPressed
                      toggleAtPress = event.keyboardModifiers.isPointerCtrlPressed || event.keyboardModifiers.isPointerMetaPressed
                  }
              }
              .pointerInput(connection.uuid) {
                  detectTapGestures(
                      onPress = { if (tryAwaitRelease()) currentOnClick(rangeAtPress, toggleAtPress, false) },
                      onDoubleTap = { currentOnOpen() }
                  )
              }
              .heightIn(min = DesktopDimensions.TreeRowHeight)
              .padding(horizontal = DesktopDimensions.SpacingSm, vertical = DesktopDimensions.SpacingXs),
          verticalAlignment = Alignment.CenterVertically
      ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                connection.name,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp
            )
            if (settings.showConnectionHost && connection.host.isNotBlank()) {
                Text(" · ${displayHost(connection.host)}${if (connection.host.split(',').count { it.isNotBlank() } > 1) " +" else ""}", color = mutedTextColor, fontSize = 10.sp)
            }
        }
        if (settings.showConnectionType) {
            Text(
                connection.type.uppercase(),
                color = if (settings.treeColorsEnabled) settings.protocolColor(connection.type) else mutedTextColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
      }
      DesktopContextMenu(menuOpen, { setMenuOpen(false) }) {
          fun DesktopContextMenuScope.actionItem(label: String, action: String, danger: Boolean = false) =
              item(label, danger = danger) { setMenuOpen(false); onAction(action) }
          fun DesktopContextMenuScope.selectedItem(label: String, action: String, danger: Boolean = false) =
              item(label, danger = danger) { setMenuOpen(false); onSelectedAction(action) }
          if (selectedCount > 1 && selected) {
              submenu("Open all ($selectedCount)") {
                  selectedItem("Split tab", "open_split")
                  selectedItem("Separate tabs", "open_tabs")
              }
              submenu("Open as cluster ($selectedCount)") {
                  selectedItem("Split tab", "cluster_split")
                  selectedItem("Separate tabs", "cluster_tabs")
              }
              selectedItem("Bulk edit connections... ($selectedCount)", "bulk")
              separator()
              selectedItem("Delete selected connections... ($selectedCount)", "delete", danger = true)
              return@DesktopContextMenu
          }
          actionItem("Start", "start")
          if (connection.type == "ssh") actionItem("Open as SFTP", "sftp")
          if (connection.type == "ssh" && aiConfigurations.isNotEmpty()) {
              submenu("Open with AI") {
                  aiConfigurations.forEach { configuration ->
                      item(configuration.string("name").ifBlank { "AI" }) {
                          setMenuOpen(false)
                          onOpenWithAi(configuration)
                      }
                  }
              }
          }
          separator()
          actionItem("Edit", "edit")
          actionItem("Clone", "clone")
          separator()
          actionItem("Delete", "delete", danger = true)
      }
    }
}

private sealed class TreeDragItem {
    data class Conn(val uuids: Set<String>) : TreeDragItem()
    data class Fold(val path: String) : TreeDragItem()
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun ConnectionTree(
    connections: List<DesktopConnection>,
    clusters: List<DesktopCluster>,
    sidebarActions: List<DesktopAction>,
    settings: DesktopSettings,
    selected: DesktopConnection?,
    selectedUuids: Set<String>,
    selectedCluster: DesktopCluster?,
    closedFolders: Map<String, Boolean>,
    onToggleFolder: (String) -> Unit,
    onSelect: (DesktopConnection, Boolean, Boolean, Boolean, List<String>) -> Unit,
    onOpen: (DesktopConnection) -> Unit,
    onSelectCluster: (DesktopCluster) -> Unit,
    onSidebarAction: (DesktopAction) -> Unit,
    onConnectionAction: (String, DesktopConnection) -> Unit,
    onSelectedAction: (String) -> Unit,
    onFolderAction: (String, String) -> Unit,
    onClusterAction: (String, DesktopCluster) -> Unit,
    modifier: Modifier = Modifier,
    aiConfigurations: List<JsonObject> = emptyList(),
    onOpenWithAi: (DesktopConnection, JsonObject) -> Unit = { _, _ -> },
    onMoveConnectionsToFolder: (Set<String>, String) -> Unit = { _, _ -> },
    onMoveFolderToFolder: (String, String) -> Unit = { _, _ -> },
    scrollSignal: Int = 0,
    onAnyContextMenuOpenChanged: (Boolean) -> Unit = {},
    selectedFolder: String? = null,
    onSelectFolder: (String) -> Unit = {}
) {
    val openMenuKeys = remember { mutableStateSetOf<String>() }
    fun setMenuOpen(key: String, open: Boolean) {
        if (open) openMenuKeys.add(key) else openMenuKeys.remove(key)
        onAnyContextMenuOpenChanged(openMenuKeys.isNotEmpty())
    }

    var dragItem by remember { mutableStateOf<TreeDragItem?>(null) }
    var dragTargetFolder by remember { mutableStateOf<String?>(null) }
    var dragTargetConnection by remember { mutableStateOf<String?>(null) }
    var dragPosition by remember { mutableStateOf<Offset?>(null) }
    var treeOrigin by remember { mutableStateOf(Offset.Zero) }
    val folderBounds = remember { mutableStateMapOf<String, Rect>() }
    val connectionBounds = remember { mutableStateMapOf<String, Rect>() }
    val dragShadowOffset = with(LocalDensity.current) { 12.dp.toPx() }

    fun isValidFolderDrop(target: String): Boolean = when (val item = dragItem) {
        null -> false
        is TreeDragItem.Conn -> true
        is TreeDragItem.Fold -> {
            val source = item.path.trim('/')
            val t = target.trim('/')
            t != source && !t.startsWith("$source/")
        }
    }

    fun updateDragTarget(pointInWindow: Offset) {
        val draggedUuids = (dragItem as? TreeDragItem.Conn)?.uuids ?: emptySet()
        val connection = connectionBounds.entries.firstOrNull { it.key !in draggedUuids && it.value.contains(pointInWindow) }
            ?.key?.let { uuid -> connections.firstOrNull { it.uuid == uuid } }
        val connectionFolder = connection?.folder?.trim('/')?.takeIf(::isValidFolderDrop)
        dragTargetConnection = connection?.uuid?.takeIf { connectionFolder != null }
        val candidate = folderBounds.entries.filter { it.value.contains(pointInWindow) }
            .minByOrNull { it.value.width * it.value.height }?.key
        dragTargetFolder = connectionFolder ?: candidate?.takeIf(::isValidFolderDrop)
    }

    fun finishDrag() {
        val target = dragTargetFolder
        when (val item = dragItem) {
            null -> {}
            is TreeDragItem.Conn -> if (target != null) onMoveConnectionsToFolder(item.uuids, target)
            is TreeDragItem.Fold -> if (target != null) onMoveFolderToFolder(item.path, target)
        }
        dragItem = null
        dragTargetFolder = null
        dragTargetConnection = null
        dragPosition = null
    }

    fun Modifier.treeDragSource(item: TreeDragItem, origin: () -> Offset) = this.pointerInput(item) {
        detectDragGestures(
            onDragStart = { start ->
                dragItem = item
                dragPosition = origin() + start
            },
            onDrag = { change, _ ->
                change.consume()
                val position = origin() + change.position
                dragPosition = position
                updateDragTarget(position)
            },
            onDragEnd = ::finishDrag,
            onDragCancel = { dragItem = null; dragTargetFolder = null; dragTargetConnection = null; dragPosition = null }
        )
    }

    fun children(parent: String): List<String> = connections.mapNotNull { connection ->
        val folder = connection.folder.trim('/').takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (parent.isBlank()) folder.substringBefore('/')
        else if (folder.startsWith("$parent/")) folder.removePrefix("$parent/").substringBefore('/').let { "$parent/$it" }
        else null
    }.distinct().sortedBy { it.lowercase() }

    val visibleUuids = visibleConnectionUuids(connections, closedFolders)

    @Composable
    fun DraggableConnectionRow(connection: DesktopConnection) {
        var origin by remember(connection.uuid) { mutableStateOf(Offset.Zero) }
        DisposableEffect(connection.uuid) { onDispose { connectionBounds.remove(connection.uuid) } }
        ConnectionRow(
            connection, settings, connection.uuid in selectedUuids,
            { range, toggle, context -> onSelect(connection, range, toggle, context, visibleUuids) },
            { onOpen(connection) }, { onConnectionAction(it, connection) }, onSelectedAction, selectedUuids.size,
            aiConfigurations, { onOpenWithAi(connection, it) },
            isDragging = (dragItem as? TreeDragItem.Conn)?.uuids?.contains(connection.uuid) == true,
            isDropTarget = dragTargetConnection == connection.uuid,
            dragModifier = Modifier.onGloballyPositioned { origin = it.positionInWindow(); connectionBounds[connection.uuid] = it.boundsInWindow() }
                .treeDragSource(TreeDragItem.Conn(if (connection.uuid in selectedUuids) selectedUuids else setOf(connection.uuid))) { origin },
            scrollSignal = scrollSignal,
            onMenuOpenChanged = { open -> setMenuOpen("connection:${connection.uuid}", open) }
        )
    }

    @Composable
    fun Folder(path: String, depth: Int) {
        val closed = closedFolders[path] == true
        var menuOpen by remember(path) { mutableStateOf(false) }
        val backgroundColor by animateColorAsState(
            if (dragTargetFolder == path) settings.accentColor.copy(alpha = 0.35f)
            else if (selectedFolder == path) settings.accentColor.copy(alpha = 0.18f) else Color.Transparent,
            label = "folder background"
        )
        fun setFolderMenuOpen(open: Boolean) { menuOpen = open; setMenuOpen("folder:$path", open) }
        LaunchedEffect(Automation.requestedMenu) {
            if (Automation.requestedMenu == "folder:$path") { Automation.requestedMenu = null; setFolderMenuOpen(true) }
        }
        var headerOrigin by remember(path) { mutableStateOf(Offset.Zero) }
        val folderBringIntoViewRequester = remember(path) { BringIntoViewRequester() }
        DisposableEffect(path) { onDispose { folderBounds.remove(path) } }
        LaunchedEffect(path, selectedFolder == path, scrollSignal) { if (selectedFolder == path) folderBringIntoViewRequester.bringIntoView() }
        Column {
        Box {
        Row(
            Modifier.fillMaxWidth()
                .alpha(if (dragItem == TreeDragItem.Fold(path)) 0.4f else 1f)
                .bringIntoViewRequester(folderBringIntoViewRequester)
                .background(backgroundColor, DesktopShapes.Small)
                .onGloballyPositioned {
                    headerOrigin = it.positionInWindow()
                    folderBounds[path] = it.boundsInWindow()
                }
                .automationTarget("folder:$path")
                .treeDragSource(TreeDragItem.Fold(path)) { headerOrigin }
                .onPointerEvent(PointerEventType.Press) { event -> if (event.buttons.isSecondaryPressed) setFolderMenuOpen(true) }
                .clickable { onSelectFolder(path); onToggleFolder(path) }
                .heightIn(min = DesktopDimensions.TreeRowHeight)
                .padding(start = (6 + depth * 14).dp, top = DesktopDimensions.SpacingXs, bottom = DesktopDimensions.SpacingXs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(if (closed) phosphorIcon("caret-right") else phosphorIcon("caret-down"), null, Modifier.size(DesktopDimensions.SmallIconSize), tint = mutedTextColor)
            Text(path.substringAfterLast('/'), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 5.dp))
        }
        val count = connectionsInFolder(connections, path).size
        DesktopContextMenu(menuOpen, { setFolderMenuOpen(false) }) {
            fun DesktopContextMenuScope.actionItem(label: String, action: String, danger: Boolean = false) =
                item(label, danger = danger) { setFolderMenuOpen(false); onFolderAction(action, path) }
            actionItem("Add connection", "add")
            actionItem("Rename folder", "rename")
            submenu("Open all ($count)") {
                actionItem("Split tab", "open_split")
                actionItem("Separate tabs", "open_tabs")
            }
            submenu("Open as cluster ($count)") {
                actionItem("Split tab", "cluster_split")
                actionItem("Separate tabs", "cluster_tabs")
            }
            actionItem("Bulk edit connections... ($count)", "bulk")
            separator()
            actionItem("Delete all connections... ($count)", "delete", danger = true)
        }
        }
        if (!closed) {
            connections.filter { it.folder.trim('/') == path }.sortedBy { it.name.lowercase() }.forEach { connection ->
                Box(Modifier.padding(start = ((depth + 1) * 14).dp)) {
                    DraggableConnectionRow(connection)
                }
            }
            children(path).forEach { Folder(it, depth + 1) }
        }
        }
    }

    Box(modifier.fillMaxSize().onGloballyPositioned { treeOrigin = it.positionInWindow() }) {
    Column(Modifier.fillMaxSize()) {
        SidebarActionList(sidebarActions, settings.accentColor, onSidebarAction)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            connections.filter { it.folder.isBlank() }.sortedBy { it.name.lowercase() }.forEach { connection ->
                DraggableConnectionRow(connection)
            }
            children("").forEach { Folder(it, 0) }
            if (clusters.isNotEmpty()) {
                val closed = closedFolders["clusters"] == true
                Row(Modifier.fillMaxWidth().clickable { onToggleFolder("clusters") }.heightIn(min = DesktopDimensions.TreeRowHeight).padding(start = 6.dp, top = DesktopDimensions.SpacingXs, bottom = DesktopDimensions.SpacingXs), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (closed) phosphorIcon("caret-right") else phosphorIcon("caret-down"), null, Modifier.size(DesktopDimensions.SmallIconSize), tint = mutedTextColor)
                    Text("Clusters", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 5.dp))
                }
                if (!closed) clusters.sortedBy { it.name.lowercase() }.forEach { cluster ->
                    var menuOpen by remember(cluster.uuid) { mutableStateOf(false) }
                    fun setClusterMenuOpen(open: Boolean) { menuOpen = open; setMenuOpen("cluster:${cluster.uuid}", open) }
                    val currentCluster by rememberUpdatedState(cluster)
                    val currentOnSelectCluster by rememberUpdatedState(onSelectCluster)
                    val currentOnClusterAction by rememberUpdatedState(onClusterAction)
                    Box {
                    Row(Modifier.fillMaxWidth().automationTarget("cluster:${cluster.uuid}").background(if (selectedCluster?.uuid == cluster.uuid) settings.accentColor.copy(alpha = 0.18f) else Color.Transparent, DesktopShapes.Small)
                        .pointerInput(cluster.uuid) { detectTapGestures(onPress = { currentOnSelectCluster(currentCluster) }, onDoubleTap = { currentOnClusterAction("start", currentCluster) }) }
                        .pointerInput(cluster.uuid) { awaitPointerEventScope { while (true) { if (awaitPointerEvent().buttons.isSecondaryPressed) { setClusterMenuOpen(true); currentOnSelectCluster(currentCluster) } } } }
                        .heightIn(min = DesktopDimensions.TreeRowHeight).padding(start = 28.dp, end = 8.dp, top = DesktopDimensions.SpacingXs, bottom = DesktopDimensions.SpacingXs), verticalAlignment = Alignment.CenterVertically) {
                        Text(cluster.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                        Text("CLUSTER", color = if (settings.treeColorsEnabled) settings.clusterColor else mutedTextColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    DesktopContextMenu(menuOpen, { setClusterMenuOpen(false) }) {
                        item("Start") { setClusterMenuOpen(false); onClusterAction("start", cluster) }
                        item("Edit") { setClusterMenuOpen(false); onClusterAction("edit", cluster) }
                        item("Clone") { setClusterMenuOpen(false); onClusterAction("clone", cluster) }
                        item("Delete", danger = true) { setClusterMenuOpen(false); onClusterAction("delete", cluster) }
                    }
                    }
                }
            }
        }
        if (dragItem != null) {
            DisposableEffect(Unit) { onDispose { folderBounds.remove("") } }
            Box(
                Modifier.fillMaxWidth()
                    .background(if (dragTargetFolder == "") settings.accentColor.copy(alpha = 0.35f) else settings.accentColor.copy(alpha = 0.10f), DesktopShapes.Small)
                    .onGloballyPositioned { folderBounds[""] = it.boundsInWindow() }
                    .padding(DesktopDimensions.SpacingSm),
                contentAlignment = Alignment.Center
            ) {
                Text("Move to root", fontSize = 12.sp)
            }
        }
    }
    val draggedConnections = (dragItem as? TreeDragItem.Conn)?.uuids ?: emptySet()
    dragPosition?.let { position ->
        DesktopSurface(
            Modifier.offset {
                IntOffset(
                    (position.x - treeOrigin.x + dragShadowOffset).roundToInt(),
                    (position.y - treeOrigin.y + dragShadowOffset).roundToInt()
                )
            }.zIndex(1f).shadow(8.dp, DesktopShapes.Small),
            shape = DesktopShapes.Small,
            color = DesktopTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, DesktopTheme.colorScheme.outline)
        ) {
            Text(
                when (val item = dragItem) {
                    is TreeDragItem.Fold -> "Move ${item.path.substringAfterLast('/')}"
                    else -> if (draggedConnections.size == 1) "Move connection" else "Move ${draggedConnections.size} connections"
                },
                modifier = Modifier.padding(horizontal = DesktopDimensions.SpacingSm, vertical = DesktopDimensions.SpacingXs),
                fontSize = 12.sp
            )
        }
    }
    }
}

@Composable
private fun SidebarActionList(
    actions: List<DesktopAction>,
    accentColor: Color,
    onSidebarAction: (DesktopAction) -> Unit
) {
    if (actions.isEmpty()) return
    actions.forEach { action ->
        Row(Modifier.fillMaxWidth().clickable { onSidebarAction(action) }.heightIn(min = DesktopDimensions.TreeRowHeight).padding(start = 10.dp, end = 8.dp, top = DesktopDimensions.SpacingXs, bottom = DesktopDimensions.SpacingXs), verticalAlignment = Alignment.CenterVertically) {
            PhosphorActionIcon(action.icon, accentColor, Modifier.size(DesktopDimensions.SmallIconSize))
            Text(action.label, Modifier.weight(1f).padding(start = 7.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
        }
    }
    DesktopHorizontalDivider(color = borderColor, modifier = Modifier.padding(vertical = 5.dp))
}

@Composable
private fun CollapsedSidebarActions(actions: List<DesktopAction>, accentColor: Color, onSidebarAction: (DesktopAction) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        actions.take(10).forEach { action ->
            PhosphorSidebarActionButton(action, accentColor) { onSidebarAction(action) }
        }
    }
}

@Composable
@Suppress("DEPRECATION")
private fun PhosphorActionIcon(icon: String, tint: Color, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Icon(
        phosphorIcon(icon),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier
    )
}

@Composable
private fun PhosphorSidebarActionButton(action: DesktopAction, accentColor: Color, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        focusable = false,
        shape = DesktopShapes.Small,
        modifier = Modifier.size(DesktopDimensions.CompactControlHeight)
            .background(accentColor.copy(alpha = 0.10f), DesktopShapes.Small)
            .border(1.dp, DesktopTheme.colorScheme.outline, DesktopShapes.Small)
    ) {
        PhosphorActionIcon(action.icon, accentColor, Modifier.size(16.dp), action.label)
    }
}

@Composable
private fun SidebarActions(expanded: Boolean, sidebarOnRight: Boolean, onAction: (String) -> Unit, onOpenSettings: () -> Unit, syncReady: Boolean, syncBusy: Boolean, syncErrorMessage: String?) {
    val groups = listOf(
        listOf(SidebarAction("Sync now", phosphorIcon("arrows-clockwise")), SidebarAction("Settings", phosphorIcon("gear"))),
        listOf(SidebarAction("Add connection", phosphorIcon("plus")), SidebarAction("Add cluster", doubleAddIcon)),
        listOf(SidebarAction("Tunnel manager", phosphorIcon("link")), SidebarAction("Fleet runbooks", phosphorIcon("book-open"))),
        listOf(SidebarAction("Local terminal", phosphorIcon("terminal")))
    )
    val displayedGroups = if (!expanded || sidebarOnRight) groups.reversed().map(List<SidebarAction>::reversed) else groups
    if (expanded) {
        Row(
            Modifier.fillMaxWidth().padding(top = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            displayedGroups.forEachIndexed { index, group ->
                if (index > 0) DesktopVerticalDivider(Modifier.height(20.dp), borderColor)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { group.forEach { action -> ActionButton(action, onAction, onOpenSettings, syncReady, syncBusy, syncErrorMessage) } }
            }
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            displayedGroups.forEachIndexed { index, group ->
                if (index > 0) DesktopHorizontalDivider(Modifier.width(28.dp), borderColor)
                group.forEach { action -> ActionButton(action, onAction, onOpenSettings, syncReady, syncBusy, syncErrorMessage) }
            }
        }
    }
}

@Composable
private fun ActionButton(action: SidebarAction, onAction: (String) -> Unit, onOpenSettings: () -> Unit, syncReady: Boolean, syncBusy: Boolean, syncErrorMessage: String?) {
    val sync = action.label == "Sync now"
    val label = when {
        !sync -> action.label
        syncErrorMessage != null -> "Sync problem: $syncErrorMessage Click to open Account & Data."
        !syncReady -> "Open Account & Data"
        else -> action.label
    }
    SidebarActionButton(action.icon, label,
        indicator = if (!sync) null else if (syncReady && syncErrorMessage == null) StatusGreen else DesktopTheme.colorScheme.error,
        enabled = !syncBusy) {
        if (action.label == "Settings") onOpenSettings() else onAction(action.label)
    }
}

@Composable
private fun SidebarActionButton(icon: ImageVector, label: String, tint: Color? = null, indicator: Color? = null, enabled: Boolean = true, onClick: () -> Unit) {
    // The Box only overlays the status dot on the button.
    Box {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            focusable = false,
            shape = DesktopShapes.Small,
            modifier = Modifier.size(DesktopDimensions.CompactControlHeight)
                .background(DesktopTheme.colorScheme.surfaceVariant, DesktopShapes.Small)
                .border(1.dp, DesktopTheme.colorScheme.outline, DesktopShapes.Small)
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(16.dp), tint = tint ?: mutedTextColor)
        }
        indicator?.let {
            Box(Modifier.align(Alignment.BottomEnd).padding(3.dp).size(5.dp).background(it, RoundedCornerShape(50)))
        }
    }
}

internal fun normalizeSidebarWidth(value: Float?): Float = (value ?: DesktopDimensions.SidebarWidth.value)
    .coerceIn(DesktopDimensions.SidebarMinWidth.value, DesktopDimensions.SidebarMaxWidth.value)

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Workspace(terminalState: TerminalWorkspaceState, status: String, accentColor: Color,
    window: java.awt.Window, windowScope: WindowScope, tabStartInset: Dp, tabEndInset: Dp,
    toggleMaximized: () -> Unit, headerSpansWindow: Boolean, windowDragEnabled: Boolean, modifier: Modifier = Modifier) {
    // Popped-out tabs live in their own windows, so with only those left the main window shows the standard content.
    if (terminalState.visibleTabs.isNotEmpty()) {
        TerminalWorkspace(terminalState, accentColor, window, windowScope, tabStartInset, tabEndInset,
            toggleMaximized, headerSpansWindow, windowDragEnabled, modifier)
        return
    }
    Box(modifier.background(DesktopTheme.colorScheme.background), contentAlignment = Alignment.Center) {
        if (!headerSpansWindow && windowDragEnabled) windowScope.WindowDragArea(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(DesktopDimensions.TitleBarHeight)
                .combinedClickable(interactionSource = null, indication = null, onDoubleClick = toggleMaximized, onClick = {})
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ComposeImage(appIconPainter(), contentDescription = null, modifier = Modifier.size(64.dp))
            Text(
                "Your terminal workspace",
                modifier = Modifier.padding(top = 16.dp),
                style = DesktopTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Open a saved connection from the sidebar, or start a local terminal.",
                modifier = Modifier.padding(top = DesktopDimensions.SpacingSm).widthIn(max = 380.dp),
                color = mutedTextColor,
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
            Row(
                modifier = Modifier.padding(top = DesktopDimensions.SpacingSm),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EmptyWorkspaceHint("Double-click to connect")
                EmptyWorkspaceHint("Type to search")
            }
            if (status.isNotBlank()) {
                Text(status, Modifier.padding(top = 18.dp), color = DesktopTheme.colorScheme.primary, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun EmptyWorkspaceHint(text: String) {
    Box(
        Modifier
            .background(DesktopTheme.colorScheme.surfaceContainer, RoundedCornerShape(50))
            .border(1.dp, DesktopTheme.colorScheme.outline, RoundedCornerShape(50))
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(text, color = mutedTextColor, fontSize = 11.sp)
    }
}

@Composable
private fun FolderRenameDialog(path: String, onRename: (String) -> Unit, onClose: () -> Unit) {
    var name by remember(path) { mutableStateOf(path.substringAfterLast('/')) }
    var error by remember(path) { mutableStateOf("") }
    fun submit() {
        val value = name.trim()
        error = when {
            value.isBlank() -> "Folder names cannot be empty."
            '/' in value || '\\' in value || value in setOf(".", "..") -> "Folder names cannot contain slashes or be . or .."
            else -> ""
        }
        if (error.isBlank()) onRename(value)
    }
    PopupWindow(onClose, 420.dp) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        Text("Rename Folder: $path", style = DesktopTheme.typography.titleLarge)
        DesktopOutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Folder name") }, singleLine = true,
            isError = error.isNotBlank(), supportingText = error.takeIf(String::isNotBlank)?.let { message -> ({ Text(message, color = DesktopTheme.colorScheme.error) }) },
            fieldModifier = Modifier.focusRequester(focusRequester), selectAllInitially = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
            TextButton(onClick = onClose) { Text("Cancel") }
            Button(onClick = { submit() }) { Text("Rename") }
        }
    }
}

private data class SplitNamePrompt(val items: List<DesktopConnection>, val defaultName: String, val cluster: Boolean)

internal fun splitNameError(name: String, cluster: Boolean, clusterNames: Collection<String>): String = when {
    name.isBlank() -> "Names cannot be empty."
    cluster && name in clusterNames -> "A cluster with this name already exists."
    else -> ""
}

@Composable
private fun SplitNameDialog(prompt: SplitNamePrompt, clusterNames: Collection<String>, onConfirm: (String) -> Unit, onClose: () -> Unit) {
    var name by remember(prompt) { mutableStateOf(prompt.defaultName) }
    val error = splitNameError(name.trim(), prompt.cluster, clusterNames)
    val title = if (prompt.cluster) "Cluster Name" else "Tab Name"
    fun submit() { if (error.isBlank()) onConfirm(name.trim()) }
    PopupWindow(onClose, 420.dp) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) { focusRequester.requestFocus() }
        Text(title, style = DesktopTheme.typography.titleLarge)
        DesktopOutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
            isError = error.isNotBlank(), supportingText = error.takeIf(String::isNotBlank)?.let { message -> ({ Text(message, color = DesktopTheme.colorScheme.error) }) },
            fieldModifier = Modifier.focusRequester(focusRequester), selectAllInitially = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
            TextButton(onClick = onClose) { Text("Cancel") }
            Button(onClick = { submit() }, enabled = error.isBlank()) { Text("Open") }
        }
    }
}

@Composable
private fun ClusterSettingsDialog(document: JsonObject, cluster: DesktopCluster?, onSave: (JsonObject) -> Unit, onClose: () -> Unit) {
    val connections = remember(document) { document.connections() }
    var name by remember(cluster) { mutableStateOf(cluster?.name.orEmpty()) }
    var openMode by remember(cluster) { mutableStateOf(cluster?.openMode ?: "split") }
    var query by remember { mutableStateOf("") }
    var selectedOnly by remember { mutableStateOf(false) }
    val selectedConnections = remember(cluster) { mutableStateMapOf<String, Boolean>().apply { cluster?.connectionUuids?.forEach { put(it, true) } } }
    val selectedFolders = remember(cluster) { mutableStateMapOf<String, Boolean>().apply { cluster?.folderPaths?.forEach { put(it, true) } } }
    DialogWindow(onCloseRequest = onClose, title = "Cluster", icon = appIconPainter(), state = rememberParentCenteredDialogState(620.dp, 520.dp)) {
        DesktopSurface(Modifier.width(620.dp)) {
                val focusRequester = remember { FocusRequester() }
                val canSubmit = name.isNotBlank() && (selectedConnections.any { it.value } || selectedFolders.any { it.value })
                fun submit() {
                    if (!canSubmit) return
                    onSave(buildJsonObject {
                        put("uuid", cluster?.uuid ?: java.util.UUID.randomUUID().toString())
                        put("name", name.trim()); put("open_mode", openMode)
                        put("connection_uuids", JsonArray(selectedConnections.filterValues { it }.keys.map(::JsonPrimitive)))
                        put("folder_paths", JsonArray(selectedFolders.filterValues { it }.keys.map(::JsonPrimitive)))
                    })
                }
                LaunchedEffect(Unit) { focusRequester.requestFocus() }
                CompositionLocalProvider(LocalDialogSubmit provides ::submit) {
                Column(Modifier.fillMaxSize().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                    Text(if (cluster == null) "New cluster" else "Edit cluster", style = DesktopTheme.typography.titleLarge)
                    DesktopOutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                        fieldModifier = Modifier.focusRequester(focusRequester), selectAllInitially = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Open as", Modifier.weight(1f))
                        listOf("split" to "Split", "tabs" to "Tabs").forEach { (value, label) ->
                            DesktopRadioButton(openMode == value) { openMode = value }
                            Text(label, Modifier.padding(start = DesktopDimensions.SpacingXs, end = DesktopDimensions.SpacingSm))
                        }
                    }
                    DesktopSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Filter connections and folders") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DesktopSwitch(selectedOnly, { selectedOnly = it })
                        Text("Show included only", modifier = Modifier.padding(start = 8.dp))
                    }
                    Text("Connections and folders", fontWeight = FontWeight.SemiBold)
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        val needle = query.trim().lowercase()
                        connections.map { it.folder.trim('/') }.filter(String::isNotBlank).distinct().sortedBy(String::lowercase)
                            .filter { (!selectedOnly || selectedFolders[it] == true) && (needle.isBlank() || needle in it.lowercase()) }.forEach { folder ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                DesktopCheckbox(selectedFolders[folder] == true, { selectedFolders[folder] = it })
                                Text("Folder: $folder", Modifier.padding(start = DesktopDimensions.SpacingSm))
                            }
                        }
                        connections.filter { (!selectedOnly || selectedConnections[it.uuid] == true) && (needle.isBlank() || listOf(it.name, it.host, it.folder).any { value -> needle in value.lowercase() }) }.sortedWith(compareBy({ it.folder.lowercase() }, { it.name.lowercase() })).forEach { connection ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                DesktopCheckbox(selectedConnections[connection.uuid] == true, { selectedConnections[connection.uuid] = it })
                                val fullName = listOf(connection.folder.trim('/'), connection.name).filter(String::isNotBlank).joinToString("/")
                                val type = when (connection.type) { "ssh" -> "SSH"; "sftp" -> "SFTP"; "ftp" -> "FTP"; "mysql" -> "MySQL"; else -> connection.type }
                                Text("$type: $fullName", Modifier.padding(start = DesktopDimensions.SpacingSm))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                        TextButton(onClick = onClose) { Text("Cancel") }
                        Button(onClick = { submit() }, enabled = canSubmit) { Text("Save") }
                    }
                }
                }
            }
    }
}

@Composable
private fun AppVerticalDivider(modifier: Modifier = Modifier) {
    DesktopVerticalDivider(modifier = modifier.fillMaxHeight().width(1.dp), color = borderColor)
}

private data class SidebarAction(val label: String, val icon: ImageVector)
internal data class DesktopAction(val uuid: String, val name: String, val folder: String, val icon: String, val command: List<String>, val sql: Boolean = false, val entries: List<dev.kaiterm.shared.actions.ActionCommand> = command.map { dev.kaiterm.shared.actions.ActionCommand(it) }, val execution: String = "remote") {
    val label: String get() = listOf(folder, name).filter(String::isNotBlank).joinToString("/")
}
internal data class DesktopConnection(val uuid: String, val name: String, val host: String, val folder: String, val type: String, val value: JsonObject)

private fun connectionsInFolder(connections: List<DesktopConnection>, folder: String): List<DesktopConnection> {
    val normalized = folder.trim('/')
    return connections.filter { connection ->
        val path = connection.folder.trim('/')
        normalized.isBlank() || path == normalized || path.startsWith("$normalized/")
    }.sortedWith(compareBy({ it.folder.lowercase() }, { it.name.lowercase() }))
}

internal fun uniqueClusterName(base: String, existing: Collection<String>): String {
    if (base !in existing) return base
    var number = 2
    while ("$base $number" in existing) number++
    return "$base $number"
}
internal data class DesktopCluster(val uuid: String, val name: String, val connectionUuids: Set<String>, val folderPaths: Set<String>, val openMode: String)

private data class DesktopSettings(
    val accentColor: Color,
    val colorMode: String,
    val shellProgram: String,
    val closeStrategy: TerminalCloseStrategy,
    val retainTerminalHistoryOnReconnect: Boolean,
    val terminalAppearance: TerminalAppearance,
    val sidebarOnRight: Boolean,
    val windowControlsOnLeft: Boolean,
    val showConnectionType: Boolean,
    val showConnectionHost: Boolean,
    val treeColorsEnabled: Boolean,
    val folderColor: Color,
    val clusterColor: Color,
    val sshColor: Color,
    val mysqlColor: Color,
    val sftpColor: Color,
    val ftpColor: Color,
    val keyboardShortcuts: Map<String, String>
) {
    fun protocolColor(type: String): Color = when (type.lowercase()) {
        "sftp" -> sftpColor
        "ftp" -> ftpColor
        "mysql" -> mysqlColor
        "cluster" -> clusterColor
        else -> sshColor
    }

    companion object {
        fun from(document: JsonObject, darkMode: Boolean): DesktopSettings {
            val config = document["config"]?.jsonObject ?: JsonObject(emptyMap())
            return DesktopSettings(
                accentColor = config.color("accent_color", if (darkMode) Color(0xFF58A6FF) else Color(0xFF0969DA)),
                colorMode = config.string("color_mode").ifBlank { "system" },
                shellProgram = config.string("shell_program").ifBlank { defaultLocalShell() },
                closeStrategy = when (config.string("on_disconnect_behavior")) {
                    "exit", "close_tab" -> TerminalCloseStrategy.CLOSE
                    else -> TerminalCloseStrategy.ASK
                },
                retainTerminalHistoryOnReconnect = config.boolean("retain_terminal_history_on_reconnect", false),
                terminalAppearance = TerminalAppearance(
                    fontFamily = config.string("font_family").ifBlank { "Noto Sans" },
                    fontSize = config.float("font_size", 14f).coerceIn(6f, 72f),
                    themeName = config.string("theme").ifBlank { "KaiTerm Dark" },
                    cursorShape = config.string("cursor_shape").lowercase().takeIf { it in setOf("block", "underline", "bar") } ?: "block",
                    scrollbackLines = config.int("scrollback_lines", -1).coerceAtLeast(-1),
                    scrollOnKeystroke = config.boolean("scroll_on_keystroke", true),
                    scrollbarVisible = config.boolean("scrollbar_visible", true),
                    audibleBell = config.boolean("audible_bell", false),
                    wordSeparators = config["word_separators"]?.jsonPrimitive?.contentOrNull ?: "=;" // absent = default; an empty value is a deliberate "none"
                ),
                sidebarOnRight = config.boolean("sidebar_on_right", false),
                windowControlsOnLeft = config.boolean("window_controls_on_left", false),
                showConnectionType = config.boolean("show_connection_type", true),
                showConnectionHost = config.boolean("show_connection_host", true),
                treeColorsEnabled = config.boolean("tree_colors_enabled", true),
                folderColor = config.color("tree_color_folder", if (darkMode) Color.White else Color(0xFF3D444D)),
                clusterColor = config.color("tree_color_cluster", if (darkMode) Color(0xFFFF9F6E) else Color(0xFFD1242F)),
                sshColor = config.color("tree_color_ssh", if (darkMode) Color(0xFF8FF0A4) else Color(0xFF1A7F37)),
                mysqlColor = config.color("tree_color_mysql", if (darkMode) Color(0xFF62D6E8) else Color(0xFF087EA4)),
                sftpColor = config.color("tree_color_sftp", if (darkMode) Color(0xFFF9F06B) else Color(0xFF9A6700)),
                ftpColor = config.color("tree_color_ftp", if (darkMode) Color(0xFFDC8ADD) else Color(0xFF8250DF)),
                keyboardShortcuts = defaultShortcutBindings + (config["keyboard_shortcuts"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }
            )
        }
    }
}

private val defaultShortcutBindings = (DefaultSettings.desktopConfig.getValue("keyboard_shortcuts") as JsonObject)
    .mapValues { it.value.jsonPrimitive.content }

private fun JsonObject.connections(): List<DesktopConnection> =
    (this["connections"] as? JsonArray).orEmpty().mapNotNull { value ->
        val connection = value as? JsonObject ?: return@mapNotNull null
        val name = connection.string("name")
        if (name.isBlank()) return@mapNotNull null
        DesktopConnection(
            uuid = connection.string("uuid").ifBlank { "${connection.string("folder")}/$name/${connection.string("host")}" },
            name = name,
            host = connection.string("host"),
            folder = connection.string("folder"),
            type = connection.string("type").ifBlank { "ssh" },
            value = connection
        )
    }

private fun JsonObject.clusters(): List<DesktopCluster> =
    (this["clusters"] as? JsonArray).orEmpty().mapNotNull { value ->
        val cluster = value as? JsonObject ?: return@mapNotNull null
        val name = cluster.string("name")
        if (name.isBlank()) return@mapNotNull null
        DesktopCluster(
            uuid = cluster.string("uuid").ifBlank { name },
            name = name,
            connectionUuids = (cluster["connection_uuids"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet(),
            folderPaths = (cluster["folder_paths"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet(),
            openMode = cluster.string("open_mode").ifBlank { "split" }
        )
    }

private fun JsonObject.aiConfigurations(): List<JsonObject> =
    (this["config"]?.jsonObject?.get("ai_configurations") as? JsonArray).orEmpty().mapNotNull { value ->
        val configuration = value as? JsonObject ?: return@mapNotNull null
        configuration.takeIf { it.string("name").isNotBlank() }
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.string("name") })

internal fun JsonObject.sidebarActions(): List<DesktopAction> =
    listOf("ssh_actions", "sql_actions").flatMap { field ->
        (this["config"]?.jsonObject?.get(field) as? JsonArray).orEmpty().map { value ->
            if (field == "sql_actions" && value is JsonObject) JsonObject(value + ("action_kind" to JsonPrimitive("sql"))) else value
        }
    }.mapNotNull { value ->
        val action = value as? JsonObject ?: return@mapNotNull null
        val name = action.string("name")
        val entries = expandActionCommands(action.actionCommands(), emptyMap()) { secretField, slug ->
            if (secretField == "key_file") "{key_file $slug}" else resolveSidebarSecret(secretField, slug)
        }
        if (name.isBlank() || entries.isEmpty() || !action.boolean("show_in_sidebar", false) || !actionSupportedHere(action)) return@mapNotNull null
        DesktopAction(
            sql = action.string("action_kind") == "sql",
            entries = entries,
            uuid = action.string("uuid").ifBlank { name },
            name = name,
            folder = action.string("folder").trim('/'),
            icon = action.string("icon"),
            command = entries.map(dev.kaiterm.shared.actions.ActionCommand::command)
        )
    }.sortedWith(compareBy({ it.folder.lowercase() }, { it.name.lowercase() }))

private fun JsonObject.resolveSidebarSecret(field: String, slug: String): String {
    val secrets = (this["config"]?.jsonObject?.get("encrypted_entities") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val secret = findSecretBySlug(secrets, slug)
    return secret.string(when (field) { "user" -> "user"; "key_passphrase" -> "key_passphrase"; else -> "password" })
}

internal fun actionSupportedHere(action: JsonObject): Boolean {
    if ((action["execution"]?.jsonPrimitive?.contentOrNull).orEmpty().ifBlank { "remote" } != "local") return true
    val platforms = (action["platforms"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.ifEmpty { listOf("all") }
    val current = when {
        System.getProperty("os.name").startsWith("Windows", true) -> "windows"
        isMac -> "macos"
        else -> "linux"
    }
    return "all" in platforms || current in platforms
}

private fun JsonObject.string(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
private fun JsonObject.boolean(key: String, fallback: Boolean): Boolean = jsonBooleanOrDefault(key, fallback)
private fun JsonObject.int(key: String, fallback: Int): Int = jsonIntOrDefault(key, fallback)
private fun JsonObject.float(key: String, fallback: Float): Float = this[key]?.jsonPrimitive?.floatOrNull ?: fallback
private fun JsonObject.color(key: String, fallback: Color): Color = runCatching {
    Color(string(key).removePrefix("#").toLong(16) or 0xFF000000)
}.getOrDefault(fallback)
