package dev.kaiterm.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

/**
 * KaiTerm's Model Context Protocol server: MCP Streamable HTTP on loopback, hosted by the running app and off
 * unless enabled in Settings. Every request needs the bearer token, and tool calls run in the app through
 * [Automation.execute], the same path as the automation socket.
 */
internal const val MCP_SERVER_SETTING = "mcp_server_enabled"
internal const val MCP_READ_ONLY_SETTING = "mcp_server_read_only"
internal const val MCP_PORT_SETTING = "mcp_server_port"
internal const val MCP_TOKEN_SETTING = "mcp_server_token"
internal const val MCP_DEFAULT_PORT = 47600
private const val MAX_BODY_BYTES = 1_000_000

private val supportedProtocolVersions = listOf("2025-06-18", "2025-03-26", "2024-11-05")

private class McpTool(val name: String, val description: String, val properties: Map<String, Pair<String, String>>, val required: List<String>)

private const val SESSION = "Session id from list_sessions or open_connection."

private val mcpTools = listOf(
    McpTool("list_connections", "List the saved connections (uuid, name, folder, type, host) and clusters of the user's KaiTerm. Use the uuid or exact name with open_connection.", emptyMap(), emptyList()),
    McpTool("search_connections", "Search saved connections by case-insensitive text in their uuid, name, folder, type or host. Use the returned uuid with connection tools.", mapOf(
        "query" to ("string" to "Text to search for.")
    ), listOf("query")),
    McpTool("list_sessions", "List the open terminal sessions: session id, tab title, connection name and whether each is connected. Use the session id with the other session tools.", emptyMap(), emptyList()),
    McpTool("open_connection", "Open a saved connection in a new KaiTerm terminal tab, or split the current terminal when split is horizontal or vertical. Wait until it is connected and return its session id and the connection's approved memories, if any. Poll get_connection_status until status is open before sending commands; check for startup_actions_failure. The user sees the tab or split in KaiTerm.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "split" to ("string" to "Optional split direction: horizontal or vertical. Splits the current terminal."),
        "timeout_seconds" to ("integer" to "How long to wait for the connection, default 30.")
    ), listOf("connection")),
    McpTool("get_connection_status", "Get a session's connection status: opening while connecting or running post-connection actions, open when those actions have finished, or closed. If startup actions failed, startup_actions_failure describes the error; review it before sending commands.", mapOf("session" to ("string" to SESSION)), listOf("session")),
    McpTool("run_command", "Run one shell command in a session and return whether it succeeded, its exit code, its output and its duration. Keep commands human-readable: before calling this tool, explain the exact command plainly and wait for the user's acknowledgement. The command is visible in the user's terminal. Not for interactive programs: use send_input for those. On timeout Ctrl-C is sent and the partial output is returned. With background the command is not timed out: it returns a job id at once, then use get_job. A session runs one command at a time, and each command runs in its own subshell with no input, so cd, export, su and sudo -i do not carry over to the next call: use absolute paths, chain with &&, use sudo -n, or open a root shell with send_input.", mapOf(
        "session" to ("string" to SESSION),
        "command" to ("string" to "The shell command to run."),
        "timeout_seconds" to ("integer" to "Maximum run time, default 60. Ignored with background."),
        "background" to ("boolean" to "Return a job id immediately for a long command, default false.")
    ), listOf("session", "command")),
    McpTool("get_job", "Get the status of a background command: whether it is still running, and when finished whether it succeeded, its output and its duration.", mapOf("job" to ("string" to "Job id returned by run_command with background.")), listOf("job")),
    McpTool("run_on_cluster", "Open every connection of a saved cluster in new KaiTerm tabs, run one command in each in parallel and return each host's result. Before calling this tool, explain the exact command and target cluster plainly, then wait for the user's acknowledgement. The tabs stay open. Use list_connections for the clusters.", mapOf(
        "cluster" to ("string" to "Cluster uuid or exact cluster name."),
        "command" to ("string" to "The shell command to run on every host."),
        "timeout_seconds" to ("integer" to "Maximum run time per host, default 60.")
    ), listOf("cluster", "command")),
    McpTool("get_session_info", "Get a session's working directory, user, host, OS and shell, whether it is busy with a command or showing a full-screen program, and whether its post-connection actions finished or failed. Runs a short read-only probe when the session is idle.", mapOf("session" to ("string" to SESSION)), listOf("session")),
    McpTool("wait_for_output", "Wait until a regular expression appears on a session's screen or scrollback (text already there counts), for example a prompt after a long build. Returns whether it matched and the screen tail.", mapOf(
        "session" to ("string" to SESSION),
        "pattern" to ("string" to "Regular expression to look for."),
        "timeout_seconds" to ("integer" to "How long to wait, default 60.")
    ), listOf("session", "pattern")),
    McpTool("search_output", "Search a session's whole scrollback for a regular expression and return the matching lines with their line numbers and context, instead of reading all of it.", mapOf(
        "session" to ("string" to SESSION),
        "pattern" to ("string" to "Regular expression to look for."),
        "context_lines" to ("integer" to "Lines of context around each match, default 2, maximum 20.")
    ), listOf("session", "pattern")),
    McpTool("send_input", "Send raw keystrokes to a session, for interactive programs, answering prompts or control characters (for example \\u0003 for Ctrl-C). When press_enter submits a command, explain the exact text plainly and wait for the user's acknowledgement first. Use read_output afterwards to see the result.", mapOf(
        "session" to ("string" to SESSION),
        "text" to ("string" to "The text to type, sent exactly as given."),
        "press_enter" to ("boolean" to "Also press Enter after the text, default false.")
    ), listOf("session", "text")),
    McpTool("interrupt_session", "Send Ctrl-C to a session, and stop tracking a background command running in it. With eof it sends Ctrl-D instead.", mapOf(
        "session" to ("string" to SESSION),
        "eof" to ("boolean" to "Send Ctrl-D instead of Ctrl-C, default false.")
    ), listOf("session")),
    McpTool("read_output", "Read the visible screen and the scrollback tail of a session as plain text. With since, return only the lines after that cursor, as JSON with the new cursor, to avoid rereading output.", mapOf(
        "session" to ("string" to SESSION),
        "lines" to ("integer" to "How many of the last lines to return, default 200, maximum 2000. Ignored with since."),
        "since" to ("integer" to "Cursor from a previous read_output with since; 0 returns everything and a cursor. It counts lines, so lines rewritten in place or dropped from scrollback can be missed.")
    ), listOf("session")),
    McpTool("list_remote_files", "List a directory over SFTP on a saved connection, without opening a tab.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "path" to ("string" to "Remote directory, default the login directory.")
    ), listOf("connection")),
    McpTool("read_remote_file", "Read a remote text file over SFTP on a saved connection, without opening a tab.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "path" to ("string" to "Remote file path."),
        "max_bytes" to ("integer" to "Maximum bytes to read, default 100000, maximum 1000000. A longer file is cut and marked truncated.")
    ), listOf("connection", "path")),
    McpTool("write_remote_file", "Write text to a remote file over SFTP on a saved connection, replacing it. At most 1 MB; use upload_file for more.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "path" to ("string" to "Remote file path."),
        "content" to ("string" to "The file's new content.")
    ), listOf("connection", "path", "content")),
    McpTool("upload_file", "Start an upload from this computer to a saved connection over SFTP, replacing the remote file. Returns a transfer id immediately; use get_transfer_progress to poll it.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "local_path" to ("string" to "Absolute path of the local file."),
        "remote_path" to ("string" to "Remote file path.")
    ), listOf("connection", "local_path", "remote_path")),
    McpTool("download_file", "Start a remote-file download over SFTP. Refuses to replace an existing local file. Returns a transfer id immediately; use get_transfer_progress to poll it.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "remote_path" to ("string" to "Remote file path."),
        "local_path" to ("string" to "Absolute path for the new local file.")
    ), listOf("connection", "remote_path", "local_path")),
    McpTool("transfer_session_file", "Start an upload or download through the existing SSH terminal channel. Commands run in that shell's current privilege context, so an active sudo or root shell applies. It requires the terminal to be idle at a shell prompt, never opens another SSH connection, and refuses to replace an existing destination file. Returns a transfer id immediately; use get_transfer_progress to poll it.", mapOf(
        "session" to ("string" to SESSION),
        "direction" to ("string" to "upload to send local_path to remote_path, or download to save remote_path at local_path."),
        "local_path" to ("string" to "Absolute local source path for upload or new destination path for download."),
        "remote_path" to ("string" to "Remote source or destination file path.")
    ), listOf("session", "direction", "local_path", "remote_path")),
    McpTool("get_transfer_progress", "Get a started upload or download's byte progress, running state, duration, and final result or error. Transfers with a known total include a percentage.", mapOf(
        "transfer" to ("string" to "Transfer id returned by upload_file, download_file, or transfer_session_file.")
    ), listOf("transfer")),
    McpTool("rename_session", "Rename a session's terminal tab, for example to the task being done, so the user can follow along.", mapOf(
        "session" to ("string" to SESSION),
        "title" to ("string" to "The new tab title.")
    ), listOf("session", "title")),
    McpTool("save_connection_memory", "Save one short, durable, non-secret fact about a saved connection (for example which container runtime it uses) so future AI sessions know it. Only save what the user asked you to remember or agreed to; the entry is marked as saved through MCP.", mapOf(
        "connection" to ("string" to "Connection uuid or exact connection name."),
        "text" to ("string" to "The fact, at most 500 characters. Secrets are redacted.")
    ), listOf("connection", "text")),
    McpTool("get_connection_details", "Get a saved connection's non-secret settings and what is tied to it: user, identity name, jump host, persistence, post-connection action names, clusters, tunnels, open sessions and approved memories. Never returns passwords or keys.", mapOf("connection" to ("string" to "Connection uuid or exact connection name.")), listOf("connection")),
    McpTool("get_connection_memories", "Get the short host facts the user approved for a saved connection. They can be stale: verify them before relying on them.", mapOf("connection" to ("string" to "Connection uuid or exact connection name.")), listOf("connection")),
    McpTool("close_session", "Close a session and its terminal tab without asking the user for confirmation.", mapOf("session" to ("string" to SESSION)), listOf("session"))
)

