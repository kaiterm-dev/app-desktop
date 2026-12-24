package dev.kaiterm.desktop

import dev.kaiterm.shared.automation.tunnelBindHost
import dev.kaiterm.shared.automation.tunnelOpenUrl
import dev.kaiterm.shared.automation.validateTunnel
import dev.kaiterm.shared.ssh.NativeSshBackend
import dev.kaiterm.shared.ssh.NativeSshConnection
import dev.kaiterm.shared.ssh.SshConnection
import dev.kaiterm.shared.ssh.connectVerified
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.awt.Desktop
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class TunnelManager : AutoCloseable {
    private data class Running(
        val connection: SshConnection,
        val closeTunnel: suspend () -> Unit,
        val route: TerminalLaunchSpec,
        val endpoint: String,
        val localPort: Int?
    ) : AutoCloseable {
        private val closed = AtomicBoolean()

        fun isActive() = !closed.get()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runBlocking {
                runCatching { closeTunnel() }
                runCatching { connection.disconnect() }
            }
            localPort?.let(SocksProxyPortRegistry::release)
            route.discard()
        }
    }

    private val running = ConcurrentHashMap<String, Running>()
    private val starting = mutableSetOf<String>()
    private var closed = false

    fun isRunning(uuid: String): Boolean = running[uuid]?.isActive() == true
    fun endpoint(uuid: String): String = running[uuid]?.takeIf { it.isActive() }?.endpoint.orEmpty()
    @Synchronized fun isStarting(uuid: String): Boolean = uuid in starting

    suspend fun start(tunnel: JsonObject, document: JsonObject, configDirectory: java.nio.file.Path) {
        val uuid = tunnel.string("uuid")
        require(uuid.isNotBlank()) { "Tunnel is missing its ID." }
        require(tunnel.string("name").isNotBlank()) { "Tunnel is missing its name." }
        validateTunnel(tunnel)?.let { throw IllegalArgumentException(it) }
        synchronized(this) { if (closed || isRunning(uuid) || !starting.add(uuid)) return }
        var pendingRoute: TerminalLaunchSpec? = null
        var pendingConnection: SshConnection? = null
        var pendingLocalPort: Int? = null
        var started: Running? = null
        var completed = false
        try {
            withContext(Dispatchers.IO) {
                val connection = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    .firstOrNull { it.string("uuid") == tunnel.string("connection_uuid") && it.string("type").ifBlank { "ssh" } == "ssh" }
                    ?: error("Choose an SSH connection for this tunnel.")
                val type = tunnel.string("type").ifBlank { "local" }
                val requestedPort = tunnel.int("listen_port", 0)
                val localPort = if (type == "remote") null else SocksProxyPortRegistry.reserve(requestedPort).also { pendingLocalPort = it }
                val listenPort = localPort ?: requestedPort
                val route = SshConnectionResolver(document, configDirectory).resolve(connection).also { pendingRoute = it }
                val nativeConnection = NativeSshBackend().connectVerified(checkNotNull(route.sshParams), HostKeys.verifier(), HostKeys.knownHosts)
                    .getOrThrow() as NativeSshConnection
                pendingConnection = nativeConnection
                ensureActive()
                val bindHost = tunnelBindHost(tunnel)
                val target = tunnel.string("target_host") to tunnel.int("target_port", 0)
                val closeTunnel: suspend () -> Unit = when (type) {
                    "local" -> nativeConnection.openTunnel(bindHost, listenPort, target).let { native -> { native.close() } }
                    "dynamic" -> nativeConnection.openTunnel(bindHost, listenPort, null).let { native -> { native.close() } }
                    "remote" -> nativeConnection.openRemoteTunnel(bindHost, listenPort, target).let { remote -> { remote.close() } }
                    else -> error("Unsupported tunnel type: $type")
                }
                val endpoint = if (type == "dynamic") "socks5://$bindHost:$listenPort" else "$bindHost:$listenPort"
                val entry = Running(nativeConnection, closeTunnel, route, endpoint, localPort).also { started = it }
                synchronized(this@TunnelManager) {
                    ensureActive()
                    check(!closed) { "Tunnel manager is closed." }
                    running[uuid] = entry
                }
                pendingConnection = null
                pendingRoute = null
                pendingLocalPort = null
                if (tunnel.string("open_url").isNotBlank()) openUrl(tunnel)
            }
            completed = true
        } finally {
            if (!completed) {
                val entry = started
                if (entry != null) {
                    running.remove(uuid, entry)
                    entry.close()
                } else {
                    pendingConnection?.let { runBlocking { it.disconnect() } }
                    pendingLocalPort?.let(SocksProxyPortRegistry::release)
                    pendingRoute?.discard()
                }
            }
            synchronized(this) { starting.remove(uuid) }
        }
    }

    fun stop(uuid: String) {
        running.remove(uuid)?.close()
    }

    fun openUrl(tunnel: JsonObject) {
        val active = running[tunnel.string("uuid")]?.takeIf { it.isActive() }
            ?: error("Start the tunnel before opening its endpoint.")
        val port = active.localPort ?: tunnel.int("listen_port", 0)
        Desktop.getDesktop().browse(URI(tunnelOpenUrl(tunnel, port)))
    }

    override fun close() {
        val entries = synchronized(this) {
            closed = true
            running.values.toList().also { running.clear() }
        }
        entries.forEach(Running::close)
    }
}

private fun JsonObject.string(name: String): String = this[name]?.jsonPrimitive?.contentOrNull.orEmpty()
private fun JsonObject.int(name: String, default: Int): Int = jsonIntOrDefault(name, default)
