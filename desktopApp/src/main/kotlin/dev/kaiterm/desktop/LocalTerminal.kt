package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.StartupActionSpec
import dev.kaiterm.shared.ai.AiCommandCapture
import dev.kaiterm.shared.actions.ActionCommand
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import com.jediterm.core.util.TermSize
import com.jediterm.core.compatibility.Point as TerminalPoint
import com.jediterm.terminal.ProcessTtyConnector
import com.jediterm.terminal.TerminalStarter
import com.jediterm.terminal.TtyBasedArrayDataStream
import com.jediterm.terminal.TtyConnector
import com.jediterm.terminal.CursorShape
import com.jediterm.terminal.TerminalColor
import com.jediterm.terminal.TextStyle
import com.jediterm.terminal.ui.JediTermWidget
import com.jediterm.terminal.ui.TerminalActionProvider
import com.jediterm.terminal.ui.TerminalActionPresentation
import com.jediterm.terminal.ui.TerminalPanel
import com.jediterm.terminal.ui.settings.DefaultSettingsProvider
import com.jediterm.terminal.ui.settings.SettingsProvider
import com.jediterm.terminal.emulator.ColorPalette
import com.jediterm.terminal.emulator.ColorPaletteImpl
import com.jediterm.terminal.model.StyleState
import com.jediterm.terminal.DefaultTerminalCopyPasteHandler
import com.jediterm.terminal.TerminalCopyPasteHandler
import com.jediterm.terminal.model.SelectionUtil
import com.jediterm.terminal.model.TerminalTextBuffer
import com.jediterm.terminal.model.JediTerminal
import com.jediterm.terminal.model.hyperlinks.HyperlinkFilter
import com.jediterm.terminal.model.hyperlinks.LinkInfo
import com.jediterm.terminal.model.hyperlinks.LinkResult
import com.jediterm.terminal.model.hyperlinks.LinkResultItem
import com.pty4j.PtyProcess
import com.pty4j.PtyProcessBuilder
import com.pty4j.WinSize
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.resume
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Container
import java.awt.Desktop
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.EventQueue
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.net.URI
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.JScrollBar
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.Timer

internal enum class TerminalCloseStrategy { ASK, CLOSE }

internal data class AiCommandResult(val ok: Boolean, val output: String, val exitCode: Int = if (ok) 0 else 1)

/** Watches a connector's output for the end of one AI command and resumes the caller with its result. */
internal class AiOutputCapture(private val command: AiCommandCapture, private val continuation: kotlin.coroutines.Continuation<AiCommandResult>) {
    private val buffer = StringBuilder()
    private var done = false

    /** Feeds terminal output; true once the command finished and the caller was resumed. */
    @Synchronized fun feed(chunk: String): Boolean {
        if (done) return true
        buffer.append(chunk)
        val outcome = command.result(buffer.toString())
        if (outcome != null) {
            done = true
            continuation.resume(AiCommandResult(outcome.ok, outcome.output, outcome.exitCode))
            return true
        }
        if (buffer.length > 200_000) buffer.delete(0, buffer.length - 100_000)
        return false
    }

    /** Resumes the caller with a failure when the connector ends or another command replaces this one first. */
    @Synchronized fun fail() {
        if (done) return
        done = true
        continuation.resume(AiCommandResult(false, buffer.toString()))
    }
}

internal interface TerminalSessionEvents {
    fun focused(session: LocalTerminalSession)
    fun close(session: LocalTerminalSession, confirm: Boolean)
    fun failed(session: LocalTerminalSession, message: String)
    fun openContextMenu(session: LocalTerminalSession, menu: JPopupMenu)
    fun input(session: LocalTerminalSession, data: String)
    fun disconnectPromptInput(session: LocalTerminalSession, keyCode: Int): Boolean
}