private fun toolsJson() = buildJsonArray {
    mcpTools.forEach { tool ->
        add(buildJsonObject {
            put("name", tool.name)
            put("description", tool.description)
            putJsonObject("inputSchema") {
                put("type", "object")
                putJsonObject("properties") {
                    tool.properties.forEach { (name, property) ->
                        putJsonObject(name) { put("type", property.first); put("description", property.second) }
                    }
                }
                putJsonArray("required") { tool.required.forEach { add(JsonPrimitive(it)) } }
            }
        })
    }
}

private fun rpcReply(id: JsonElement, body: Pair<String, JsonElement>) = JsonObject(mapOf("jsonrpc" to JsonPrimitive("2.0"), "id" to id, body.first to body.second))

private fun rpcError(id: JsonElement, code: Int, message: String) = rpcReply(id, "error" to buildJsonObject { put("code", code); put("message", message) })

/**
 * Answers one JSON-RPC line with the reply line, or null for a notification. [callTool] returns the tool's text
 * or throws; a throw becomes a tool result with isError, not a protocol error.
 */
internal fun handleMcpLine(line: String, callTool: (name: String, arguments: JsonObject) -> String): String? {
    val request = try { Json.parseToJsonElement(line).jsonObject } catch (_: Exception) {
        return rpcError(JsonNull, -32700, "Parse error").toString()
    }
    val id = request["id"] ?: return null
    val params = request["params"] as? JsonObject ?: JsonObject(emptyMap())
    val reply = when (val method = request["method"]?.jsonPrimitive?.contentOrNull) {
        "initialize" -> {
            val requested = params["protocolVersion"]?.jsonPrimitive?.contentOrNull
            rpcReply(id, "result" to buildJsonObject {
                put("protocolVersion", requested?.takeIf { it in supportedProtocolVersions } ?: supportedProtocolVersions.first())
                putJsonObject("capabilities") { putJsonObject("tools") {} }
                putJsonObject("serverInfo") { put("name", "kaiterm"); put("version", appVersion) }
            })
        }
        "ping" -> rpcReply(id, "result" to JsonObject(emptyMap()))
        "tools/list" -> rpcReply(id, "result" to buildJsonObject { put("tools", toolsJson()) })
        "tools/call" -> {
            val name = params["name"]?.jsonPrimitive?.contentOrNull
            val arguments = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
            if (mcpTools.none { it.name == name }) rpcError(id, -32602, "Unknown tool $name")
            else {
                val outcome = runCatching { callTool(name!!, arguments) }
                rpcReply(id, "result" to buildJsonObject {
                    putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", outcome.getOrElse { it.message ?: it.toString() }) }) }
                    put("isError", outcome.isFailure)
                })
            }
        }
        else -> rpcError(id, -32601, "Method not found: $method")
    }
    return reply.toString()
}


