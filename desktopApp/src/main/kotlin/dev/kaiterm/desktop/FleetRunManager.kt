package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.cleanActionOutput
import dev.kaiterm.shared.automation.FleetHostResult
import dev.kaiterm.shared.automation.FleetRun
import dev.kaiterm.shared.automation.FleetRunEngine
import dev.kaiterm.shared.automation.FleetRunState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

@Stable
internal class FleetRunManager : AutoCloseable {
    val runs = mutableStateMapOf<String, FleetRunState>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val engines = ConcurrentHashMap<String, FleetRunEngine>()
    private val connectors = ConcurrentHashMap<String, Libssh2TtyConnector>()

    fun start(runbook: JsonObject, document: JsonObject, configDirectory: Path) {
        val uuid = runbook.text("uuid")
        if (uuid.isBlank() || jobs[uuid]?.isActive == true) return
        val engine = FleetRunEngine { state -> Snapshot.withMutableSnapshot { runs[uuid] = state } }
        engines[uuid] = engine
        runs[uuid] = FleetRunState(FleetRun.RUNNING)
        jobs[uuid] = scope.launch {
            try {
                engine.run(runbook, document) { connection, action, onConnected ->
                    runTarget(uuid, connection, action, document, configDirectory, onConnected)
                }
            } catch (_: CancellationException) {
            } finally {
                connectors.remove(uuid)?.close()
                engines.remove(uuid)
                jobs.remove(uuid)
            }
        }
    }

    fun stop(uuid: String) {
        engines[uuid]?.markCancelling()
        jobs[uuid]?.cancel()
        connectors.remove(uuid)?.close()
    }

    private suspend fun runTarget(uuid: String, connection: JsonObject, action: JsonObject, document: JsonObject, configDirectory: Path, onConnected: () -> Unit): FleetHostResult {
        var route: TerminalLaunchSpec? = null
        var connected = false
        var actionError = ""
        var activeConnector: Libssh2TtyConnector? = null
        val output = StringBuilder()
        fun capturedOutput() = cleanActionOutput(output.toString(), route?.startupActions.orEmpty().flatMap { it.commands }.map { it.command })
        return try {
            val resolved = SshConnectionResolver(document, configDirectory).resolveRunbookAction(connection, action).also { route = it }
            val connector = Libssh2TtyConnector(
                params = checkNotNull(resolved.sshParams),
                persistenceName = null,
                beforeActions = resolved.beforeActions,
                startupActions = resolved.startupActions,
                passwords = resolved.passwords,
                usernames = resolved.usernames,
                keyPassphrases = resolved.keyPassphrases,
                startupEnvironment = resolved.startupEnvironment,
                commandStaggerMillis = resolved.commandStaggerMillis
            )
            connectors[uuid] = connector
            activeConnector = connector
            val buffer = CharArray(4096)
            connector.onShellReady = { connected = true; output.clear(); onConnected() }
            connector.onActionsFinished = { code, error -> actionError = error; connector.send("exit $code\r") }
            connector.onLocalActionOutput = { output.append(it).append('\n') }
            while (true) {
                val wasConnected = connected
                val count = connector.read(buffer, 0, buffer.size)
                if (count < 0) break
                if (count > 0 && (wasConnected || !connected)) {
                    output.append(buffer, 0, count)
                    if (output.length > 8000) output.delete(0, output.length - 8000)
                }
            }
            connector.waitFor()
            connectors.remove(uuid, connector)
            val cleaned = capturedOutput()
            if (!connected) FleetRunEngine.notConnected(cleaned.ifBlank { "SSH connection closed before the shell was ready." })
            else if (actionError.isBlank()) FleetRunEngine.passed(cleaned)
            else FleetRunEngine.actionFailed(cleaned, actionError)
        } catch (error: Exception) {
            if (connected) FleetRunEngine.actionFailed(capturedOutput(), error.message ?: "Runbook action failed.")
            else FleetRunEngine.notConnected(listOf(capturedOutput(), error.message ?: "Connection failed.").filter(String::isNotBlank).joinToString("\n"))
        } finally {
            activeConnector?.let { connector -> connectors.remove(uuid, connector); connector.close() }
            route?.discard()
        }
    }

    override fun close() {
        connectors.values.forEach(Libssh2TtyConnector::close)
        connectors.clear()
        scope.cancel()
    }
}

private fun JsonObject.text(key: String): String = jsonStringOrDefault(key)