internal class LocalTerminalSession(
    val id: String,
    launchSpec: TerminalLaunchSpec,
    private val closeStrategy: TerminalCloseStrategy,
    appearance: TerminalAppearance,
    private val retainHistoryOnReconnect: Boolean,
    private val events: TerminalSessionEvents,
    val resolveLaunchSpec: (() -> TerminalLaunchSpec)? = null
) : AutoCloseable {
    private var appearance by androidx.compose.runtime.mutableStateOf(appearance)
    var launchSpec by androidx.compose.runtime.mutableStateOf(launchSpec)
        private set

    fun updateActions(actions: List<JsonObject>) {
        launchSpec = launchSpec.copy(actions = actions)
    }

    val title: String get() = launchSpec.title
    val component = JPanel(BorderLayout())
    var connected by androidx.compose.runtime.mutableStateOf(false)
        private set
    var waitingForDecision by androidx.compose.runtime.mutableStateOf(false)
        private set
    private var generation = 0
    private var host: LocalTerminalHost? = null
    private var closed = false
    private var opening = true
    @Volatile private var currentDirectory: String? = null
    private var needsResolution = resolveLaunchSpec != null
    // Avoid forcing a deep JediTerm layout for every intermediate frame of a resize: throttled to at most
    // once per 80ms while events keep streaming (covers a fast OS animation like Split View's tile-snap,
    // which delivers far more resize events than Java2D can usefully re-layout for), plus a trailing catch-up
    // relayout once events stop, so a slow manual drag (a split-pane divider, a held window-edge resize)
    // still tracks live at a ~12fps cadence instead of freezing until release, and the final size is exact.
    private var lastRelayoutAt = 0L
    private val relayoutTrailing = Timer(80) { layoutTerminalSurface() }.apply { isRepeats = false }

    init {
        component.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                val now = System.currentTimeMillis()
                if (now - lastRelayoutAt >= 80) {
                    lastRelayoutAt = now
                    layoutTerminalSurface()
                }
                relayoutTrailing.restart()
            }
            override fun componentShown(event: ComponentEvent) = layoutTerminalSurface()
        })
        component.addHierarchyListener { event ->
            if (event.changeFlags and java.awt.event.HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) SwingUtilities.invokeLater(::applyPendingFocus)
        }
        if (resolveLaunchSpec == null) start()
    }

    fun startPending() {
        check(resolveLaunchSpec != null)
        if (!closed) start()
    }

    fun restart() {
        if (closed) return
        opening = true
        generation++
        waitingForDecision = false
        val currentGeneration = generation
        val currentHost = host
        if (!needsResolution && retainHistoryOnReconnect && currentHost != null) {
            val resolver = resolveLaunchSpec
            if (resolver == null) {
                if (currentHost.restart()) {
                    connected = true
                    watchForExit(currentHost, currentGeneration)
                    return
                }
            } else {
                // Resolve the connection again so settings edited since the last attempt apply, and keep the scrollback.
                Thread.ofVirtual().name("kaiterm-resolve-$id").start {
                    val fresh = runCatching(resolver).getOrNull()
                    SwingUtilities.invokeLater {
                        if (closed || generation != currentGeneration) {
                            fresh?.discard()
                        } else if (fresh != null && host === currentHost && currentHost.restart(fresh)) {
                            val previous = launchSpec
                            launchSpec = fresh
                            previous.releaseSocksProxyPort()
                            previous.cleanupFiles.forEach { runCatching { java.nio.file.Files.deleteIfExists(it) } }
                            connected = true
                            watchForExit(currentHost, currentGeneration)
                        } else {
                            fresh?.discard()
                            restartFromScratch()
                        }
                    }
                }
                return
            }
        }
        restartFromScratch()
    }

    private fun restartFromScratch() {
        if (resolveLaunchSpec != null) needsResolution = true
        host?.close()
        host = null
        component.removeAll()
        start()
    }

    // A focus request can arrive before the terminal exists (connection still resolving) or is on screen
    // (new tab not yet laid out); requestFocusInWindow silently fails then, so remember it and retry.
    private var wantsFocus = false
    fun focus() {
        wantsFocus = true
        applyPendingFocus()
    }
    private fun applyPendingFocus() {
        val panel = host?.widget?.terminalPanel ?: return
        if (!wantsFocus || !panel.isShowing) return
        wantsFocus = false
        panel.requestFocusInWindow()
    }
    fun performAction(name: String) = host?.performAction(name)
    fun reset() = host?.reset()
    fun search(text: String) = host?.search(text)
    fun showContextMenu() = host?.showContextMenu()
    fun send(data: String) = host?.send(data)
    fun runAction(action: DesktopAction) {
        val entries = launchSpec.resolveActionCommands(action.entries)
        host?.runAction(action.copy(command = entries.map(ActionCommand::command), entries = entries))
    }
    fun startupActionsFinished(): Boolean = host?.startupActionsFinished == true
    fun startupActionsFailure(): String = host?.startupActionsFailure.orEmpty()
    fun connectionStatus(): String = when {
        !connected -> if (opening) "opening" else "closed"
        launchSpec.database != null || launchSpec.fileTransfer != null || startupActionsFinished() -> "open"
        else -> "opening"
    }
    suspend fun runAiCommand(command: String, hideOutput: Boolean = false, suppressOutput: Boolean = false): AiCommandResult? =
        host?.runAiCommand(command, hideOutput, suppressOutput)
    fun abortAiCommand() = host?.abortAiCommand()
    fun readText(maxLines: Int): String = host?.readText(maxLines).orEmpty()
    fun isAlternateScreenActive(): Boolean = host?.isAlternateScreenActive() == true
    fun currentDirectory(): String? = currentDirectory
    fun updateAppearance(value: TerminalAppearance) {
        appearance = value
        component.background = terminalTheme(value.themeName).background.awtColor()
        host?.updateAppearance(value)
        component.repaint()
    }
    fun layoutTerminalSurface() {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(::layoutTerminalSurface)
            return
        }
        if (!component.isShowing || component.width <= 0 || component.height <= 0) return
        component.doLayout()
        host?.widget?.let { widget ->
            widget.setBounds(0, 0, component.width, component.height)
            layoutContainerTree(widget)
            widget.validate()
            widget.repaint()
        }
    }
    fun handleDisconnectPromptKey(keyCode: Int) = events.disconnectPromptInput(this, keyCode)

    private fun start() {
        currentDirectory = null
        val currentGeneration = generation
        val resolver = resolveLaunchSpec.takeIf { needsResolution }
        if (resolver != null) {
            component.background = terminalTheme(appearance.themeName).background.awtColor()
            Thread.ofVirtual().name("kaiterm-resolve-$id").start {
                val result = runCatching(resolver)
                SwingUtilities.invokeLater {
                    if (closed || generation != currentGeneration) {
                        result.getOrNull()?.discard()
                        return@invokeLater
                    }
                    launchSpec = result.fold(
                        onSuccess = { needsResolution = false; it },
                        onFailure = { terminalFailureLaunchSpec(launchSpec.title, it.message ?: "Could not open connection") }
                    )
                    startResolved(currentGeneration)
                }
            }
            return
        }
        startResolved(currentGeneration)
    }

    private fun startResolved(currentGeneration: Int) {
        try {
            component.background = terminalTheme(appearance.themeName).background.awtColor()
            val newHost = LocalTerminalHost(
                launchSpec,
                appearance,
                { popup -> events.openContextMenu(this, popup) },
                { events.input(this, it) },
                { keyCode -> if (waitingForDecision) handleDisconnectPromptKey(keyCode) else false },
                { directory -> currentDirectory = directory }
            )
            host = newHost
            newHost.widget.terminalPanel.addFocusListener(object : FocusAdapter() {
                override fun focusGained(event: FocusEvent) = events.focused(this@LocalTerminalSession)
            })
            connected = true
            component.add(newHost.widget, BorderLayout.CENTER)
            component.revalidate()
            component.repaint()
            SwingUtilities.invokeLater(::layoutTerminalSurface)
            SwingUtilities.invokeLater(::applyPendingFocus)
            watchForExit(newHost, currentGeneration)
        } catch (error: Exception) {
            connected = false
            opening = false
            if (closeStrategy == TerminalCloseStrategy.CLOSE) events.close(this, false)
            else events.failed(this, error.message ?: "Could not start terminal")
        }
    }

    private fun watchForExit(terminalHost: LocalTerminalHost, currentGeneration: Int) {
        Thread.ofVirtual().name("kaiterm-pty-$id").start {
            terminalHost.waitForExit()
            SwingUtilities.invokeLater {
                if (!closed && generation == currentGeneration) handleExit()
            }
        }
    }

    private fun handleExit() {
        connected = false
        opening = false
        when (closeStrategy) {
            TerminalCloseStrategy.CLOSE -> events.close(this, false)
            TerminalCloseStrategy.ASK -> {
                waitingForDecision = true
                host?.writeDisconnectMessage("Connection closed")
                focus()
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        opening = false
        relayoutTrailing.stop()
        generation++
        connected = false
        host?.close()
        host = null
        component.removeAll()
        launchSpec.releaseSocksProxyPort()
        launchSpec.cleanupFiles.forEach { runCatching { java.nio.file.Files.deleteIfExists(it) } }
    }
}

private fun terminalFailureLaunchSpec(title: String, message: String): TerminalLaunchSpec {
    val variable = "KAITERM_START_ERROR"
    val command = if (System.getProperty("os.name").startsWith("Windows", true)) {
        listOf("powershell.exe", "-NoLogo", "-NoProfile", "-Command", "[Console]::Error.WriteLine(\$env:$variable); exit 1")
    } else {
        listOf("/bin/sh", "-c", "printf '%s\\n' \"\$$variable\" >&2; exit 1")
    }
    return TerminalLaunchSpec(title, command, environment = mapOf(variable to message))
}

private fun layoutContainerTree(container: Container) {
    container.doLayout()
    container.components.filterIsInstance<Container>().forEach(::layoutContainerTree)
}

@Composable
internal fun LocalTerminal(session: LocalTerminalSession, modifier: Modifier = Modifier) {
    // No background param: session.component already sets its own AWT background (see
    // LocalTerminalSession.start()/updateAppearance()) before this factory ever runs.
    // The terminal component moves between windows (pop out, reattach). Each SwingPanel therefore hosts it inside its own wrapper:
    // adding it to a new wrapper takes it from the old one, and a SwingPanel whose only child was taken away throws when measured.
    SwingPanel(
        factory = { JPanel(BorderLayout()).apply { background = session.component.background; add(session.component, BorderLayout.CENTER) } },
        update = { wrapper ->
            if (session.component.parent !== wrapper) {
                wrapper.add(session.component, BorderLayout.CENTER)
                wrapper.revalidate()
            }
            session.layoutTerminalSurface()
        },
        modifier = modifier
    )
}

private class LocalTerminalHost(
    private var launchSpec: TerminalLaunchSpec,
    appearance: TerminalAppearance,
    private val configurePopup: (JPopupMenu) -> Unit,
    private val onInput: (String) -> Unit,
    onDisconnectPromptKey: (Int) -> Boolean,
    private val onCurrentDirectory: (String) -> Unit
) : AutoCloseable {
    private val settings = KaiTermTerminalSettings(appearance)
    private val command get() = launchSpec.command
    private var process: PtyProcess? = null
    private var connector = createConnector()
    val widget = KaiTermJediTermWidget(settings, configurePopup, onInput).apply {
        background = settings.currentBackgroundAwt
        terminalPanel.background = settings.currentBackgroundAwt
        styleTerminalScrollbars(this, appearance)
        terminalPanel.setDefaultCursorShape(appearance.cursorShape.toJediTermCursorShape())
        (terminal as JediTerminal).setUrlHyperlinkFilter(TerminalUrlHyperlinkFilter)
        setTtyConnector(connector)
        start()
        terminalPanel.addCustomKeyListener(object : KeyAdapter() {
            override fun keyPressed(event: KeyEvent) {
                if (onDisconnectPromptKey(event.keyCode)) {
                    event.consume()
                }
            }
        })
        terminalPanel.requestFocusInWindow()
    }

    init {
        configureConnector()
    }

    private fun createConnector(): com.jediterm.terminal.TtyConnector {
        if (launchSpec.database != null) return DatabaseTtyConnector(launchSpec)
        if (launchSpec.fileTransfer != null) return FileTransferTtyConnector(launchSpec)
        launchSpec.sshParams?.let {
            return Libssh2TtyConnector(
                it, launchSpec.persistenceName,
                launchSpec.beforeActions, launchSpec.startupActions,
                launchSpec.passwords, launchSpec.usernames, launchSpec.keyPassphrases,
                launchSpec.startupEnvironment, launchSpec.commandStaggerMillis, launchSpec.socksProxyPort, onCurrentDirectory
            )
        }
        val started = PtyProcessBuilder()
            .setCommand(command.toTypedArray())
            .setEnvironment(HashMap(System.getenv()).apply { put("TERM", "xterm-256color"); putAll(launchSpec.environment) })
            .setDirectory(launchSpec.directory)
            .setInitialColumns(80).setInitialRows(24)
            .setWindowsAnsiColorEnabled(true).setUseWinConPty(true).start()
        process = started
        return Pty4jConnector(started, command, launchSpec.passwords, launchSpec.usernames, launchSpec.keyPassphrases, launchSpec.startupActions, launchSpec.startupEnvironment, launchSpec.commandStaggerMillis, onCurrentDirectory)
    }

    /** True once the shell prompt appeared and the post-connection actions ran (or failed); reset when the connection restarts. */
    @Volatile var startupActionsFinished = false
        private set
    /** Why the post-connection actions failed (for example "Remote command exited with code 2."), or empty. */
    @Volatile var startupActionsFailure = ""
        private set

    private fun configureConnector() {
        startupActionsFinished = false
        startupActionsFailure = ""
        val onActionsFinished: (Int, String) -> Unit = { code, reason -> startupActionsFailure = if (code != 0) reason else ""; startupActionsFinished = true }
        // With no post-connection commands the runner never reports them finished, so the first shell prompt is the signal.
        val hasStartupCommands = launchSpec.startupActions.any { it.commands.isNotEmpty() }
        val onShellReady: () -> Unit = { if (!hasStartupCommands) startupActionsFinished = true }
        (connector as? Pty4jConnector)?.let { it.onActionsFinished = onActionsFinished; it.onShellReady = onShellReady }
        (connector as? Libssh2TtyConnector)?.let { it.onActionsFinished = onActionsFinished; it.onShellReady = onShellReady }
        val onLocalActionOutput: (String) -> Unit = { text ->
            if (text.isNotBlank()) SwingUtilities.invokeLater {
                text.replace("\r\n", "\n").split('\n').forEach(::writeTerminalLine)
            }
        }
        (connector as? Pty4jConnector)?.onLocalActionOutput = onLocalActionOutput
        (connector as? Libssh2TtyConnector)?.onLocalActionOutput = onLocalActionOutput
    }

    /** Starts the session again, with [spec] (freshly resolved settings) instead of the one it started with. */
    fun restart(spec: TerminalLaunchSpec = launchSpec): Boolean {
        if (!widget.canOpenSession()) return false
        launchSpec = spec
        connector.close()
        if (process?.isAlive == true) process?.destroyForcibly()
        connector = createConnector()
        configureConnector()
        widget.setTtyConnector(connector)
        // Keep scrollback, but restore the standard terminal modes from the disconnected session, including cursor visibility.
        widget.terminal.reset(false)
        widget.terminalPanel.setDefaultCursorShape(settings.cursorShape.toJediTermCursorShape())
        // JediTerm only syncs the size once per widget, so a new connector would stay at its default size until the next resize.
        widget.terminalPanel.terminalSizeFromComponent?.let(connector::resize)
        widget.start()
        widget.terminalPanel.requestFocusInWindow()
        return true
    }

    fun waitForExit() = connector.waitFor()
    fun send(data: String) {
        when (val current = connector) {
            is Pty4jConnector -> current.send(data)
            is DatabaseTtyConnector -> current.send(data)
            is Libssh2TtyConnector -> current.send(data)
        }
    }
    fun runAction(action: DesktopAction) {
        when (val current = connector) {
            is DatabaseTtyConnector -> if (action.sql) current.runAction(action.entries)
            is Pty4jConnector -> if (!action.sql) current.enqueueAction(action)
            is Libssh2TtyConnector -> if (!action.sql) current.enqueueAction(action)
        }
    }
    suspend fun runAiCommand(command: String, hideOutput: Boolean, suppressOutput: Boolean = false): AiCommandResult? =
        when (val current = connector) {
            is Pty4jConnector -> current.beginAiCommand(command, hideOutput, suppressOutput)
            is Libssh2TtyConnector -> current.beginAiCommand(command, hideOutput, suppressOutput)
            else -> null
        }
    fun abortAiCommand() {
        when (val current = connector) {
            is Pty4jConnector -> current.abortAiCommand()
            is Libssh2TtyConnector -> current.abortAiCommand()
        }
    }
    /** The last [maxLines] lines of scrollback plus screen as plain text, wrapped lines joined and trailing blanks dropped. */
    fun readText(maxLines: Int): String {
        val buffer = widget.terminalTextBuffer
        buffer.lock()
        try {
            val text = StringBuilder()
            for (y in -buffer.historyLinesCount until buffer.height) {
                val line = buffer.getLine(y)
                text.append(line.text.trimEnd('\u0000', ' '))
                if (!line.isWrapped) text.append('\n')
            }
            return text.toString().trimEnd().lines().takeLast(maxLines).joinToString("\n")
        } finally {
            buffer.unlock()
        }
    }
    fun isAlternateScreenActive(): Boolean = widget.terminalTextBuffer.isUsingAlternateBuffer
    fun updateAppearance(value: TerminalAppearance) {
        val fontChanged = settings.update(value)
        widget.background = settings.currentBackgroundAwt
        widget.terminalPanel.background = settings.currentBackgroundAwt
        widget.terminal.styleState.setDefaultStyle(TextStyle(settings.currentForeground, settings.currentBackground))
        widget.terminal.styleState.reset()
        widget.terminalPanel.setDefaultCursorShape(value.cursorShape.toJediTermCursorShape())
        styleTerminalScrollbars(widget, value)
        if (fontChanged) (widget.terminalPanel as KaiTermTerminalPanel).applyFont()
        widget.terminalPanel.repaint()
    }
    fun writeDisconnectMessage(status: String) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val previousStyle = widget.terminal.styleState.current
        writeTerminalLine("")
        widget.terminal.characterAttributes(TextStyle(TerminalColor.index(3), previousStyle.background))
        try {
            writeTerminalLine("-------------------------------------------")
            writeTerminalLine(" $status at $timestamp")
            writeTerminalLine(" Enter: restart        Esc: close terminal")
            writeTerminalLine("-------------------------------------------")
        } finally {
            widget.terminal.characterAttributes(previousStyle)
        }
    }

    private fun writeTerminalLine(line: String) {
        widget.terminal.writeCharacters(line)
        widget.terminal.newLine()
        widget.terminal.carriageReturn()
        widget.terminalPanel.verticalScrollModel.value = 0
        widget.terminalPanel.repaint()
    }
    // JediTerm has no "Reset" action; reset the emulator state directly (scrollback is kept).
    fun reset() = widget.terminal.reset(false)
    fun performAction(name: String) {
        (widget.terminalPanel.actions + widget.actions).firstOrNull { it.name.equals(name, true) }?.actionPerformed(null)
        // Search keeps its previous query; select it so typing replaces it.
        if (name.equals("Find", true)) widget.findTextField()?.selectAll()
    }
    fun search(text: String) {
        performAction("Find")
        widget.findTextField()?.text = text
    }
    fun showContextMenu() {
        val window = SwingUtilities.getWindowAncestor(widget) ?: return
        val location = Automation.takeMenuLocation(window) ?: return
        JPopupMenu().also(configurePopup).show(window, location.x, location.y)
    }
    override fun close() {
        widget.close()
        connector.close()
        process?.takeIf { it.isAlive }?.destroyForcibly()
    }
}

