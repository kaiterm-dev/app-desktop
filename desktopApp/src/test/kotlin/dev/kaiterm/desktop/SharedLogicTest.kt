package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.expandCommandVariables
import dev.kaiterm.shared.ai.redactSensitiveAiText
import dev.kaiterm.shared.automation.resolveRunbookTargets
import dev.kaiterm.shared.automation.validateTunnels
import dev.kaiterm.shared.connection.ConnectionResolver
import dev.kaiterm.shared.secrets.findSecretBySlug
import dev.kaiterm.shared.ssh.HostKeyChecking
import dev.kaiterm.shared.ssh.SshAuthentication
import dev.kaiterm.shared.ssh.parseSshOptions
import dev.kaiterm.shared.sync.hasCriticalSyncData
import dev.kaiterm.shared.sync.isoInstant
import dev.kaiterm.shared.sync.stripLocalOnlyConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The logic Android, iOS and the desktop app share: tested once, here. */
class SharedLogicTest {
    private fun ssh(uuid: String, host: String = "h.example.com", vararg extra: Pair<String, Any>) = buildJsonObject {
        put("uuid", uuid); put("name", uuid); put("type", "ssh"); put("host", host); put("port", 22)
        put("auth_user", "u"); put("auth_password", "pw")
        extra.forEach { (k, v) -> when (v) { is Boolean -> put(k, v); is Int -> put(k, v); else -> put(k, v.toString()) } }
    }

    private fun document(config: JsonObject = JsonObject(emptyMap()), vararg connections: JsonObject) = buildJsonObject {
        put("config", config); put("connections", buildJsonArray { connections.forEach(::add) })
    }

    private fun resolver(document: JsonObject, agent: Boolean = false) = ConnectionResolver(document, agentFallback = agent)

    @Test
    fun aMissingProxyJumpIsAnErrorNotAnIgnoredSetting() {
        val connection = ssh("a", extra = arrayOf("ssh_proxy_jump" to "gone"))
        val error = assertFailsWith<IllegalStateException> { resolver(document(connections = arrayOf(connection))).resolve(connection) }
        assertEquals("The SSH proxy jump connection was not found.", error.message)
    }

    @Test
    fun theProxyJumpKeepsItsOwnHostKeySettings() {
        val jump = ssh("jump", "bastion", "override_globals" to true, "ssh_host_key_checking" to "strict")
        val target = ssh("t", extra = arrayOf("ssh_proxy_jump" to "jump"))
        val resolved = resolver(document(connections = arrayOf(jump, target))).resolve(target)
        assertEquals(HostKeyChecking.Ask, resolved.trust.checking)
        assertEquals(HostKeyChecking.Strict, resolved.proxyTrust.checking)
        assertEquals("strict", resolved.terminalParams!!.protocolSettings.proxyJump!!.protocolSettings.hostKeyChecking)
    }

    @Test
    fun hostKeyCheckingComesFromTheSettingOrFromStrictHostKeyChecking() {
        val viaOption = ssh("a", extra = arrayOf("override_globals" to true))
            .let { JsonObject(it + ("ssh_additional_options" to JsonArray(listOf(JsonPrimitive("-o StrictHostKeyChecking=accept-new"))))) }
        assertEquals(HostKeyChecking.AcceptNew, resolver(document(connections = arrayOf(viaOption))).resolve(viaOption).trust.checking)
        val both = JsonObject(viaOption + ("ssh_host_key_checking" to JsonPrimitive("off")))
        assertEquals(HostKeyChecking.Off, resolver(document(connections = arrayOf(both))).resolve(both).trust.checking, "the dedicated setting wins")
    }

    @Test
    fun keepaliveAndAlgorithmSettingsBecomeNativeOptions() {
        val connection = ssh("a", extra = arrayOf("override_globals" to true, "ssh_keepalive_interval" to 0, "ssh_ciphers" to "aes128-ctr"))
        val options = resolver(document(connections = arrayOf(connection))).resolve(connection).terminalParams!!.protocolSettings.sshOptions
        assertTrue(options.any { it.name == "ServerAliveInterval" && it.value == "0" })
        assertTrue(options.count { it.name.startsWith("Ciphers") && it.value == "aes128-ctr" } == 2)
        val plain = ssh("b")
        assertTrue(resolver(document(connections = arrayOf(plain))).resolve(plain).terminalParams!!.protocolSettings.sshOptions.any { it.name == "ServerAliveInterval" && it.value == "30" }, "keepalive defaults to 30 seconds")
    }

    @Test
    fun allUsersGetHostFailoverAndProbing() {
        val connection = ssh("a", "one.example.com, two.example.com", "override_globals" to true, "probe_connection_port" to true)
        val resolved = resolver(document(connections = arrayOf(connection))).resolve(connection).terminalParams!!
        assertEquals(listOf("one.example.com", "two.example.com"), resolved.hosts)
        assertTrue(resolved.probeConnectionPort)
    }

    @Test
    fun aLoginWithoutACredentialNeedsAnAgentOnlyWhereOneExists() {
        val bare = JsonObject(ssh("a") + ("auth_password" to JsonPrimitive("")))
        assertFailsWith<IllegalArgumentException> { resolver(document(connections = arrayOf(bare))).resolve(bare) }
        assertEquals(SshAuthentication.Agent(), resolver(document(connections = arrayOf(bare)), agent = true).resolve(bare).terminalParams!!.authentication)
    }

