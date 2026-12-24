package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.AiCommandCapture
import dev.kaiterm.shared.ssh.connectVerified
import dev.kaiterm.shared.actions.StartupActionSpec
import com.jediterm.core.util.TermSize
import com.jediterm.terminal.TtyConnector
import dev.kaiterm.shared.ssh.ConnectionParams
import dev.kaiterm.shared.ssh.NativeSshBackend
import dev.kaiterm.shared.ssh.NativeSshConnection
import dev.kaiterm.shared.ssh.SshConnection
import dev.kaiterm.shared.ssh.SshTunnel
import dev.kaiterm.shared.ssh.TerminalSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue

// TtyConnector backed by the libssh2 native backend instead of a spawned OS process, same bridging
// pattern as DatabaseTtyConnector (DatabaseTerminal.kt): a LinkedBlockingQueue fed by a coroutine
// collecting the session's async output Flow, so JediTerm's synchronous read() can block on it.
//
// Host keys are verified through HostKeys.kt (known_hosts.json, with a prompt for unknown keys).
internal class Libssh2TtyConnector(
    private val params: ConnectionParams,
    private val persistenceName: String?,
    beforeActions: List<StartupActionSpec> = emptyList(),
    startupActions: List<StartupActionSpec> = emptyList(),
    passwords: List<String> = emptyList(),
    usernames: List<String> = emptyList(),
    keyPassphrases: List<String> = emptyList(),
    private val startupEnvironment: Map<String, String> = emptyMap(),
    commandStaggerMillis: Long = 0,
    private val socksProxyPort: Int? = null,
    onCurrentDirectory: (String) -> Unit = {}
) : TtyConnector {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val output = LinkedBlockingQueue<String>(256)
    private val exited = CountDownLatch(1)
    private var remaining = ""
    private val currentDirectoryTracker = CurrentDirectoryTracker(onCurrentDirectory)
    @Volatile private var stopped = false
    @Volatile private var connection: SshConnection? = null
    @Volatile private var socksProxy: SshTunnel? = null
    @Volatile private var terminal: TerminalSession? = null
    private val terminalReady = CompletableDeferred<TerminalSession>()
    // Input is written in order by one coroutine; a paste is several writes and must not be reordered or interleaved.
    // Input sent before the remote terminal opens (typing, an AI command) waits for it, as a local pty would hold it.
    private val input = SerialWriter(scope, { terminalReady.await().write(it) }, ::failInput)
    // The size JediTerm last asked for. It usually arrives while the connection is still being made, so it is kept and applied
    // as soon as the remote terminal exists; sizes are pushed one at a time, always the latest, so a quick sequence cannot land out of order.
    @Volatile private var requestedSize: TermSize? = null
    private var appliedSize: TermSize? = null
    private val sizeLock = kotlinx.coroutines.sync.Mutex()
    // Same before/after-connection startup-action engine the subprocess PTY path uses
    // (Pty4jConnector/ActionRunner in LocalTerminal.kt) -- shared so this delicate prompt-detection
    // logic isn't forked between the two connector implementations.
    private val actionRunner = ActionRunner(startupActions, passwords, usernames, keyPassphrases, startupEnvironment, ::rawWrite, commandStaggerMillis)
    var onLocalActionOutput: (String) -> Unit
        get() = actionRunner.onLocalActionOutput
        set(value) { actionRunner.onLocalActionOutput = value }
    var onShellReady: () -> Unit
        get() = actionRunner.onShellReady
        set(value) { actionRunner.onShellReady = value }
    var onActionsFinished: (Int, String) -> Unit
        get() = actionRunner.onActionsFinished
        set(value) { actionRunner.onActionsFinished = value }
    fun enqueueAction(action: DesktopAction) = actionRunner.enqueueAction(action)
    @Volatile private var aiCapture: AiOutputCapture? = null

    /** Types an AI-approved command into the shell and waits for its output and exit status, as Pty4jConnector does. */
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
            rawWrite("${captured.line}\r")
        }

    fun abortAiCommand() = rawWrite("\u0003")

    /** Writes input broadcast from another cluster terminal. */
    fun send(string: String) = rawWrite(string)

    private fun rawWrite(text: String) {
        input.write(text.toByteArray(StandardCharsets.UTF_8))
    }

    init {
        scope.launch {
            try {
                for ((actionIndex, action) in beforeActions.withIndex()) {
                    for (command in action.commands) {
                        val code = runLocalActionCommand(command.command, startupEnvironment, action.suppressOutput, actionIndex, action.name, actionRunner.onLocalActionOutput)
                        if (code != 0) {
                            output.put("\r\nBefore-connection action \"${action.name}\" failed with exit code $code.\r\n")
                            return@launch
                        }
                    }
                }
                val backend = NativeSshBackend()
                val connectResult = backend.connectVerified(params, HostKeys.verifier(), HostKeys.knownHosts)
                val session = connectResult.getOrThrow()
                connection = session
                if (stopped) { session.disconnect(); return@launch }
                if (socksProxyPort != null) {
                    socksProxy = (session as NativeSshConnection).openTunnel("127.0.0.1", socksProxyPort, null)
                }
                if (stopped) { socksProxy?.close(); session.disconnect(); return@launch }
                val initialSize = requestedSize
                val terminalSession = session.openTerminal(initialSize?.columns ?: 100, initialSize?.rows ?: 30, persistenceCommand()).getOrThrow()
                appliedSize = initialSize
                terminal = terminalSession
                terminalReady.complete(terminalSession)
                pushSize()
                if (stopped) { terminalSession.close(); session.disconnect(); return@launch }
                val reader = launch {
                    val decoder = Utf8ChunkDecoder()
                    terminalSession.output.collect { chunk ->
                        val text = currentDirectoryTracker.filter(decoder.decode(chunk))
                        aiCapture?.let { if (it.feed(text)) aiCapture = null }
                        val filtered = actionRunner.filter(text)
                        if (filtered.isNotEmpty()) output.put(linkifyTerminalUrls(filtered))
                    }
                }
                terminalSession.closed.first()
                reader.cancelAndJoin()
            } catch (error: Exception) {
                if (!stopped) output.put("\r\nSSH connection failed: ${error.message}\r\n")
            } finally {
                close()
            }
        }
    }

    // Same tmux/screen invocation the subprocess ssh path appends as its trailing remote command
    // (SshConnection.kt's resolveSsh), sent here as an SSH "exec" request instead of a trailing argv
    // entry, so a --libssh2 session lands in the identical named session a subprocess one would.
    private fun persistenceCommand(): String? {
        val name = persistenceName ?: return null
        return when (params.protocolSettings.persistence) {
            "tmux" -> "command -v tmux >/dev/null 2>&1 || { printf 'KaiTerm: tmux is not installed.\\n'; exit 127; }; exec tmux -L '$name' new-session -A -s '$name'"
            "screen" -> "command -v screen >/dev/null 2>&1 || { printf 'KaiTerm: screen is not installed.\\n'; exit 127; }; exec screen -xRR -S '$name'"
            else -> null
        }
    }

    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        while (remaining.isEmpty()) {
            if (stopped && output.isEmpty()) return -1
            remaining = try {
                output.take()
            } catch (error: InterruptedException) {
                if (stopped) return -1
                throw error
            }
        }
        val count = minOf(length, remaining.length)
        remaining.toCharArray(buffer, offset, 0, count)
        remaining = remaining.drop(count)
        return count
    }

    override fun write(bytes: ByteArray) = write(String(bytes, StandardCharsets.UTF_8))
    override fun write(string: String) = rawWrite(string)

    override fun resize(size: TermSize) {
        requestedSize = size
        pushSize()
    }

    private fun pushSize() {
        if (terminal == null) return
        scope.launch {
            sizeLock.withLock {
                val size = requestedSize ?: return@withLock
                val session = terminal ?: return@withLock
                if (size == appliedSize) return@withLock
                appliedSize = size
                runCatching { session.resize(size.columns, size.rows) }
            }
        }
    }

    private fun failInput(error: Throwable) {
        if (stopped) return
        output.clear()
        output.offer("\r\nSSH terminal input failed: ${error.message ?: "Unknown error"}\r\n")
        close()
    }

    override fun getName() = "KaiTerm SSH (libssh2)"
    override fun isConnected() = !stopped
    override fun ready() = remaining.isNotEmpty() || output.isNotEmpty()
    override fun waitFor(): Int { exited.await(); return 0 }

    override fun close() {
        if (stopped) return
        stopped = true
        aiCapture?.let { aiCapture = null; it.fail() }
        runBlocking {
            runCatching { socksProxy?.close() }
            runCatching { terminal?.close() }
            runCatching { connection?.disconnect() }
        }
        input.close()
        output.offer("")
        exited.countDown()
        scope.cancel()
    }
}

/** Decodes UTF-8 that arrives in arbitrary chunks, keeping a character split across two chunks for the next one. */
internal class Utf8ChunkDecoder {
    private val decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)
    private var pending = ByteArray(0)

    fun decode(chunk: ByteArray): String {
        val input = ByteBuffer.wrap(pending + chunk)
        val text = CharBuffer.allocate(input.remaining())
        decoder.decode(input, text, false)
        pending = ByteArray(input.remaining()).also { input.get(it) }
        return text.flip().toString()
    }
}