private fun Container.findTextField(): JTextField? =
    components.firstNotNullOfOrNull { it as? JTextField ?: (it as? Container)?.findTextField() }

private val terminalUrlPattern = Regex("""(https?|ftp)://[-a-zA-Z0-9+&@#/%?=~_|!:,.;]*[-a-zA-Z0-9+&@#/%=~_|]""")

/** Adds OSC 8 link metadata, which preserves the text style active at the link's position. */
internal fun linkifyTerminalUrls(text: String): String = terminalUrlPattern.replace(text) { match ->
    "\u001B]8;;${match.value}\u001B\\${match.value}\u001B]8;;\u001B\\"
}

private fun primaryModifierDown(): Boolean =
    (EventQueue.getCurrentEvent() as? InputEvent)?.let { it.modifiersEx and Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx != 0 } == true

/** Validates the OSC 8 URI and opens it only for Cmd/Ctrl-click. */
private object TerminalUrlHyperlinkFilter : HyperlinkFilter {
    override fun apply(uri: String): LinkResult? =
        terminalUrlPattern.matchEntire(uri)?.let {
            LinkResult(LinkResultItem(0, uri.length, LinkInfo {
                if (primaryModifierDown()) runCatching { Desktop.getDesktop().browse(URI(uri)) }
            }))
        }
}

