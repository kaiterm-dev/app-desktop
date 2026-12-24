package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.normalizeAiMemoryText
import dev.kaiterm.shared.connection.connectionsInSelection
import dev.kaiterm.shared.ssh.FileTransferParams
import dev.kaiterm.shared.ssh.FileTransferSession
import dev.kaiterm.shared.ssh.NativeFileTransferBackend
import dev.kaiterm.shared.ssh.connectVerified
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

private const val MAX_OUTPUT_CHARS = 50_000
private const val MAX_SEARCH_MATCHES = 50
private const val MAX_JOBS = 50
private const val MAX_FILE_BYTES = 1_000_000
private const val SESSION_TRANSFER_CHUNK_BYTES = 6 * 1024
private const val SESSION_COMPARE_MAX_BYTES = 8 * 1024
private const val SESSION_PROBE =
    "printf 'cwd=%s\\nuser=%s\\nhost=%s\\nos=%s\\nshell=%s\\n' \"\$PWD\" \"\$(id -un)\" \"\$(hostname)\" \"\$(uname -sr)\" \"\$SHELL\""

internal enum class SessionFileTransferDirection { UPLOAD, DOWNLOAD }
internal data class SessionRemoteFile(val name: String, val directory: Boolean)

/** Reads a small text file through an existing shell terminal without exposing its contents in the terminal. */
internal suspend fun readSessionTextFile(target: LocalTerminalSession, path: String): String {
    check(target.connected) { "The session is not connected." }
    check(target.launchSpec.fileTransfer == null && target.launchSpec.database == null) { "Session ${target.id} does not run a shell." }
    check(!target.isAlternateScreenActive()) { "A full-screen program is running in this session." }
    claim(target)
    try {
        val command = "size=\$(wc -c < ${shellQuote(path)}) || exit 1; " +
            "[ \"\$size\" -le $SESSION_COMPARE_MAX_BYTES ] || { printf '%s\\n' 'File exceeds ${SESSION_COMPARE_MAX_BYTES / 1024} KiB.' >&2; exit 1; }; " +
            "base64 < ${shellQuote(path)}"
        val encoded = runSessionTransferCommand(target, command, suppressOutput = true).output
        val bytes = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrElse { error("Could not decode $path as a file.") }
        check(bytes.none { it == 0.toByte() }) { "$path is not a text file." }
        return bytes.toString(Charsets.UTF_8)
    } finally {
        busySessions.remove(target.id)
    }
}

/** Keeps the end of [text], where the latest output is, and says when the start was dropped. */
internal fun truncateOutput(text: String): String =
    if (text.length <= MAX_OUTPUT_CHARS) text else "[Earlier output truncated]\n" + text.takeLast(MAX_OUTPUT_CHARS)

/** The lines of [text] matching [regex] with [context] lines around each, numbered like grep -n ("n: match", "n- context"). */
internal fun searchOutput(text: String, regex: Regex, context: Int): String {
    val lines = text.lines()
    val hits = lines.indices.filter { regex.containsMatchIn(lines[it]) }.take(MAX_SEARCH_MATCHES)
    if (hits.isEmpty()) return "No matches."
    val shown = hits.flatMap { (it - context).coerceAtLeast(0)..(it + context).coerceAtMost(lines.lastIndex) }.toSortedSet()
    val matching = hits.toSet()
    val result = StringBuilder()
    var previous = -1
    for (index in shown) {
        if (previous >= 0 && index > previous + 1) result.append("--\n")
        result.append(index + 1).append(if (index in matching) ": " else "- ").append(lines[index]).append('\n')
        previous = index
    }
    return result.toString().trimEnd()
}

/** Thrown from a download callback to stop reading once enough was received. */
private class StopReading : RuntimeException()

