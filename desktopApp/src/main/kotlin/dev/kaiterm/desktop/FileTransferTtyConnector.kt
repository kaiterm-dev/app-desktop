package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.connectVerified
import com.jediterm.core.util.TermSize
import com.jediterm.terminal.TtyConnector
import dev.kaiterm.shared.ssh.FileTransferProtocol
import dev.kaiterm.shared.ssh.FileTransferSession
import dev.kaiterm.shared.ssh.NativeFileTransferBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue

/**
 * SFTP (libssh2) or FTP (the shared FTP client) in a terminal tab: a [FileTransferShell] command line instead of the
 * external `sftp` / `ftp` programs. The same bridging pattern as [DatabaseTtyConnector]: a queue feeds JediTerm's
 * blocking read(), and keystrokes are relayed to the shell in order.
 */
internal class FileTransferTtyConnector(private val spec: TerminalLaunchSpec) : TtyConnector {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val output = LinkedBlockingQueue<String>(256)
    private val input = Channel<String>(256)
    private val exited = CountDownLatch(1)
    private var remaining = ""
    @Volatile private var stopped = false
    @Volatile private var session: FileTransferSession? = null
    @Volatile private var shell: FileTransferShell? = null
    private val params = checkNotNull(spec.fileTransfer)
    private val protocolName = if (params.protocol == FileTransferProtocol.SFTP) "sftp" else "ftp"

    init {
        scope.launch {
            try {
                for ((actionIndex, action) in spec.beforeActions.withIndex()) {
                    for (command in action.commands) {
                        val code = runLocalActionCommand(command.command, spec.startupEnvironment, action.suppressOutput, actionIndex, action.name) { text ->
                            text.replace("\r\n", "\n").split('\n').forEach { output.put(it + "\r\n") }
                        }
                        if (code != 0) {
                            output.put("\r\nBefore-connection action \"${action.name}\" failed with exit code $code.\r\n")
                            return@launch
                        }
                    }
                }
                output.put("Connecting to ${params.host}...\r\n")
                // SFTP host keys and FTPS certificates are both pinned by fingerprint (see HostKeys).
                val connected = NativeFileTransferBackend().connectVerified(params, HostKeys.verifier(), HostKeys.knownHosts).getOrThrow()
                session = connected
                if (stopped) { connected.close(); return@launch }
                val commandLine = FileTransferShell(connected, "$protocolName> ", { output.put(it) }, ::close)
                shell = commandLine
                output.put("Connected to ${params.host}. Type help for the list of commands.\r\n")
                commandLine.start()
                for (text in input) commandLine.receive(text)
            } catch (error: Exception) {
                if (!stopped) output.put("\r\nConnection failed: ${error.message}\r\n")
            } finally {
                close()
            }
        }
    }

    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        while (remaining.isEmpty()) {
            if (stopped && output.isEmpty()) return -1
            remaining = try {
                linkifyTerminalUrls(output.take())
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

    override fun write(string: String) {
        // The shell is busy while a transfer runs, so Ctrl+C has to reach it before the queued keystrokes do.
        if ('\u0003' in string) shell?.abort()
        if (!input.trySend(string).isSuccess && !stopped) {
            output.clear()
            output.offer("\r\nTerminal input buffer is full. Connection closed.\r\n")
            close()
        }
    }

    override fun resize(size: TermSize) = Unit
    override fun getName() = "KaiTerm ${protocolName.uppercase()}"
    override fun isConnected() = !stopped
    override fun ready() = remaining.isNotEmpty() || output.isNotEmpty()
    override fun waitFor(): Int { exited.await(); return 0 }

    override fun close() {
        if (stopped) return
        stopped = true
        input.close()
        runBlocking { runCatching { session?.close() } }
        spec.cleanupFiles.forEach { runCatching { java.nio.file.Files.deleteIfExists(it) } }
        output.offer("")
        exited.countDown()
        scope.cancel()
    }
}