internal class KaiTermJediTermWidget(
    settings: SettingsProvider,
    private val configurePopup: (JPopupMenu) -> Unit,
    private val onUserInput: (String) -> Unit
) : JediTermWidget(settings) {
    init {
        (terminalPanel as KaiTermTerminalPanel).configurePopup = configurePopup
    }

    // Cluster broadcast must relay only what the user typed or pasted. JediTerm marks those writes (userInput = true)
    // and its own replies to the remote -- cursor position, device attributes, colour queries -- as false, so the
    // starter is the one place that can tell them apart.
    override fun createTerminalStarter(terminal: JediTerminal, connector: TtyConnector): TerminalStarter =
        object : TerminalStarter(
            terminal, connector, TtyBasedArrayDataStream(connector) { typeAheadManager.onTerminalStateChanged() },
            typeAheadManager, executorServiceManager
        ) {
            override fun sendBytes(bytes: ByteArray, userInput: Boolean) {
                if (userInput) onUserInput(String(bytes, StandardCharsets.UTF_8))
                super.sendBytes(bytes, userInput)
            }

            override fun sendString(string: String, userInput: Boolean) {
                if (userInput) onUserInput(string)
                super.sendString(string, userInput)
            }
        }

    override fun createTerminalPanel(settings: SettingsProvider, styleState: StyleState, textBuffer: TerminalTextBuffer): TerminalPanel =
        KaiTermTerminalPanel(settings, styleState, textBuffer)
}