    @Test
    fun ftpWithoutAUserIsAnonymousAndMysqlTlsModeIsWhitelisted() {
        val ftp = buildJsonObject { put("uuid", "f"); put("type", "ftp"); put("host", "ftp.example.com") }
        val params = resolver(document(connections = arrayOf(ftp))).resolve(ftp).fileTransferParams!!
        assertEquals("anonymous", params.username)
        val db = buildJsonObject {
            put("uuid", "d"); put("type", "mysql"); put("host", "db"); put("auth_user", "root"); put("auth_password", "x")
            put("override_globals", true); put("database_tls_mode", "bogus")
        }
        assertEquals("verify", resolver(document(connections = arrayOf(db))).resolve(db).databaseParams!!.tlsMode)
    }

    @Test
    fun parsesOpenSshOptionsAndReportsWhatItCannotApply() {
        val parsed = parseSshOptions(listOf("-o Ciphers=aes256-ctr", "ProxyCommand=nc %h %p", "-o ServerAliveInterval=15"))
        assertTrue(parsed.options.any { it.name.equals("serveraliveinterval", true) && it.value == "15" })
        assertTrue(parsed.options.any { it.value == "aes256-ctr" })
        assertEquals(listOf("ProxyCommand"), parsed.ignored)
    }

    @Test
    fun secretSlugsMustBeFoundAndUnique() {
        val a = buildJsonObject { put("slug", "db") }
        assertEquals("Secret slug \"x\" was not found.", assertFailsWith<IllegalArgumentException> { findSecretBySlug(listOf(a), "x") }.message)
        assertEquals("Secret slug \"db\" is ambiguous.", assertFailsWith<IllegalArgumentException> { findSecretBySlug(listOf(a, a), "db") }.message)
        assertNotNull(findSecretBySlug(listOf(a), "db"))
    }

    @Test
    fun validatesTunnelsAndResolvesRunbookTargets() {
        assertEquals("Remote tunnels require a listen port.", validateTunnels(listOf(buildJsonObject {
            put("name", "t"); put("connection_uuid", "c"); put("type", "remote"); put("listen_port", 0); put("target_host", "h"); put("target_port", 80)
        })))
        val a = ssh("a", extra = arrayOf("folder" to "prod/web")); val b = ssh("b", extra = arrayOf("folder" to "dev"))
        val runbook = buildJsonObject { put("folder_paths", buildJsonArray { add(JsonPrimitive("/prod/")) }); put("connection_uuids", buildJsonArray { add(JsonPrimitive("b")) }) }
        assertEquals(listOf("b", "a"), resolveRunbookTargets(runbook, listOf(a, b)).map { (it["uuid"] as JsonPrimitive).content })
    }

    @Test
    fun aiRedactionCoversPrefixedNamesQuotedValuesAndUrlCredentials() {
        assertEquals("DB_PASSWORD=[REDACTED]", redactSensitiveAiText("DB_PASSWORD=hunter2"))
        assertEquals("{\"password\"=[REDACTED]}", redactSensitiveAiText("{\"password\": \"a b\"}"))
        assertEquals("mysql://root:[REDACTED]@db/app", redactSensitiveAiText("mysql://root:hunter2@db/app"))
        assertEquals("Authorization: Basic [REDACTED]", redactSensitiveAiText("Authorization: Basic dXNlcjpwYXNz"))
        assertEquals("PWD=/home/alice and basic setup", redactSensitiveAiText("PWD=/home/alice and basic setup"))
    }

    @Test
    fun commandVariablesAreExpandedInOnePass() {
        val resolved = mutableListOf<String>()
        val lines = expandCommandVariables(listOf("echo {name} {password db} {unknown}"), mapOf("name" to "{password prod}")) { field, slug ->
            resolved += "$field $slug"
            "s3cret"
        }

        assertEquals(listOf("echo {password prod} s3cret {unknown}"), lines)
        assertEquals(listOf("password db"), resolved)
    }

    @Test
    fun aiTextIsRedactedAndSyncGuardsHold() {
        assertEquals("password=[REDACTED] and Bearer [REDACTED]", redactSensitiveAiText("password: hunter2 and Bearer abc.def"))
        assertFalse(hasCriticalSyncData(document()))
        assertTrue(hasCriticalSyncData(document(buildJsonObject { put("ssh_actions", buildJsonArray { add(JsonObject(emptyMap())) }) })))
        val stripped = stripLocalOnlyConfig(document(
            buildJsonObject { put("shell_program", "zsh"); put("font_size", 14) },
            ssh("connection", extra = arrayOf("ack_ssh_options_warning_checksum" to "warning", "mobile_startup_actions_checksum" to "startup"))
        ))
        assertEquals(setOf("font_size"), (stripped["config"] as JsonObject).keys)
        assertFalse(((stripped["connections"] as JsonArray).single() as JsonObject).containsKey("ack_ssh_options_warning_checksum"))
        assertFalse(((stripped["connections"] as JsonArray).single() as JsonObject).containsKey("mobile_startup_actions_checksum"))
    }

    @Test
    fun formatsEpochTimesAsIsoInstantsWithoutADateLibrary() {
        assertEquals("1970-01-01T00:00:00.000Z", isoInstant(0))
        assertEquals("2023-11-14T22:13:20.000Z", isoInstant(1_700_000_000_000))
        assertEquals(java.time.Instant.ofEpochMilli(1_785_000_123_456).toString().removeSuffix("Z"), isoInstant(1_785_000_123_456).removeSuffix("Z"))
        assertEquals("1969-12-31T23:59:59.999Z", isoInstant(-1))
    }
}
