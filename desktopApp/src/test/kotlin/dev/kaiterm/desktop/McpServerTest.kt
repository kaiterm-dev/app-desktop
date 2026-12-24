package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.AiCommandCapture
import dev.kaiterm.shared.ai.addConnectionAiMemory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McpServerTest {
    private fun call(line: String, tool: (String, JsonObject) -> String = { _, _ -> "unused" }): JsonObject =
        Json.parseToJsonElement(handleMcpLine(line, tool)!!).jsonObject

    @Test
    fun initializeEchoesSupportedVersionAndAdvertisesTools() {
        val result = call("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}""")["result"]!!.jsonObject
        assertEquals("2024-11-05", result["protocolVersion"]!!.jsonPrimitive.content)
        assertTrue("tools" in result["capabilities"]!!.jsonObject)
        assertEquals("kaiterm", result["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun initializeFallsBackToLatestVersionForUnknownOnes() {
        val result = call("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}""")["result"]!!.jsonObject
        assertEquals("2025-06-18", result["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun notificationsGetNoReply() {
        assertNull(handleMcpLine("""{"jsonrpc":"2.0","method":"notifications/initialized"}""") { _, _ -> "" })
    }

    @Test
    fun pingReturnsEmptyResult() {
        assertEquals(JsonObject(emptyMap()), call("""{"jsonrpc":"2.0","id":7,"method":"ping"}""")["result"])
    }

    @Test
    fun toolsListHasAllToolsWithSchemas() {
        val tools = call("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject }
        assertEquals(
            setOf(
                "list_connections", "search_connections", "list_sessions", "open_connection", "get_connection_status", "run_command", "get_job", "run_on_cluster", "get_session_info", "wait_for_output",
                "search_output", "send_input", "interrupt_session", "read_output", "list_remote_files", "read_remote_file", "write_remote_file", "upload_file",
                "download_file", "transfer_session_file", "get_transfer_progress", "rename_session", "save_connection_memory", "get_connection_details", "get_connection_memories", "close_session"
            ),
            tools.map { it["name"]!!.jsonPrimitive.content }.toSet()
        )
        tools.forEach {
            assertEquals("object", it["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
            assertTrue(it["description"]!!.jsonPrimitive.content.isNotBlank())
        }
        val descriptions = tools.associate { it["name"]!!.jsonPrimitive.content to it["description"]!!.jsonPrimitive.content }
        listOf("run_command", "run_on_cluster", "send_input").forEach { name ->
            assertTrue("acknowledgement" in descriptions.getValue(name), name)
        }
        val openConnection = tools.single { it["name"]!!.jsonPrimitive.content == "open_connection" }
        assertEquals("string", openConnection["inputSchema"]!!.jsonObject["properties"]!!.jsonObject["split"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue("horizontal or vertical" in openConnection["description"]!!.jsonPrimitive.content)
        assertTrue("get_connection_status" in openConnection["description"]!!.jsonPrimitive.content)
    }

    @Test
    fun unknownMethodIsMethodNotFound() {
        assertEquals(-32601, call("""{"jsonrpc":"2.0","id":3,"method":"nope"}""")["error"]!!.jsonObject["code"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun toolCallPassesArgumentsAndReturnsText() {
        val reply = call("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"read_output","arguments":{"session":"s1"}}}""") { name, arguments ->
            "$name ${arguments["session"]!!.jsonPrimitive.content}"
        }
        val result = reply["result"]!!.jsonObject
        assertEquals("read_output s1", result["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(false, result["isError"]!!.jsonPrimitive.booleanOrNull)
    }

    @Test
    fun toolFailureIsAnErrorResultNotAProtocolError() {
        val reply = call("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"list_sessions"}}""") { _, _ -> error("boom") }
        assertNull(reply["error"])
        val result = reply["result"]!!.jsonObject
        assertEquals(true, result["isError"]!!.jsonPrimitive.booleanOrNull)
        assertEquals("boom", result["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun asyncAutomationHandlerRoundTripsThroughExecute() {
        try {
            Automation.handler = { command, _ ->
                java.util.concurrent.CompletableFuture<kotlinx.serialization.json.JsonElement>().also { future ->
                    Thread { Thread.sleep(200); future.complete(JsonPrimitive("late $command")) }.start()
                }
            }
            assertEquals("late ping", callAppTool("ping", JsonObject(emptyMap())))
        } finally {
            Automation.handler = null
        }
    }

    private val token = "test-token"
    private val ping = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""

    private fun withServer(block: (McpHttpServer) -> Unit) {
        val server = McpHttpServer(0, { token }) { name, arguments -> "$name ${arguments["session"]?.jsonPrimitive?.content}" }
        try { block(server) } finally { server.close() }
    }

    /** Host is a restricted header for HttpClient, so these requests go over a raw socket. */
    private fun raw(server: McpHttpServer, method: String, headers: Map<String, String>, body: String = ""): Pair<Int, String> =
        java.net.Socket("127.0.0.1", server.port).use { socket ->
            socket.soTimeout = 5000
            val bytes = body.toByteArray()
            val head = (listOf("$method /mcp HTTP/1.1", "Connection: close", "Content-Length: ${bytes.size}") + headers.map { "${it.key}: ${it.value}" }).joinToString("\r\n")
            socket.getOutputStream().write("$head\r\n\r\n".toByteArray() + bytes)
            val response = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            response.split(" ")[1].toInt() to response.substringAfter("\r\n\r\n")
        }

    private fun authorized(server: McpHttpServer, vararg extra: Pair<String, String>) =
        mapOf("Host" to "127.0.0.1:${server.port}", "Authorization" to "Bearer $token") + extra

    @Test
    fun httpRejectsMissingOrWrongToken() = withServer { server ->
        val noToken = mapOf("Host" to "127.0.0.1:${server.port}")
        assertEquals(401, raw(server, "POST", noToken, ping).first)
        assertEquals(401, raw(server, "POST", noToken + ("Authorization" to "Bearer nope"), ping).first)
    }

    @Test
    fun httpRejectsForeignHostAndOrigin() = withServer { server ->
        assertEquals(403, raw(server, "POST", authorized(server) + ("Host" to "evil.example:${server.port}"), ping).first)
        assertEquals(403, raw(server, "POST", authorized(server, "Origin" to "https://evil.example"), ping).first)
        assertEquals(200, raw(server, "POST", authorized(server, "Origin" to "http://localhost:3000"), ping).first)
    }

    @Test
    fun httpInitializeReturnsJsonRpcResult() = withServer { server ->
        val (status, body) = raw(server, "POST", authorized(server), """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
        assertEquals(200, status)
        assertEquals("kaiterm", Json.parseToJsonElement(body).jsonObject["result"]!!.jsonObject["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun httpNotificationGets202AndGetGets405() = withServer { server ->
        assertEquals(202, raw(server, "POST", authorized(server), """{"jsonrpc":"2.0","method":"notifications/initialized"}""").first)
        assertEquals(405, raw(server, "GET", authorized(server)).first)
    }

    @Test
    fun httpToolCallRoundTrips() = withServer { server ->
        val (status, body) = raw(server, "POST", authorized(server), """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"read_output","arguments":{"session":"s1"}}}""")
        assertEquals(200, status)
        val text = Json.parseToJsonElement(body).jsonObject["result"]!!.jsonObject["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        assertEquals("read_output s1", text)
    }

    @Test
    fun httpRejectsOversizedBody() = withServer { server ->
        // The server may reset the connection while the client is still sending the body, which is also a rejection.
        val status = try { raw(server, "POST", authorized(server), "x".repeat(1_100_000)).first } catch (_: java.net.SocketException) { 413 }
        assertEquals(413, status)
    }

    @Test
    fun stopFreesThePort() {
        val first = McpHttpServer(0, { token }) { _, _ -> "" }
        val port = first.port
        first.close()
        first.close()
        McpHttpServer(port, { token }) { _, _ -> "" }.close()
    }

    @Test
    fun searchOutputNumbersMatchesWithContextAndSeparatesGaps() {
        val text = "a\nerror one\nb\nc\nd\ne\nerror two\nf"
        assertEquals("1- a\n2: error one\n3- b\n--\n6- e\n7: error two\n8- f", searchOutput(text, Regex("error"), 1))
        assertEquals("No matches.", searchOutput(text, Regex("missing"), 1))
    }

    @Test
    fun commandOutcomeCarriesTheExitCode() {
        val capture = AiCommandCapture("false", id = "abc")
        val outcome = capture.result("${capture.startMarker}oops\n${capture.endPrefix}3\u0007")!!
        assertEquals(3, outcome.exitCode)
        assertEquals(false, outcome.ok)
    }

    @Test
    fun savedMemoryRecordsItsSource() {
        val document = Json.parseToJsonElement("""{"connections":[{"uuid":"c1","name":"web"}]}""").jsonObject
        val saved = addConnectionAiMemory(document, "c1", "Uses podman", "2026-10-24T10:00:00Z", source = "mcp") { "m1" }
        val memory = saved["connections"]!!.jsonArray.single().jsonObject["ai_memories"]!!.jsonArray.single().jsonObject
        assertEquals("mcp", memory["source"]!!.jsonPrimitive.content)
        assertEquals("Uses podman", memory["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun connectionSearchMatchesEveryListedFieldWithoutCaseSensitivity() {
        fun connection(uuid: String, name: String, host: String, folder: String, type: String) =
            DesktopConnection(uuid, name, host, folder, type, JsonObject(emptyMap()))
        val target = connection("db-01", "Primary database", "DB.Production.Example", "Europe/Production", "ssh")
        val other = connection("web-01", "Website", "web.example", "Europe/Quality", "local")

        listOf("DB-01", "database", "production.example", "europe/production", "SSH").forEach { query ->
            assertEquals(listOf(target), searchConnections(listOf(target, other), query), query)
        }
    }

    @Test
    fun connectionDetailsNameTheTiesAndNeverLeakSecrets() {
        fun connection(json: String) = Json.parseToJsonElement(json).jsonObject.let {
            DesktopConnection(it["uuid"]!!.jsonPrimitive.content, it["name"]!!.jsonPrimitive.content, it["host"]!!.jsonPrimitive.content, "prod", "ssh", it)
        }
        val bastion = connection("""{"uuid":"b","name":"bastion","host":"10.0.0.1"}""")
        val web = connection(
            """{"uuid":"w","name":"web","host":"10.0.0.2","port":2222,"auth_user":"deploy","auth_password":"hunter2","ssh_proxy_jump":"b","ssh_persistence":"tmux",
            "ssh_after_connection":["a1"],"ssh_actions":[{"uuid":"a1","name":"Go to app","commands":[{"command":"cd /srv && export TOKEN=abc123"}]}],
            "ai_memories":[{"text":"Uses podman"}]}"""
        )
        val document = Json.parseToJsonElement("""{"config":{"tunnels":[{"uuid":"t","name":"db","type":"local","connection_uuid":"w","listen_port":5432,"target_host":"db","target_port":5432}]}}""").jsonObject
        val cluster = DesktopCluster("k", "web nodes", setOf("w"), emptySet(), "tabs")
        val text = connectionDetails(web, document, listOf(bastion, web), listOf(cluster), listOf("s1")).toString()
        listOf("bastion", "tmux", "deploy", "Go to app", "web nodes", "\"db\"", "s1", "Uses podman").forEach { assertTrue(it in text, it) }
        listOf("hunter2", "abc123", "cd /srv").forEach { assertTrue(it !in text, it) }
    }
}