internal class KaiTermTerminalPanel(
    private val settings: SettingsProvider,
    styleState: StyleState,
    private val textBuffer: TerminalTextBuffer
) : TerminalPanel(settings, textBuffer, styleState) {
    var configurePopup: (JPopupMenu) -> Unit = {}
    private var selectionClickCount = 0
    private var anchorStart: TerminalPoint? = null
    private var anchorEnd: TerminalPoint? = null
    private var clickHandledOnPress = MouseEvent.NOBUTTON

    override fun createPopupMenu(provider: TerminalActionProvider): JPopupMenu = JPopupMenu().also(configurePopup)

    override fun createCopyPasteHandler(): TerminalCopyPasteHandler = AppSelectionCopyPasteHandler()

    fun applyFont() = reinitFontAndResize()

    override fun setupAntialiasing(graphics: Graphics) {
        super.setupAntialiasing(graphics)
        if (graphics is Graphics2D) {
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
            graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        }
    }

    override fun init(scrollBar: JScrollBar) {
        val existingMouseListeners = mouseListeners.toSet()
        val existingMotionListeners = mouseMotionListeners.toSet()
        super.init(scrollBar)
        val defaultMouseListener = mouseListeners.first { it !in existingMouseListeners }
        val defaultMotionListener = mouseMotionListeners.first { it !in existingMotionListeners }
        removeMouseListener(defaultMouseListener)
        removeMouseMotionListener(defaultMotionListener)

        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(event: MouseEvent) = defaultMouseListener.mouseEntered(event)
            override fun mouseExited(event: MouseEvent) = defaultMouseListener.mouseExited(event)

            override fun mousePressed(event: MouseEvent) {
                selectionClickCount = 0
                clickHandledOnPress = MouseEvent.NOBUTTON
                defaultMouseListener.mousePressed(event)
                when {
                    event.button == MouseEvent.BUTTON2 && settings.pasteOnMiddleMouseClick() && isLocalMouseAction(event) -> {
                        // JediTerm pastes from mouseClicked (after release). Handle it now to
                        // match terminal emulators that paste on the middle-button press.
                        defaultMouseListener.mouseClicked(event)
                        clickHandledOnPress = MouseEvent.BUTTON2
                    }
                    event.button == MouseEvent.BUTTON3 -> {
                        // JediTerm creates its context menu from mouseClicked. Opening it here
                        // makes the action happen on press; suppress the later click below.
                        defaultMouseListener.mouseClicked(event)
                        clickHandledOnPress = MouseEvent.BUTTON3
                    }
                }
                if (event.button == MouseEvent.BUTTON1 && event.clickCount in 2..3 && isLocalMouseAction(event)) {
                    defaultMouseListener.mouseClicked(event)
                    // JediTerm selected the word with its own separators; redo it with the configured extra ones.
                    if (event.clickCount == 2 && selection != null) {
                        val (start, end) = wordBounds(charCoords(event))
                        selection?.let {
                            it.start.x = start.x
                            it.start.y = start.y
                            it.updateEnd(TerminalPoint(end))
                            repaint()
                        }
                    }
                    selection?.let {
                        selectionClickCount = event.clickCount
                        anchorStart = TerminalPoint(it.start)
                        anchorEnd = TerminalPoint(it.end)
                    }
                    constrainSelectionToLastTextCell(event, defaultMouseListener)
                    copyAdjustedSelection()
                }
            }

            override fun mouseReleased(event: MouseEvent) {
                defaultMouseListener.mouseReleased(event)
                selectionClickCount = 0
            }

            override fun mouseClicked(event: MouseEvent) {
                if (event.button == clickHandledOnPress) {
                    clickHandledOnPress = MouseEvent.NOBUTTON
                    return
                }
                if (event.button != MouseEvent.BUTTON1 || event.clickCount !in 2..3 || !isLocalMouseAction(event)) defaultMouseListener.mouseClicked(event)
            }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseMoved(event: MouseEvent) = defaultMotionListener.mouseMoved(event)

            override fun mouseDragged(event: MouseEvent) {
                // TerminalPanel's built-in drag handler does not check which button is down,
                // so right or middle drags accidentally create a selection. Keep selection
                // dragging on the primary button only.
                if (event.modifiersEx and MouseEvent.BUTTON1_DOWN_MASK != 0) {
                    defaultMotionListener.mouseDragged(event)
                }
                val anchorStart = anchorStart
                val anchorEnd = anchorEnd
                if (anchorStart != null && anchorEnd != null && selectionClickCount in 2..3) {
                    val current = if (selectionClickCount == 2) wordBounds(charCoords(event)) else lineBounds(charCoords(event))
                    val (start, end) = draggedSelectionBounds(anchorStart, anchorEnd, current.first, current.second)
                    selection?.let {
                        it.start.x = start.x
                        it.start.y = start.y
                        it.updateEnd(TerminalPoint(end))
                        repaint()
                    }
                }
                constrainSelectionToLastTextCell(event, defaultMouseListener)
                copyAdjustedSelection()
            }
        })
    }

    // JediTerm's copy-on-select runs before the word/line snapping and last-cell clipping above adjust the selection,
    // so copy the final selection again; otherwise a middle-click paste stops where the pointer was.
    private fun copyAdjustedSelection() {
        if (!settings.copyOnSelect()) return
        val points = selection?.pointsForRun(textBuffer.width) ?: return
        val text = SelectionUtil.getSelectionText(points.first, points.second, textBuffer)
        if (text.isNotEmpty()) Toolkit.getDefaultToolkit().systemSelection?.setContents(StringSelection(text), null) ?: run { AppSelection.text = text }
    }

    private fun charCoords(event: MouseEvent): TerminalPoint {
        val x = ((event.x - getInsetX()) / myCharSize.width).coerceIn(0, textBuffer.width - 1)
        val y = (event.y / myCharSize.height + myClientScrollOrigin)
            .coerceIn(-textBuffer.historyLinesCount, textBuffer.height - 1)
        return TerminalPoint(x, y)
    }

    private fun constrainSelectionToLastTextCell(event: MouseEvent, defaultMouseListener: java.awt.event.MouseListener) {
        val lastTextCell = (textBuffer.height - 1 downTo -textBuffer.historyLinesCount).firstNotNullOfOrNull { y ->
            val text = textBuffer.getLine(y).text
            if (text.isEmpty()) null else TerminalPoint((text.length - 1).coerceAtMost(textBuffer.width - 1), y)
        }
        val selected = selection
        if (selected == null) return
        val isPastEnd = { point: TerminalPoint ->
            lastTextCell == null || point.y > lastTextCell.y || point.y == lastTextCell.y && point.x > lastTextCell.x
        }
        val startPastEnd = isPastEnd(selected.start)
        val endPastEnd = isPastEnd(selected.end)

        if (startPastEnd && endPastEnd) {
            // JediTerm has no public clear-selection method. Its normal press path clears the
            // selection and keeps the drag anchor active for a later move into text.
            val anchor = selected.start
            defaultMouseListener.mousePressed(MouseEvent(
                this,
                MouseEvent.MOUSE_PRESSED,
                event.`when`,
                MouseEvent.BUTTON1_DOWN_MASK,
                getInsetX() + anchor.x * myCharSize.width + 1,
                (anchor.y - myClientScrollOrigin) * myCharSize.height + 1,
                1,
                false,
                MouseEvent.BUTTON1
            ))
            selectionClickCount = 0
        } else if (startPastEnd || endPastEnd) {
            val boundary = lastTextCell ?: return
            val point = if (startPastEnd) selected.start else selected.end
            point.x = boundary.x
            point.y = boundary.y
            if (endPastEnd) selected.updateEnd(TerminalPoint(boundary))
        } else {
            return
        }
        repaint()
    }

    private fun wordBounds(point: TerminalPoint): Pair<TerminalPoint, TerminalPoint> {
        val separators = JEDITERM_WORD_SEPARATORS + ((settings as? KaiTermTerminalSettings)?.wordSeparators.orEmpty().toList())
        return SelectionUtil.getPreviousSeparator(point, textBuffer, separators) to SelectionUtil.getNextSeparator(point, textBuffer, separators)
    }

    private fun lineBounds(point: TerminalPoint): Pair<TerminalPoint, TerminalPoint> {
        var start = point.y
        while (start > -textBuffer.historyLinesCount && textBuffer.getLine(start - 1).isWrapped) start--
        var end = point.y
        while (end < textBuffer.height && textBuffer.getLine(end).isWrapped) end++
        return TerminalPoint(0, start) to TerminalPoint(textBuffer.width, end)
    }
}