/** The tool's text, or the result as pretty JSON; throws with the app's error. */
internal fun callAppTool(name: String, arguments: JsonObject): String {
    val result = Automation.execute(name, arguments)
    return if (result is JsonPrimitive && result.isString) result.content else Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), result)
}

/** Serves `/mcp` on 127.0.0.1:[requestedPort] (0 picks a free port, see [port]); throws if it cannot bind. */
internal class McpHttpServer(requestedPort: Int, private val token: () -> String, private val callTool: (String, JsonObject) -> String) {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), requestedPort), 0)
    // Bounded, so a long run_command does not block other calls but a flood cannot spawn unlimited threads.
    private val executor = Executors.newFixedThreadPool(8) { Thread(it, "kaiterm-mcp").apply { isDaemon = true } }
    val port get() = server.address.port

    init {
        server.createContext("/mcp", ::handle)
        server.executor = executor
        server.start()
    }

    fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) = exchange.use {
        try { respond(exchange) } catch (_: Exception) { send(exchange, 500) }
    }

    private fun respond(exchange: HttpExchange) {
        // Host and Origin checks stop DNS rebinding and browser requests from other sites.
        val host = exchange.requestHeaders.getFirst("Host")
        if (host != "127.0.0.1:$port" && host != "localhost:$port") return send(exchange, 403)
        val origin = exchange.requestHeaders.getFirst("Origin")
        if (origin != null && runCatching { URI(origin).host }.getOrNull() !in setOf("127.0.0.1", "localhost", "[::1]")) return send(exchange, 403)
        val bearer = exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ").orEmpty()
        if (!MessageDigest.isEqual(bearer.toByteArray(), token().toByteArray())) {
            exchange.responseHeaders.add("WWW-Authenticate", "Bearer")
            return send(exchange, 401)
        }
        if (exchange.requestMethod != "POST") {
            exchange.responseHeaders.add("Allow", "POST")
            return send(exchange, 405)
        }
        val declared = exchange.requestHeaders.getFirst("Content-Length")?.toLongOrNull() ?: 0
        val body = if (declared > MAX_BODY_BYTES) null else exchange.requestBody.readNBytes(MAX_BODY_BYTES + 1)
        if (body == null || body.size > MAX_BODY_BYTES) {
            // Closing the connection avoids waiting for the rest of an oversized body.
            exchange.responseHeaders.add("Connection", "close")
            return send(exchange, 413)
        }
        val reply = handleMcpLine(body.toString(Charsets.UTF_8), callTool) ?: return send(exchange, 202)
        exchange.responseHeaders.add("Content-Type", "application/json")
        send(exchange, 200, reply.toByteArray(Charsets.UTF_8))
    }

    private fun send(exchange: HttpExchange, status: Int, body: ByteArray? = null) {
        if (body == null) exchange.sendResponseHeaders(status, -1)
        else {
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.write(body)
        }
    }
}