/** The connection's user-approved AI memories: short host facts that may be stale, so verify before relying on them. */
private fun memoryTexts(item: DesktopConnection) = JsonArray((item.value["ai_memories"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("text") }.filter { it is JsonPrimitive && it.content.isNotBlank() })

private fun JsonObjectBuilder.putStrings(key: String, values: List<String>) {
    if (values.isNotEmpty()) putJsonArray(key) { values.forEach { add(JsonPrimitive(it)) } }
}

/**
 * A connection's non-secret settings and what is tied to it. Whitelisted field by field: the record also holds passwords and keys,
 * and action commands can embed secrets, so only action names are returned.
 */
internal fun connectionDetails(item: DesktopConnection, document: JsonObject, connections: List<DesktopConnection>, clusters: List<DesktopCluster>, openSessions: List<String>): JsonObject {
    val value = item.value
    val config = document["config"] as? JsonObject
    fun objects(source: JsonObject?, key: String) = (source?.get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    fun strings(key: String) = (value[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    fun connectionName(uuid: String) = connections.firstOrNull { it.uuid == uuid }?.name
    val identityUuid = value.jsonStringOrDefault("identity_uuid")
    val identity = objects(document, "encrypted_entities").firstOrNull { identityUuid.isNotBlank() && it.jsonStringOrDefault("uuid") == identityUuid }
    val actionNames = (objects(config, "ssh_actions") + objects(value, "ssh_actions")).associate { it.jsonStringOrDefault("uuid") to it.jsonStringOrDefault("name") }
    val allValues = connections.map(DesktopConnection::value)
    val port = value.jsonIntOrDefault("port")
    val user = identity?.jsonStringOrDefault("user").orEmpty().ifBlank { value.jsonStringOrDefault("auth_user") }
    return buildJsonObject {
        put("uuid", item.uuid)
        put("name", item.name)
        put("folder", item.folder)
        put("type", item.type)
        if (item.host.isNotBlank()) put("host", item.host)
        if (port > 0) put("port", port)
        if (user.isNotBlank()) put("user", user)
        if (identity != null) { put("identity", identity.jsonStringOrDefault("name")); put("identity_type", identity.jsonStringOrDefault("type")) }
        connectionName(value.jsonStringOrDefault("ssh_proxy_jump"))?.let { put("ssh_jump_host", it) }
        connectionName(value.jsonStringOrDefault("sftp_proxy_jump"))?.let { put("sftp_jump_host", it) }
        value.jsonStringOrDefault("ssh_persistence").takeIf { it == "screen" || it == "tmux" }?.let { put("persistence", it) }
        value.jsonStringOrDefault("database_name").takeIf(String::isNotBlank)?.let { put("database_name", it) }
        value.jsonStringOrDefault("database_route").takeIf(String::isNotBlank)?.let { put("database_route", it) }
        connectionName(value.jsonStringOrDefault("database_ssh_profile"))?.let { put("database_ssh_connection", it) }
        putStrings("before_connection_actions", strings("ssh_before_connection").mapNotNull(actionNames::get))
        putStrings("after_connection_actions", strings("ssh_after_connection").mapNotNull(actionNames::get))
        putStrings("clusters", clusters.filter { cluster ->
            connectionsInSelection(cluster.connectionUuids, cluster.folderPaths.toList(), allValues).any { it.jsonStringOrDefault("uuid") == item.uuid }
        }.map(DesktopCluster::name))
        val tunnels = objects(config, "tunnels").filter { it.jsonStringOrDefault("connection_uuid") == item.uuid }
        if (tunnels.isNotEmpty()) putJsonArray("tunnels") {
            tunnels.forEach { tunnel ->
                addJsonObject {
                    put("name", tunnel.jsonStringOrDefault("name"))
                    put("type", tunnel.jsonStringOrDefault("type").ifBlank { "local" })
                    put("listen_port", tunnel.jsonIntOrDefault("listen_port"))
                    if (tunnel.jsonStringOrDefault("target_host").isNotBlank()) { put("target_host", tunnel.jsonStringOrDefault("target_host")); put("target_port", tunnel.jsonIntOrDefault("target_port")) }
                }
            }
        }
        putStrings("open_sessions", openSessions)
        val memories = memoryTexts(item)
        if (memories.isNotEmpty()) put("memories", memories)
    }
}

/** A command started with run_command background, which get_job reports on. */
private class McpJob(val session: String, val command: String) {
    val startedAt = System.currentTimeMillis()
    @Volatile var finishedAt = 0L
    @Volatile var result: AiCommandResult? = null
    @Volatile var error: String? = null
    var coroutine: Job? = null
    val finished get() = finishedAt > 0
}

/** A file transfer started through MCP. Transfers continue after the tool reply so callers can poll progress. */
private class McpFileTransfer(
    val target: String,
    val direction: String,
    val localPath: String,
    val remotePath: String
) {
    val startedAt = System.currentTimeMillis()
    @Volatile var finishedAt = 0L
    @Volatile var transferredBytes = 0L
    @Volatile var totalBytes: Long? = null
    @Volatile var result: String? = null
    @Volatile var error: String? = null
    var coroutine: Job? = null
    val finished get() = finishedAt > 0
}

private val jobs = ConcurrentHashMap<String, McpJob>()
private val fileTransfers = ConcurrentHashMap<String, McpFileTransfer>()
// A session runs one command at a time: the terminal captures a single command's output.
private val busySessions = ConcurrentHashMap.newKeySet<String>()

private fun claim(session: LocalTerminalSession) =
    check(busySessions.add(session.id)) { "A command is already running in this session. Use get_job, wait_for_output or interrupt_session." }

private fun shellQuote(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"

internal fun searchConnections(connections: List<DesktopConnection>, query: String): List<DesktopConnection> =
    connections.filter { item ->
        listOf(item.uuid, item.name, item.folder, item.type, item.host).any { it.contains(query, ignoreCase = true) }
    }

private fun pruneJobs() {
    val excess = jobs.size - MAX_JOBS
    if (excess > 0) jobs.entries.filter { it.value.finished }.sortedBy { it.value.startedAt }.take(excess).forEach { jobs.remove(it.key) }
}

private fun pruneFileTransfers() {
    val excess = fileTransfers.size - MAX_JOBS
    if (excess > 0) fileTransfers.entries.filter { it.value.finished }.sortedBy { it.value.startedAt }.take(excess).forEach { fileTransfers.remove(it.key) }
}

private fun transferProgress(id: String, transfer: McpFileTransfer): JsonObject = buildJsonObject {
    put("transfer", id)
    put("target", transfer.target)
    put("direction", transfer.direction)
    put("local_path", transfer.localPath)
    put("remote_path", transfer.remotePath)
    put("running", !transfer.finished)
    put("transferred_bytes", transfer.transferredBytes)
    transfer.totalBytes?.let {
        put("total_bytes", it)
        if (it > 0) put("progress_percent", (transfer.transferredBytes * 100 / it).coerceAtMost(100))
    }
    put("duration_ms", (if (transfer.finished) transfer.finishedAt else System.currentTimeMillis()) - transfer.startedAt)
    transfer.result?.let { put("result", it) }
    transfer.error?.let { put("error", it) }
}

private suspend fun runInSession(target: LocalTerminalSession, line: String, hideOutput: Boolean = false, suppressOutput: Boolean = false): AiCommandResult =
    withContext(Dispatchers.IO) { target.runAiCommand(line, hideOutput = hideOutput, suppressOutput = suppressOutput) }
        ?: error("This session type cannot run commands.")

private suspend fun runSessionTransferCommand(target: LocalTerminalSession, command: String, suppressOutput: Boolean = false): AiCommandResult {
    val result = runInSession(target, command, hideOutput = true, suppressOutput = suppressOutput)
    check(result.ok) { result.output.ifBlank { "The transfer command exited with code ${result.exitCode}." } }
    return result
}

/** Lists one remote directory through the terminal shell, preserving its current privilege context. */
internal suspend fun listSessionRemoteFiles(target: LocalTerminalSession, directory: String): List<SessionRemoteFile> {
    check(target.connected) { "The session is not connected." }
    check(target.launchSpec.sshParams != null) { "Session ${target.id} is not an SSH terminal." }
    claim(target)
    try {
        val root = directory.ifBlank { "." }.removeSuffix("/").ifBlank { "/" }
        val command = "for entry in ${shellQuote(root)}/* ${shellQuote(root)}/.[!.]* ${shellQuote(root)}/..?*; do " +
            "[ -e \"\$entry\" ] || continue; if [ -d \"\$entry\" ]; then printf 'd'; else printf 'f'; fi; " +
            "printf '\\t'; basename \"\$entry\"; printf '\\n'; done"
        return runSessionTransferCommand(target, command, suppressOutput = true).output.lineSequence()
            .mapNotNull { line -> line.takeIf { it.length > 2 && it[1] == '\t' }?.let { SessionRemoteFile(it.substring(2), it[0] == 'd') } }
            .sortedWith(compareBy<SessionRemoteFile> { !it.directory }.thenBy { it.name.lowercase() })
            .toList()
    } finally {
        busySessions.remove(target.id)
    }
}

/** Transfers through the selected terminal's active shell, preserving its current sudo or root context. */
internal suspend fun transferSessionFile(
    target: LocalTerminalSession,
    direction: SessionFileTransferDirection,
    local: File,
    remote: String,
    alreadyClaimed: Boolean = false,
    overwriteLocal: Boolean = false,
    confirmRemoteOverwrite: suspend () -> Boolean = { false },
    onProgress: (transferred: Long, total: Long?) -> Unit = { _, _ -> }
): String {
    check(target.connected) { "The session is not connected." }
    check(target.launchSpec.sshParams != null) { "Session ${target.id} is not an SSH terminal." }
    check(!target.isAlternateScreenActive()) { "A full-screen program is running in this session." }
    if (!alreadyClaimed) claim(target)
    try {
        return when (direction) {
            SessionFileTransferDirection.UPLOAD -> {
                check(local.isFile) { "${local.path} is not a file." }
                val size = local.length()
                onProgress(0, size)
                val temporary = "$remote.kaiterm-${UUID.randomUUID()}"
                try {
                    val exists = runSessionTransferCommand(target, "if [ -e ${shellQuote(remote)} ] || [ -L ${shellQuote(remote)} ]; then printf 'yes'; fi", suppressOutput = true).output.trim() == "yes"
                    val overwrite = exists && confirmRemoteOverwrite()
                    check(!exists || overwrite) { "Remote path already exists." }
                    runSessionTransferCommand(target, "umask 077; : > ${shellQuote(temporary)}; printf 'Uploading 0%%\\n'")
                    local.inputStream().buffered().use { input: InputStream ->
                        val buffer = ByteArray(SESSION_TRANSFER_CHUNK_BYTES)
                        var uploaded = 0L
                        var reported = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            val encoded = Base64.getEncoder().encodeToString(buffer.copyOf(count))
                            uploaded += count
                            onProgress(uploaded, size)
                            val percentage = if (size > 0) (uploaded * 100 / size).toInt() else 100
                            runSessionTransferCommand(target, "if base64 -d </dev/null >/dev/null 2>&1; then printf %s ${shellQuote(encoded)} | base64 -d; else printf %s ${shellQuote(encoded)} | base64 -D; fi >> ${shellQuote(temporary)}", suppressOutput = true)
                            if (percentage in (reported + 1)..99) runSessionTransferCommand(target, "printf 'Uploading $percentage%%\\n'")
                            reported = maxOf(reported, percentage)
                        }
                    }
                    val finish = if (overwrite) "[ ! -d ${shellQuote(remote)} ] && mv -f ${shellQuote(temporary)} ${shellQuote(remote)}" else "ln ${shellQuote(temporary)} ${shellQuote(remote)} && rm ${shellQuote(temporary)}"
                    runSessionTransferCommand(target, "$finish && printf 'Uploading 100%%\\n'")
                    onProgress(size, size)
                } catch (failure: Throwable) {
                    runCatching { runSessionTransferCommand(target, "rm -f ${shellQuote(temporary)}") }
                    throw failure
                }
                "Uploaded $size bytes to $remote through session ${target.id}."
            }
            SessionFileTransferDirection.DOWNLOAD -> {
                check(overwriteLocal || !local.exists()) { "${local.path} already exists." }
                local.parentFile?.mkdirs()
                val destination = if (overwriteLocal) File.createTempFile(".kaiterm-", ".tmp", local.absoluteFile.parentFile) else local
                try {
                    val size = runSessionTransferCommand(target, "wc -c < ${shellQuote(remote)}", suppressOutput = true).output.trim().toLongOrNull()
                        ?: error("Could not read the remote file size.")
                    onProgress(0, size)
                    runSessionTransferCommand(target, "printf 'Downloading 0%%\\n'")
                    destination.outputStream().buffered().use { out ->
                        var offset = 0L
                        var reported = 0
                        while (offset < size) {
                            val encoded = runSessionTransferCommand(target, "dd if=${shellQuote(remote)} bs=$SESSION_TRANSFER_CHUNK_BYTES skip=${offset / SESSION_TRANSFER_CHUNK_BYTES} count=1 2>/dev/null | base64", suppressOutput = true).output
                            val bytes = Base64.getMimeDecoder().decode(encoded)
                            check(bytes.isNotEmpty()) { "The remote file ended before $size bytes were read." }
                            out.write(bytes)
                            offset += bytes.size
                            onProgress(offset, size)
                            val percentage = (offset * 100 / size).toInt()
                            if (percentage in (reported + 1)..99) runSessionTransferCommand(target, "printf 'Downloading $percentage%%\\n'")
                            reported = maxOf(reported, percentage)
                        }
                    }
                    check(destination.length() == size) { "The remote file changed while it was being transferred." }
                    if (overwriteLocal) java.nio.file.Files.move(destination.toPath(), local.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    runSessionTransferCommand(target, "printf 'Downloading 100%%\\n'")
                    onProgress(size, size)
                } catch (failure: Throwable) {
                    destination.delete()
                    throw failure
                }
                "Downloaded ${local.length()} bytes from $remote through session ${target.id}."
            }
        }
    } finally {
        busySessions.remove(target.id)
    }
}

/** Runs [line] and reports ok, output and duration; on timeout sends Ctrl-C and reports the screen tail. The caller holds the session's claim. */
private suspend fun runWithTimeout(target: LocalTerminalSession, line: String, timeoutSeconds: Int): JsonObject {
    val started = System.currentTimeMillis()
    return try {
        val result = withTimeout(timeoutSeconds * 1000L) { runInSession(target, line) }
        buildJsonObject { put("ok", result.ok); put("exit_code", result.exitCode); put("output", truncateOutput(result.output)); put("duration_ms", System.currentTimeMillis() - started) }
    } catch (_: TimeoutCancellationException) {
        target.abortAiCommand()
        buildJsonObject {
            put("ok", false)
            put("timed_out", true)
            put("output", "The command did not finish within $timeoutSeconds seconds; Ctrl-C was sent. Screen tail:\n" + truncateOutput(target.readText(50)))
            put("duration_ms", System.currentTimeMillis() - started)
        }
    }
}

/** Waits until [opened] is connected, failing with a message that says what the user may need to do in KaiTerm. */
private suspend fun awaitConnected(terminalState: TerminalWorkspaceState, opened: LocalTerminalSession, name: String, timeout: Int) {
    try {
        withTimeout(timeout * 1000L) {
            while (!opened.connected) {
                check(terminalState.session(opened.id) != null) { "The connection to \"$name\" was closed before it connected." }
                delay(150)
            }
        }
    } catch (_: TimeoutCancellationException) {
        error(
            if (opened.waitingForDecision) "\"$name\" is waiting for an answer in the KaiTerm window (for example a host key prompt). Session ${opened.id} is still open."
            else "\"$name\" did not connect within $timeout seconds. Session ${opened.id} is still open."
        )
    }
}

/**
 * The automation commands behind the MCP tools, one per tool. Returns null for any other command.
 * Runs on the UI thread; commands that wait return a future completed on [scope].
 */
internal fun mcpCommand(
    command: String,
    args: JsonObject,
    connections: List<DesktopConnection>,
    clusters: List<DesktopCluster>,
    terminalState: TerminalWorkspaceState,
    scope: CoroutineScope,
    document: () -> JsonObject,
    fileTransferParams: (DesktopConnection) -> FileTransferParams,
    saveMemory: (DesktopConnection, String) -> Unit,
    openConnection: (DesktopConnection) -> Unit,
    openConnectionInSplit: (DesktopConnection, String, SplitDirection) -> Unit
): CompletableFuture<JsonElement>? {
    fun text(name: String) = args[name]?.jsonPrimitive?.contentOrNull
    fun required(name: String) = text(name) ?: error("Missing \"$name\".")
    fun session(): LocalTerminalSession = terminalState.session(required("session")) ?: error("No session ${text("session")}. Use list_sessions to see the open ones.")
    fun done(value: JsonElement) = CompletableFuture.completedFuture(value)
    fun writable() = check(!McpServer.readOnly) { "KaiTerm's MCP server is read-only. The user can allow this in Settings > MCP Server." }
    /** Runs [block] on a short-lived SFTP session to [target], without opening a tab. */
    suspend fun <T> withTransfer(target: DesktopConnection, block: suspend (FileTransferSession) -> T): T = withContext(Dispatchers.IO) {
        val sftp = NativeFileTransferBackend().connectVerified(fileTransferParams(target), HostKeys.verifier(), HostKeys.knownHosts).getOrThrow()
        try { block(sftp) } finally { sftp.close() }
    }
    fun localFile(name: String) = File(required(name)).also { check(it.isAbsolute) { "\"$name\" must be an absolute path." } }
    fun findConnection(wanted: String): DesktopConnection {
        val matches = connections.filter { it.uuid == wanted }.ifEmpty { connections.filter { it.name == wanted } }
        return when (matches.size) {
            0 -> error("No connection with uuid or name \"$wanted\". Use list_connections.")
            1 -> matches.single()
            else -> error("${matches.size} connections are named \"$wanted\". Use the uuid from list_connections.")
        }
    }
    fun startFileTransfer(transfer: McpFileTransfer, block: suspend ((Long, Long?) -> Unit) -> String): JsonObject {
        val id = UUID.randomUUID().toString().take(8)
        fileTransfers[id] = transfer
        pruneFileTransfers()
        transfer.coroutine = scope.launch {
            try {
                transfer.result = block { transferred, total ->
                    transfer.transferredBytes = transferred
                    transfer.totalBytes = total
                }
            } catch (failure: Throwable) {
                transfer.error = if (failure is CancellationException) "Interrupted." else failure.message ?: failure.toString()
            } finally {
                transfer.finishedAt = System.currentTimeMillis()
            }
        }
        return transferProgress(id, transfer)
    }
    return when (command) {
        "list_connections" -> done(buildJsonObject {
            putJsonArray("connections") {
                connections.forEach { item ->
                    addJsonObject { put("uuid", item.uuid); put("name", item.name); put("folder", item.folder); put("type", item.type); if (item.host.isNotBlank()) put("host", item.host) }
                }
            }
            putJsonArray("clusters") { clusters.forEach { item -> addJsonObject { put("uuid", item.uuid); put("name", item.name) } } }
        })
        "search_connections" -> {
            val query = required("query").trim()
            check(query.isNotEmpty()) { "\"query\" must not be blank." }
            done(buildJsonObject {
                putJsonArray("connections") {
                    searchConnections(connections, query).forEach { item ->
                        addJsonObject { put("uuid", item.uuid); put("name", item.name); put("folder", item.folder); put("type", item.type); if (item.host.isNotBlank()) put("host", item.host) }
                    }
                }
            })
        }
        "list_sessions" -> done(buildJsonObject {
            putJsonArray("sessions") {
                terminalState.tabs.forEach { tab ->
                    sessionIds(tab.layout).mapNotNull(terminalState::session).forEach { item ->
                        addJsonObject { put("session", item.id); put("tab", tab.title); put("connection", item.title); put("connected", item.connected) }
                    }
                }
            }
        })
        "open_connection" -> {
            val target = findConnection(required("connection"))
            val timeout = args["timeout_seconds"]?.jsonPrimitive?.intOrNull ?: 30
            val direction = when (text("split")) {
                null -> null
                "horizontal" -> SplitDirection.HORIZONTAL
                "vertical" -> SplitDirection.VERTICAL
                else -> error("\"split\" must be \"horizontal\" or \"vertical\".")
            }
            if (direction == null) openConnection(target)
            else {
                val current = checkNotNull(terminalState.activeSessionId) { "No terminal is active to split." }
                openConnectionInSplit(target, current, direction)
            }
            val opened = checkNotNull(terminalState.activeSessionId?.let(terminalState::session)) { "KaiTerm did not open a terminal." }
            Automation.async(scope) {
                awaitConnected(terminalState, opened, target.name, timeout)
                buildJsonObject {
                    put("session", opened.id)
                    put("connection", target.name)
                    put("message", "Poll get_connection_status until status is open before sending commands, and check startup_actions_failure.")
                    val memories = memoryTexts(target)
                    if (memories.isNotEmpty()) put("memories", memories)
                }
            }
        }
        "get_connection_status" -> {
            val id = required("session")
            val target = terminalState.session(id)
            done(buildJsonObject {
                put("session", id)
                put("status", target?.connectionStatus() ?: "closed")
                target?.startupActionsFailure()?.takeIf(String::isNotBlank)?.let { put("startup_actions_failure", it) }
            })
        }
        "run_command" -> {
            writable()
            val target = session()
            val line = required("command")
            val timeout = args["timeout_seconds"]?.jsonPrimitive?.intOrNull ?: 60
            check(target.connected) { "The session is not connected." }
            check(!target.isAlternateScreenActive()) { "A full-screen program is running in this session. Use send_input and read_output." }
            claim(target)
            if (args["background"]?.jsonPrimitive?.booleanOrNull == true) {
                val job = McpJob(target.id, line)
                val id = UUID.randomUUID().toString().take(8)
                jobs[id] = job
                pruneJobs()
                job.coroutine = scope.launch {
                    try {
                        job.result = runInSession(target, line)
                    } catch (failure: Throwable) {
                        job.error = if (failure is CancellationException) "Interrupted." else failure.message ?: failure.toString()
                    } finally {
                        job.finishedAt = System.currentTimeMillis()
                        busySessions.remove(target.id)
                    }
                }
                done(buildJsonObject { put("job", id); put("session", target.id) })
            } else {
                Automation.async(scope) {
                    try { runWithTimeout(target, line, timeout) } finally { busySessions.remove(target.id) }
                }
            }
        }
        "get_job" -> {
            val id = required("job")
            val job = jobs[id] ?: error("No job $id.")
            done(buildJsonObject {
                put("job", id)
                put("session", job.session)
                put("command", job.command)
                put("running", !job.finished)
                put("duration_ms", (if (job.finished) job.finishedAt else System.currentTimeMillis()) - job.startedAt)
                job.result?.let { put("ok", it.ok); put("exit_code", it.exitCode); put("output", truncateOutput(it.output)) }
                job.error?.let { put("error", it) }
            })
        }
        "get_transfer_progress" -> {
            val id = required("transfer")
            done(transferProgress(id, fileTransfers[id] ?: error("No transfer $id.")))
        }
        "run_on_cluster" -> {
            writable()
            val wanted = required("cluster")
            val command = required("command")
            val timeout = args["timeout_seconds"]?.jsonPrimitive?.intOrNull ?: 60
            val matches = clusters.filter { it.uuid == wanted }.ifEmpty { clusters.filter { it.name == wanted } }
            check(matches.isNotEmpty()) { "No cluster with uuid or name \"$wanted\". Use list_connections." }
            check(matches.size == 1) { "${matches.size} clusters are named \"$wanted\". Use the uuid from list_connections." }
            val cluster = matches.single()
            val byUuid = connections.associateBy(DesktopConnection::uuid)
            val members = connectionsInSelection(cluster.connectionUuids, cluster.folderPaths.toList(), connections.map(DesktopConnection::value))
                .mapNotNull { byUuid[(it["uuid"] as? JsonPrimitive)?.content.orEmpty()] }
            check(members.isNotEmpty()) { "The cluster \"${cluster.name}\" has no connections." }
            val opened = members.map { member ->
                openConnection(member)
                member to checkNotNull(terminalState.activeSessionId?.let(terminalState::session)) { "KaiTerm did not open a terminal." }
            }
            Automation.async(scope) {
                val hosts = coroutineScope {
                    opened.map { (member, session) ->
                        async {
                            try {
                                awaitConnected(terminalState, session, member.name, 30)
                                withTimeout(30_000) {
                                    while (session.connectionStatus() == "opening") {
                                        check(terminalState.session(session.id) != null) { "The session was closed." }
                                        delay(150)
                                    }
                                }
                                check(session.connectionStatus() == "open") { "The session was closed." }
                                check(session.startupActionsFailure().isBlank()) { "Post-connection actions failed: ${session.startupActionsFailure()}" }
                                check(!session.isAlternateScreenActive()) { "A full-screen program is running in this session." }
                                claim(session)
                                val outcome = try { runWithTimeout(session, command, timeout) } finally { busySessions.remove(session.id) }
                                buildJsonObject { put("connection", member.name); put("session", session.id); outcome.forEach { (key, value) -> put(key, value) } }
                            } catch (failure: Exception) {
                                buildJsonObject { put("connection", member.name); put("session", session.id); put("ok", false); put("error", failure.message ?: failure.toString()) }
                            }
                        }
                    }.awaitAll()
                }
                buildJsonObject { putJsonArray("hosts") { hosts.forEach(::add) } }
            }
        }
        "get_session_info" -> {
            val target = session()
            val busy = target.id in busySessions
            val alternate = target.isAlternateScreenActive()
            fun info(extra: (kotlinx.serialization.json.JsonObjectBuilder) -> Unit = {}) = buildJsonObject {
                put("session", target.id)
                put("connected", target.connected)
                put("busy", busy)
                put("alternate_screen", alternate)
                put("startup_actions_finished", target.startupActionsFinished())
                target.startupActionsFailure().takeIf(String::isNotBlank)?.let { put("startup_actions_failure", it) }
                extra(this)
            }
            if (target.connectionStatus() != "open" || target.startupActionsFailure().isNotBlank() || busy || alternate) done(info())
            else {
                claim(target)
                Automation.async(scope) {
                    try {
                        val probe = withTimeoutOrNull(10_000) { runInSession(target, SESSION_PROBE, hideOutput = true) }
                        if (probe == null) target.abortAiCommand()
                        info { it.put("environment", probe?.output ?: "The shell did not answer within 10 seconds; a program may be running in the foreground. Ctrl-C was sent.") }
                    } finally {
                        busySessions.remove(target.id)
                    }
                }
            }
        }
        "wait_for_output" -> {
            val target = session()
            val regex = Regex(required("pattern"))
            val timeout = args["timeout_seconds"]?.jsonPrimitive?.intOrNull ?: 60
            Automation.async(scope) {
                val matched = withTimeoutOrNull(timeout * 1000L) {
                    var hit = regex.find(target.readText(200))?.value
                    while (hit == null) {
                        check(terminalState.session(target.id) != null) { "The session was closed." }
                        delay(200)
                        hit = regex.find(target.readText(200))?.value
                    }
                    hit
                }
                buildJsonObject {
                    put("matched", matched != null)
                    if (matched != null) put("match", matched)
                    put("output", truncateOutput(target.readText(50)))
                }
            }
        }
        "search_output" -> {
            val regex = Regex(required("pattern"))
            val context = (args["context_lines"]?.jsonPrimitive?.intOrNull ?: 2).coerceIn(0, 20)
            done(JsonPrimitive(truncateOutput(searchOutput(session().readText(Int.MAX_VALUE), regex, context))))
        }
        "send_input" -> {
            writable()
            val target = session()
            check(target.connected) { "The session is not connected." }
            target.send(required("text") + if (args["press_enter"]?.jsonPrimitive?.booleanOrNull == true) "\r" else "")
            done(JsonPrimitive("Sent."))
        }
        "interrupt_session" -> {
            writable()
            val target = session()
            check(target.connected) { "The session is not connected." }
            val eof = args["eof"]?.jsonPrimitive?.booleanOrNull == true
            if (!eof) {
                jobs.values.filter { it.session == target.id && !it.finished }.forEach { it.coroutine?.cancel() }
                fileTransfers.values.filter { it.target == target.id && !it.finished }.forEach { it.coroutine?.cancel() }
            }
            target.send(if (eof) "\u0004" else "\u0003")
            done(JsonPrimitive("Sent."))
        }
        "read_output" -> {
            val since = args["since"]?.jsonPrimitive?.intOrNull
            if (since != null) {
                val all = session().readText(Int.MAX_VALUE).lines()
                return done(buildJsonObject { put("cursor", all.size); put("output", truncateOutput(all.drop(since.coerceAtLeast(0)).joinToString("\n"))) })
            }
            val lines = (args["lines"]?.jsonPrimitive?.intOrNull ?: 200).coerceIn(1, 2000)
            done(JsonPrimitive(truncateOutput(session().readText(lines))))
        }
        "rename_session" -> {
            val target = session()
            val title = required("title").trim()
            check(title.isNotEmpty()) { "The title is empty." }
            terminalState.renameTabOf(target.id, title)
            done(JsonPrimitive("Renamed."))
        }
        "list_remote_files" -> {
            val target = findConnection(required("connection"))
            val path = text("path") ?: "."
            Automation.async(scope) {
                val entries = withTransfer(target) { it.list(path).getOrThrow() }
                buildJsonObject {
                    putJsonArray("entries") {
                        entries.sortedBy { it.name.lowercase() }.forEach { entry ->
                            addJsonObject { put("name", entry.name); put("directory", entry.directory); put("size", entry.size); put("permissions", entry.permissions) }
                        }
                    }
                }
            }
        }
        "read_remote_file" -> {
            val target = findConnection(required("connection"))
            val path = required("path")
            val limit = (args["max_bytes"]?.jsonPrimitive?.intOrNull ?: 100_000).coerceIn(1, MAX_FILE_BYTES)
            Automation.async(scope) {
                val data = ByteArrayOutputStream()
                var truncated = false
                withTransfer(target) { sftp ->
                    sftp.download(path) { buffer, length ->
                        val room = limit - data.size()
                        data.write(buffer, 0, minOf(length, room))
                        if (length > room) { truncated = true; throw StopReading() }
                    }.onFailure { if (it !is StopReading) throw it }
                }
                buildJsonObject { put("content", data.toString(Charsets.UTF_8)); put("truncated", truncated) }
            }
        }
        "write_remote_file" -> {
            writable()
            val target = findConnection(required("connection"))
            val path = required("path")
            val bytes = required("content").toByteArray(Charsets.UTF_8)
            check(bytes.size <= MAX_FILE_BYTES) { "The content is over 1 MB. Use upload_file." }
            Automation.async(scope) {
                withTransfer(target) { sftp -> ByteArrayInputStream(bytes).use { input -> sftp.upload(path) { input.read(it) }.getOrThrow() } }
                JsonPrimitive("Wrote ${bytes.size} bytes to $path.")
            }
        }
        "upload_file" -> {
            writable()
            val target = findConnection(required("connection"))
            val local = localFile("local_path")
            val path = required("remote_path")
            check(local.isFile) { "${local.path} is not a file." }
            done(startFileTransfer(McpFileTransfer(target.uuid, "upload", local.path, path)) { update ->
                val size = local.length()
                update(0, size)
                withTransfer(target) { sftp ->
                    local.inputStream().buffered().use { input: InputStream ->
                        var uploaded = 0L
                        sftp.upload(path) { buffer ->
                            input.read(buffer).also { count ->
                                if (count > 0) {
                                    uploaded += count
                                    update(uploaded, size)
                                }
                            }
                        }.getOrThrow()
                    }
                }
                "Uploaded $size bytes to $path."
            })
        }
        "download_file" -> {
            writable()
            val target = findConnection(required("connection"))
            val path = required("remote_path")
            val local = localFile("local_path")
            check(!local.exists()) { "${local.path} already exists." }
            done(startFileTransfer(McpFileTransfer(target.uuid, "download", local.path, path)) { update ->
                local.parentFile?.mkdirs()
                var downloaded = 0L
                update(0, null)
                try {
                    local.outputStream().buffered().use { out ->
                        withTransfer(target) { sftp ->
                            sftp.download(path) { buffer, length ->
                                out.write(buffer, 0, length)
                                downloaded += length
                                update(downloaded, null)
                            }.getOrThrow()
                        }
                    }
                } catch (failure: Throwable) {
                    local.delete()
                    throw failure
                }
                "Downloaded $downloaded bytes to ${local.path}."
            })
        }
        "transfer_session_file" -> {
            writable()
            val target = session()
            val direction = when (required("direction")) {
                "upload" -> SessionFileTransferDirection.UPLOAD
                "download" -> SessionFileTransferDirection.DOWNLOAD
                else -> error("\"direction\" must be \"upload\" or \"download\".")
            }
            val local = localFile("local_path")
            val remote = required("remote_path")
            claim(target)
            done(startFileTransfer(McpFileTransfer(target.id, direction.name.lowercase(), local.path, remote)) { update ->
                try {
                    transferSessionFile(target, direction, local, remote, alreadyClaimed = true, onProgress = update)
                } finally {
                    busySessions.remove(target.id)
                }
            })
        }
        "save_connection_memory" -> {
            writable()
            val target = findConnection(required("connection"))
            val memory = normalizeAiMemoryText(required("text"))
            check(memory.isNotEmpty()) { "The memory is empty." }
            saveMemory(target, memory)
            done(JsonPrimitive("Saved."))
        }
        "get_connection_details" -> {
            val target = findConnection(required("connection"))
            val title = target.name.ifBlank { target.host }
            val open = terminalState.tabs.flatMap { sessionIds(it.layout) }.mapNotNull(terminalState::session).filter { it.title == title }.map { it.id }
            done(connectionDetails(target, document(), connections, clusters, open))
        }
        "get_connection_memories" -> done(buildJsonObject { put("memories", memoryTexts(findConnection(required("connection")))) })
        "close_session" -> {
            writable()
            terminalState.close(session(), confirm = false)
            done(JsonPrimitive("Closed."))
        }
        else -> null
    }
}