internal fun draggedSelectionBounds(
    anchorStart: TerminalPoint,
    anchorEnd: TerminalPoint,
    currentStart: TerminalPoint,
    currentEnd: TerminalPoint
): Pair<TerminalPoint, TerminalPoint> =
    if (currentEnd.y < anchorStart.y || currentEnd.y == anchorStart.y && currentEnd.x < anchorStart.x) {
        TerminalPoint(anchorEnd) to TerminalPoint(currentStart)
    } else {
        TerminalPoint(anchorStart) to TerminalPoint(currentEnd)
    }

internal fun JPopupMenu.item(label: String, enabled: Boolean = true, danger: Boolean = false, action: () -> Unit) {
    add(JMenuItem(label).apply {
        isEnabled = enabled
        if (danger) foreground = dangerMenuItemColor()
        addActionListener { action() }
    })
}

private fun styleTerminalScrollbars(container: Container, appearance: TerminalAppearance) {
    val theme = terminalTheme(appearance.themeName)
    container.components.forEach { component ->
        if (component is JScrollBar) {
            val track = theme.background.awtColor()
            component.background = track
            component.isVisible = appearance.scrollbarVisible
        }
        if (component is Container) styleTerminalScrollbars(component, appearance)
    }
}

internal class Pty4jConnector(
    private val process: PtyProcess,
    command: List<String>,
    passwords: List<String>,
    usernames: List<String>,
    keyPassphrases: List<String>,
    startupActions: List<StartupActionSpec>,
    startupEnvironment: Map<String, String>,
    commandStaggerMillis: Long = 0,
    onCurrentDirectory: (String) -> Unit = {}
) : ProcessTtyConnector(process, StandardCharsets.UTF_8, command) {
    private val currentDirectoryTracker = CurrentDirectoryTracker(onCurrentDirectory)
    private val actionRunner = ActionRunner(startupActions, passwords, usernames, keyPassphrases, startupEnvironment, ::rawWrite, commandStaggerMillis)
    private var pendingVisible = ""
    @Volatile private var aiCapture: AiOutputCapture? = null
    private fun rawWrite(text: String) = super.write(text)
    private fun drainVisible(buffer: CharArray, offset: Int, length: Int): Int {
        val count = minOf(length, pendingVisible.length)
        pendingVisible.toCharArray(buffer, offset, 0, count)
        pendingVisible = pendingVisible.drop(count)
        return count
    }
    var onLocalActionOutput: (String) -> Unit
        get() = actionRunner.onLocalActionOutput
        set(value) { actionRunner.onLocalActionOutput = value }
    var onShellReady: () -> Unit
        get() = actionRunner.onShellReady
        set(value) { actionRunner.onShellReady = value }
    var onActionsFinished: (Int, String) -> Unit
        get() = actionRunner.onActionsFinished
        set(value) { actionRunner.onActionsFinished = value }

    override fun getName(): String = "KaiTerm terminal"
    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        if (pendingVisible.isNotEmpty()) return drainVisible(buffer, offset, length)
        while (true) {
            val count = super.read(buffer, offset, length)
            if (count < 0) aiCapture?.let { aiCapture = null; it.fail() }
            if (count <= 0) return count
            val chunk = currentDirectoryTracker.filter(String(buffer, offset, count))
            aiCapture?.let { if (it.feed(chunk)) aiCapture = null }
            val filtered = actionRunner.filter(chunk)
            if (filtered.isEmpty()) continue
            pendingVisible = linkifyTerminalUrls(filtered)
            return drainVisible(buffer, offset, length)
        }
    }

    fun enqueueAction(action: DesktopAction) = actionRunner.enqueueAction(action)

    suspend fun beginAiCommand(command: String, hideOutput: Boolean, suppressOutput: Boolean = false): AiCommandResult =
        suspendCancellableCoroutine { continuation ->
            val captured = AiCommandCapture(command, java.util.UUID.randomUUID().toString().replace("-", ""), clearLine = hideOutput)
            val capture = AiOutputCapture(captured, continuation)
            aiCapture?.fail()
            aiCapture = capture
            continuation.invokeOnCancellation { if (aiCapture === capture) aiCapture = null }
            // Hide the echoed wrapper line: entirely for a hidden command, otherwise shown as just the proposed command.
            if (hideOutput) actionRunner.beginHidden(captured.line, captured.endPrefix, discardUntilMarker = suppressOutput, eraseLine = suppressOutput)
            else actionRunner.beginHidden(captured.line, replacement = command)
            super.write("${captured.line}\r")
        }

    fun abortAiCommand() = super.write(byteArrayOf(3))

    override fun resize(termSize: TermSize) = process.setWinSize(WinSize(termSize.columns, termSize.rows))
    fun send(string: String) = super.write(string)
}

