package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.connectVerified
import dev.kaiterm.shared.database.MAX_SQL_SOURCE_BYTES
import com.jediterm.core.util.TermSize
import com.jediterm.terminal.TtyConnector
import com.pty4j.PtyProcess
import com.pty4j.PtyProcessBuilder
import dev.kaiterm.shared.database.DatabaseTerminalSession
import dev.kaiterm.shared.ssh.NativeSshBackend
import dev.kaiterm.shared.ssh.NativeSshConnection
import dev.kaiterm.shared.ssh.SshConnection
import dev.kaiterm.shared.ssh.SshForward
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

internal class DatabaseTtyConnector(private val spec: TerminalLaunchSpec) : TtyConnector {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val output = LinkedBlockingQueue<String>(256)
    private val exited = CountDownLatch(1)
    private var remaining = ""
    @Volatile private var stopped = false
    @Volatile private var monitor: DatabaseTerminalSession? = null
    private var sshProcess: PtyProcess? = null
    private var ssh: Pty4jConnector? = null
    private var forwardPort: Int? = null
    private var sshConnection: SshConnection? = null
    private var sshForward: SshForward? = null

    init {
        scope.launch {
            try {
                val params = checkNotNull(spec.database)
                val builtInSsh = spec.databaseSsh?.sshParams
                if (builtInSsh != null) {
                    // Built-in SSH client: a libssh2 direct-tcpip channel to the database host, no ssh program.
                    val connection = NativeSshBackend().connectVerified(builtInSsh, HostKeys.verifier(), HostKeys.knownHosts).getOrThrow()
                    sshConnection = connection
                    if (stopped) { connection.disconnect(); return@launch }
                    val forward = (connection as NativeSshConnection).openForward(params.host, params.port)
                    sshForward = forward
                    forwardPort = forward.port
                } else spec.databaseSsh?.let { route ->
                    val port = SocksProxyPortRegistry.reserve().also { forwardPort = it }
                    val host = if (params.host.contains(':')) "[${params.host}]" else params.host
                    val command = route.command.dropLast(1) + listOf("-N", "-o", "ExitOnForwardFailure=yes", "-L", "127.0.0.1:$port:$host:${params.port}", route.command.last())
                    val process = PtyProcessBuilder().setCommand(command.toTypedArray()).setEnvironment(HashMap(System.getenv())).setDirectory(route.directory).start()
                    sshProcess = process
                    val connector = Pty4jConnector(process, command, route.passwords, route.usernames, route.keyPassphrases, emptyList(), emptyMap())
                    ssh = connector
                    launch {
                        val buffer = CharArray(4096)
                        while (isActive && process.isAlive) {
                            val count = connector.read(buffer, 0, buffer.size)
                            if (count < 0) break
                            if (count > 0) output.put(String(buffer, 0, count))
                        }
                    }
                    withTimeout(params.timeoutSeconds.toLong() * 1000) {
                        while (true) {
                            check(process.isAlive) { "SSH forwarding failed." }
                            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 100) } }.isSuccess) break
                            delay(50)
                        }
                    }
                }
                val session = DatabaseTerminalSession.connect(params, forwardPort)
                monitor = session
                if (stopped) { session.close(); return@launch }
                session.selectSource = {
                    chooseFile(false)?.let { file ->
                        require(file.length() <= MAX_SQL_SOURCE_BYTES) { "SQL source files cannot exceed 32 MB." }
                        file.readText()
                    }
                }
                session.selectTee = { chooseFile(true)?.outputStream() }
                val reader = launch { session.output.collect { output.put(it.toString(StandardCharsets.UTF_8)) } }
                session.closed.first()
                reader.cancelAndJoin()
            } catch (error: Exception) {
                if (!stopped) output.put("\r\nDatabase connection failed: ${error.message}\r\n")
            } finally {
                close()
            }
        }
    }

    private fun chooseFile(save: Boolean): java.io.File? {
        var selected: java.io.File? = null
        SwingUtilities.invokeAndWait {
            val chooser = JFileChooser()
            if ((if (save) chooser.showSaveDialog(null) else chooser.showOpenDialog(null)) == JFileChooser.APPROVE_OPTION) selected = chooser.selectedFile
        }
        return selected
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
    override fun write(string: String) = send(string)
    fun send(string: String) {
        val session = monitor
        if (session != null) scope.launch { session.write(string.toByteArray()) } else ssh?.send(string)
    }
    fun runAction(commands: List<dev.kaiterm.shared.actions.ActionCommand>) {
        val session = monitor ?: return
        scope.launch {
            for (entry in commands) {
                if (entry.mode == dev.kaiterm.shared.actions.ActionCommandMode.Text) session.echoCommand(entry.command)
                if (!session.execute(entry.command)) break
            }
        }
    }
    override fun resize(size: TermSize) = Unit
    override fun getName() = "KaiTerm MySQL"
    override fun isConnected() = !stopped
    override fun ready() = remaining.isNotEmpty() || output.isNotEmpty()
    override fun waitFor(): Int { exited.await(); return 0 }
    override fun close() {
        if (stopped) return
        stopped = true
        monitor?.let { runBlocking { it.close() } }
        ssh?.close()
        sshProcess?.destroyForcibly()
        runBlocking {
            runCatching { sshForward?.close() }
            runCatching { sshConnection?.disconnect() }
        }
        // Only the external-ssh path reserved its port from the registry.
        if (sshForward == null) forwardPort?.let(SocksProxyPortRegistry::release)
        spec.databaseSsh?.releaseSocksProxyPort()
        spec.databaseSsh?.cleanupFiles?.forEach { runCatching { java.nio.file.Files.deleteIfExists(it) } }
        output.offer("")
        exited.countDown()
        scope.cancel()
    }
}