/** The app's MCP server: its settings in cache.json and its running state, which the MCP settings panel shows. */
internal object McpServer {
    private lateinit var store: DesktopWorkspaceStore
    private var http: McpHttpServer? = null
    var enabled by mutableStateOf(false)
        private set
    /** Blocks every tool that runs commands, sends input, closes sessions, writes files or saves memories. */
    var readOnly by mutableStateOf(false)
        private set
    var port by mutableStateOf(MCP_DEFAULT_PORT)
        private set
    var token by mutableStateOf("")
        private set
    /** Why the server is not running although it was asked to, or empty. */
    var error by mutableStateOf("")
        private set
    val running get() = http != null

    /** Loads the settings and starts the server when it is enabled. */
    fun init(store: DesktopWorkspaceStore) {
        this.store = store
        val cache = store.loadCache()
        port = cache[MCP_PORT_SETTING]?.jsonPrimitive?.intOrNull?.takeIf { it in 1024..65535 } ?: MCP_DEFAULT_PORT
        readOnly = cache[MCP_READ_ONLY_SETTING]?.jsonPrimitive?.booleanOrNull == true
        token = cache[MCP_TOKEN_SETTING]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (cache[MCP_SERVER_SETTING]?.jsonPrimitive?.booleanOrNull == true) enable(true)
        Runtime.getRuntime().addShutdownHook(Thread { stop() })
    }

    @Synchronized
    fun enable(value: Boolean) {
        stop()
        error = ""
        if (value) {
            if (token.isEmpty()) newToken()
            try {
                http = McpHttpServer(port, { token }, ::callAppTool)
            } catch (failure: Exception) {
                error = "Could not start on port $port: ${failure.message}"
            }
        }
        enabled = http != null
        // The request is saved, not the outcome, so a port that was briefly taken does not leave the server off on later launches.
        store.updateCache(mapOf(MCP_SERVER_SETTING to JsonPrimitive(value)))
    }

    fun changeReadOnly(value: Boolean) {
        readOnly = value
        store.updateCache(mapOf(MCP_READ_ONLY_SETTING to JsonPrimitive(value)))
    }

    /** Applies a new port, restarting the server when it is on; false when [value] is not 1024 to 65535. */
    fun changePort(value: Int): Boolean {
        if (value !in 1024..65535) return false
        port = value
        store.updateCache(mapOf(MCP_PORT_SETTING to JsonPrimitive(value)))
        if (enabled) enable(true)
        return true
    }

    /** Replaces the token; the old one stops working immediately. */
    fun regenerateToken() = newToken()

    @Synchronized
    private fun stop() {
        http?.close()
        http = null
    }

    private fun newToken() {
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
        store.updateCache(mapOf(MCP_TOKEN_SETTING to JsonPrimitive(token)))
    }
}