// The prompt-detection state machine for startup actions lives in the shared library (Android runs the same one); this
// wraps it for the desktop: one lock serialises the terminal's read thread, the UI thread and the timers, and local
// actions run through the user's shell.
internal class ActionRunner(
    startupActions: List<StartupActionSpec>,
    passwords: List<String>,
    usernames: List<String>,
    keyPassphrases: List<String>,
    private val startupEnvironment: Map<String, String>,
    private val write: (String) -> Unit,
    commandStaggerMillis: Long = 0,
    passwordPromptTimeoutMillis: Long = 30_000
) {
    private val lock = Any()
    private val core = dev.kaiterm.shared.actions.ActionRunner(
        startupActions, passwords, usernames, keyPassphrases, write,
        runLocal = { command, onOutput ->
            runLocalActionCommand(command.command, startupEnvironment, command.suppressOutput, command.actionIndex, command.actionName, onOutput)
        },
        schedule = { delayMillis, task ->
            Thread.ofVirtual().name("kaiterm-action-timer").start {
                Thread.sleep(delayMillis)
                synchronized(lock) { task() }
            }
        },
        newId = { java.util.UUID.randomUUID().toString() },
        commandStaggerMillis = commandStaggerMillis,
        passwordPromptTimeoutMillis = passwordPromptTimeoutMillis
    )

    var onLocalActionOutput: (String) -> Unit
        get() = core.onLocalActionOutput
        set(value) { core.onLocalActionOutput = value }
    var onShellReady: () -> Unit
        get() = core.onShellReady
        set(value) { core.onShellReady = value }
    var onActionsFinished: (Int, String) -> Unit
        get() = core.onActionsFinished
        set(value) { core.onActionsFinished = value }

    fun beginHidden(command: String, marker: String = "", replacement: String? = null, discardUntilMarker: Boolean = false, eraseLine: Boolean = false) =
        synchronized(lock) { core.beginHidden(command, marker, replacement, discardUntilMarker, eraseLine = eraseLine) }

    fun filter(raw: String): String = synchronized(lock) { core.filterText(raw) }

    fun enqueueAction(action: DesktopAction) {
        if (action.execution != "local") {
            synchronized(lock) { core.enqueue(action.name, action.execution, action.entries) }
            return
        }
        val output = synchronized(lock) { core.onLocalActionOutput }
        Thread.ofVirtual().name("kaiterm-local-action").start {
            for ((index, command) in action.entries.withIndex()) {
                val code = runLocalActionCommand(command.command, startupEnvironment, false, index, action.name, output)
                if (code != 0) {
                    output("Action \"${action.name}\" failed with exit code $code.")
                    return@start
                }
            }
        }
    }
}

// Runs one local (non-remote) action command via the user's shell, reused for both after-connect
// local startup commands (ActionRunner, above) and before-connect local commands (which run prior
// to opening the connection at all -- Libssh2TtyConnector, for the libssh2 backend).
internal fun runLocalActionCommand(
    command: String,
    startupEnvironment: Map<String, String>,
    suppressOutput: Boolean,
    actionIndex: Int,
    actionName: String,
    onOutput: (String) -> Unit
): Int {
    val shell = startupEnvironment["SHELL"].orEmpty().ifBlank {
        if (System.getProperty("os.name").startsWith("Windows", true)) "powershell.exe" else "/bin/sh"
    }
    val localShell = parseLocalShellProgram(shell)
    val windows = System.getProperty("os.name").startsWith("Windows", true)
    val args = when {
        !windows -> localShellCommandWithArguments(localShell, "-lc", command)
        shell.contains("powershell", true) || shell.contains("pwsh", true) -> listOf(localShell.program, "-NoLogo", "-Command", command)
        else -> listOf(localShell.program, "/d", "/s", "/c", command)
    }
    return runCatching {
        val process = ProcessBuilder(args)
            .directory(java.io.File(System.getProperty("user.home")))
            .redirectErrorStream(true)
            .apply {
                environment().putAll(startupEnvironment)
                environment().putAll(localShell.environment)
                environment()["SHELL"] = localShell.program
            }
            .start()
        val capturedOutput = java.io.ByteArrayOutputStream()
        val outputReader = Thread.ofVirtual().name("kaiterm-local-action-output").start {
            runCatching { process.inputStream.use { input -> input.copyTo(capturedOutput) } }
        }
        val exitCode = process.waitFor()
        outputReader.join(100)
        process.inputStream.close()
        if (outputReader.isAlive) outputReader.interrupt()
        val output = capturedOutput.toString(Charsets.UTF_8)
        if (!suppressOutput && output.isNotBlank()) onOutput(output.trimEnd())
        exitCode
    }.getOrElse { error ->
        onOutput("Startup action ${actionIndex + 1} \"$actionName\" failed: ${error.message}")
        1
    }
}

// JediTerm's built-in SelectionUtil.SEPARATORS (private there); the configured extras are added to these.
private val JEDITERM_WORD_SEPARATORS = listOf(' ', '\u00A0', '\t', '\'', '"', '$', '(', ')', '[', ']', '{', '}', '<', '>')

internal class KaiTermTerminalSettings(
    private var appearance: TerminalAppearance,
    private val uiScale: Float = System.getenv("KAITERM_UI_SCALE")?.toFloatOrNull() ?: 1f
) : DefaultSettingsProvider() {
    private var theme = terminalTheme(appearance.themeName)
    private var palette = KaiTermColorPalette(theme.colors)
    val currentForeground: TerminalColor get() = theme.foreground.terminalColor()
    val currentBackground: TerminalColor get() = theme.background.terminalColor()
    val currentBackgroundAwt: Color get() = theme.background.awtColor()
    val cursorShape: String get() = appearance.cursorShape

    /** Returns whether the font family or size changed, since JediTerm only re-reads the font when told to. */
    fun update(value: TerminalAppearance): Boolean {
        val fontChanged = value.fontFamily != appearance.fontFamily || value.fontSize != appearance.fontSize
        appearance = value
        theme = terminalTheme(value.themeName)
        palette = KaiTermColorPalette(theme.colors)
        return fontChanged
    }

    override fun getDefaultForeground(): TerminalColor = currentForeground
    override fun getClearBufferActionPresentation(): TerminalActionPresentation =
        if (isMac) super.getClearBufferActionPresentation() else TerminalActionPresentation("Clear Buffer", emptyList())
    override fun getDefaultBackground(): TerminalColor = currentBackground
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun getDefaultStyle() = TextStyle(currentForeground, currentBackground)
    override fun getTerminalColorPalette(): ColorPalette = palette
    override fun getTerminalFont(): Font = terminalFont(appearance.fontFamily, terminalFontSize)
    override fun getTerminalFontSize(): Float = appearance.fontSize * uiScale
    override fun caretBlinkingMs(): Int = 505
    override fun getSelectionColor() = TextStyle(currentForeground, theme.colors[4].terminalColor())
    override fun useInverseSelectionColor() = false
    override fun getBufferMaxLinesCount(): Int = terminalScrollbackCapacity(appearance.scrollbackLines)
    override fun scrollToBottomOnTyping(): Boolean = appearance.scrollOnKeystroke
    override fun audibleBell(): Boolean = appearance.audibleBell
    val wordSeparators: String get() = appearance.wordSeparators
    // X11-style selection: selecting text fills the PRIMARY selection and middle-click pastes it, leaving the
    // regular clipboard (Ctrl+C / Ctrl+V) alone. Where the OS has a system selection (Linux/X11) that is used; macOS
    // has none, so AppSelection stands in for it and middle-click pastes within KaiTerm only, as Terminal.app does.
    // JediTerm's copyOnSelect would otherwise overwrite the clipboard on Windows.
    override fun emulateX11CopyPaste(): Boolean = hasSystemSelection || isMac
    // On macOS Option composes characters (Option+3 types # on a UK layout), so it must not be turned into an ESC prefix.
    override fun altSendsEscape(): Boolean = !isMac
}

private val hasSystemSelection: Boolean by lazy { runCatching { Toolkit.getDefaultToolkit().systemSelection != null }.getOrDefault(false) }

/** The selection shared by every terminal of the app, used where the OS has no system selection (macOS). */
internal object AppSelection {
    @Volatile var text = ""
}

/** Keeps the selection out of the regular clipboard: without a system selection it goes to [AppSelection] instead. */
internal class AppSelectionCopyPasteHandler : DefaultTerminalCopyPasteHandler() {
    override fun setContents(text: String, useSystemSelectionClipboardIfAvailable: Boolean) {
        if (useSystemSelectionClipboardIfAvailable && !hasSystemSelection) AppSelection.text = text
        else super.setContents(text, useSystemSelectionClipboardIfAvailable)
    }

    override fun getContents(useSystemSelectionClipboardIfAvailable: Boolean): String? =
        if (useSystemSelectionClipboardIfAvailable && !hasSystemSelection) AppSelection.text.ifEmpty { null }
        else super.getContents(useSystemSelectionClipboardIfAvailable)
}

private class KaiTermColorPalette(colors: List<String>) : ColorPalette() {
    private val indexed = colors.map { it.jediTermColor() }
    override fun getForegroundByColorIndex(index: Int) = indexed.getOrElse(index) {
        ColorPaletteImpl.XTERM_PALETTE.getForeground(TerminalColor.index(index))
    }
    override fun getBackgroundByColorIndex(index: Int) = indexed.getOrElse(index) {
        ColorPaletteImpl.XTERM_PALETTE.getBackground(TerminalColor.index(index))
    }
}

private fun String.toJediTermCursorShape(): CursorShape = when (this) {
    "underline" -> CursorShape.BLINK_UNDERLINE
    "bar" -> CursorShape.BLINK_VERTICAL_BAR
    else -> CursorShape.BLINK_BLOCK
}

private fun String.rgb(): IntArray {
    val value = removePrefix("#").toLongOrNull(16) ?: 0
    return intArrayOf(((value shr 16) and 0xff).toInt(), ((value shr 8) and 0xff).toInt(), (value and 0xff).toInt())
}

private fun String.terminalColor(): TerminalColor = rgb().let { TerminalColor.rgb(it[0], it[1], it[2]) }
private fun String.jediTermColor(): com.jediterm.core.Color = rgb().let { com.jediterm.core.Color(it[0], it[1], it[2]) }
private fun String.awtColor(): Color = rgb().let { Color(it[0], it[1], it[2]) }

internal data class LocalShellProgram(
    val program: String,
    val arguments: List<String> = emptyList(),
    val environment: Map<String, String> = emptyMap()
)

private val shellEnvironmentAssignment = Regex("[A-Za-z_][A-Za-z0-9_]*=[^\\s]+")

/** Parses a shell program, its arguments, and simple leading VAR=value assignments. */
internal fun parseLocalShellProgram(configured: String): LocalShellProgram {
    val shell = configured.ifBlank { defaultLocalShell() }
    if (System.getProperty("os.name").startsWith("Windows", true)) return LocalShellProgram(shell)
    val parts = shell.trim().split(Regex("\\s+"))
    val assignmentCount = parts.indexOfFirst { !shellEnvironmentAssignment.matches(it) }.let { if (it < 0) parts.size else it }
    if (assignmentCount == parts.size) return LocalShellProgram(shell)
    return LocalShellProgram(
        program = parts[assignmentCount],
        arguments = parts.drop(assignmentCount + 1),
        environment = parts.take(assignmentCount).associate { it.substringBefore('=') to it.substringAfter('=') }
    )
}

internal fun localShellCommand(configured: String): List<String> = localShellCommand(parseLocalShellProgram(configured))

private fun localShellCommandWithArguments(shell: LocalShellProgram, vararg arguments: String): List<String> =
    if (System.getProperty("os.name").startsWith("Windows", true)) listOf(shell.program, "-NoLogo") + shell.arguments + arguments
    else listOf(shell.program) + shell.arguments + arguments

internal fun localShellCommand(shell: LocalShellProgram): List<String> =
    if (System.getProperty("os.name").startsWith("Windows", true)) listOf(shell.program, "-NoLogo") + shell.arguments
    else listOf(shell.program) + shell.arguments
internal fun defaultLocalShell(): String = if (System.getProperty("os.name").startsWith("Windows", true)) "powershell.exe" else System.getenv("SHELL") ?: "/bin/bash"
