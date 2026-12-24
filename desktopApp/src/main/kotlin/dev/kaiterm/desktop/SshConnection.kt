package dev.kaiterm.desktop

import dev.kaiterm.shared.secrets.findSecretBySlug
import dev.kaiterm.shared.actions.commandVariablesFor
import dev.kaiterm.shared.actions.StartupActionSpec
import dev.kaiterm.shared.database.DatabaseParams
import dev.kaiterm.shared.actions.ActionCommand
import dev.kaiterm.shared.actions.ActionCommandMode
import dev.kaiterm.shared.actions.actionCommands
import dev.kaiterm.shared.actions.expandActionCommands
import dev.kaiterm.shared.ssh.ConnectionParams
import dev.kaiterm.shared.automation.PersistenceCommands
import dev.kaiterm.shared.connection.ConnectionResolver
import dev.kaiterm.shared.settings.staggerMillis
import dev.kaiterm.shared.ssh.FileTransferParams
import kotlinx.serialization.json.*
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID

internal data class TerminalLaunchSpec(
    val title: String,
    val command: List<String>,
    val protocol: String = "shell",
    val environment: Map<String, String> = emptyMap(),
    val directory: String = System.getProperty("user.home"),
    val passwords: List<String> = emptyList(),
    val usernames: List<String> = emptyList(),
    val keyPassphrases: List<String> = emptyList(),
    val cleanupFiles: List<Path> = emptyList(),
    val beforeActions: List<StartupActionSpec> = emptyList(),
    val startupActions: List<StartupActionSpec> = emptyList(),
    val actionVariables: Map<String, String> = emptyMap(),
    val resolveActionCommands: (List<ActionCommand>) -> List<ActionCommand> = { it },
    val startupEnvironment: Map<String, String> = emptyMap(),
    val persistenceName: String? = null,
    val socksProxyPort: Int? = null,
    val database: DatabaseParams? = null,
    val databaseSsh: TerminalLaunchSpec? = null,
    val actions: List<JsonObject> = emptyList(),
    val sshParams: ConnectionParams? = null,
    // Set when SFTP or FTP runs on the built-in clients (a FileTransferShell) instead of the sftp/ftp programs.
    val fileTransfer: FileTransferParams? = null,
    val commandStaggerMillis: Long = 0
) {
    fun duplicate(): TerminalLaunchSpec {
        val port = socksProxyPort?.let { SocksProxyPortRegistry.reserve() }
        val nextPersistenceName = persistenceName?.let { createPersistenceName(it.substringAfter("kaiterm-").substringBeforeLast('-')) }
        return copy(
            command = command.map { argument ->
                argument
                    .let { if (socksProxyPort != null && port != null) it.replace("localhost:$socksProxyPort", "localhost:$port") else it }
                    .let { if (persistenceName != null && nextPersistenceName != null) it.replace(persistenceName, nextPersistenceName) else it }
            },
            persistenceName = nextPersistenceName,
            socksProxyPort = port
        )
    }

    fun releaseSocksProxyPort() = socksProxyPort?.let(SocksProxyPortRegistry::release)

    fun discard() {
        releaseSocksProxyPort()
        cleanupFiles.forEach { runCatching { Files.deleteIfExists(it) } }
        databaseSsh?.discard()
    }
}

internal fun TerminalLaunchSpec.duplicateForSplit(directory: String?): TerminalLaunchSpec = duplicate().inDirectory(directory)

/** Opens in [directory]: a local shell starts there, a remote one changes into it with a hidden command. */
internal fun TerminalLaunchSpec.inDirectory(directory: String?): TerminalLaunchSpec {
    if (directory == null) return this
    if (protocol == "shell") return copy(directory = directory)
    return copy(
        startupActions = startupActions.filterNot(::isCurrentDirectoryAction) + StartupActionSpec(
            name = "Open in current directory",
            execution = "remote",
            commands = listOf(ActionCommand("cd -- ${shellQuote(directory)}", ActionCommandMode.Hidden)),
            suppressOutput = true
        )
    )
}

private fun isCurrentDirectoryAction(action: StartupActionSpec) =
    action.name == "Open in current directory" && action.execution == "remote" && action.suppressOutput &&
        action.commands.singleOrNull()?.command?.startsWith("cd -- ") == true

private fun shellQuote(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"

internal object SocksProxyPortRegistry {
    private const val attempts = 128
    private val active = mutableSetOf<Int>()

    @Synchronized
    fun reserve(): Int {
        repeat(attempts) {
            val port = ServerSocket(0).use { it.localPort }
            if (active.add(port)) return port
        }
        error("Could not find an available local port for the SOCKS proxy.")
    }

    @Synchronized
    fun reserve(requested: Int): Int {
        if (requested == 0) return reserve()
        require(requested in 1..65535) { "Tunnel listen port must be between 0 and 65535." }
        require(requested !in active) { "Local port $requested is already in use." }
        runCatching { ServerSocket(requested).use { } }
            .getOrElse { throw IllegalArgumentException("Local port $requested is already in use.") }
        active += requested
        return requested
    }

    @Synchronized
    fun release(port: Int) {
        active.remove(port)
    }
}

internal class SshConnectionResolver(
    private val document: JsonObject,
    private val configDirectory: Path
) {
    private val config = document["config"] as? JsonObject ?: JsonObject(emptyMap())
    private val connections = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    private val secrets = (config["encrypted_entities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    // The built-in (libssh2) clients take their parameters from the resolver Android shares.
    private val shared = ConnectionResolver(document, agentFallback = true)

    fun resolve(connection: JsonObject): TerminalLaunchSpec {
        val type = connection.text("type", "ssh").lowercase()
        if (type == "mysql") return resolveDatabase(connection)
        require(type in setOf("ssh", "sftp", "ftp")) { "Unsupported connection type." }
        return when (type) {
            "sftp" -> resolveSftpBuiltIn(connection)
            "ftp" -> resolveFtpBuiltIn(connection)
            else -> resolveSsh(connection)
        }
    }

    fun resolveRunbookAction(connection: JsonObject, action: JsonObject): TerminalLaunchSpec {
        val cleanConnection = JsonObject(effective(connection) + mapOf(
            "override_globals" to JsonPrimitive(true),
            "ssh_persistence" to JsonPrimitive("none"),
            "ssh_before_connection" to JsonArray(emptyList()),
            "ssh_after_connection" to JsonArray(emptyList())
        ))
        val route = resolve(cleanConnection)
        require(route.protocol == "ssh") { "Fleet Runbooks support SSH connections only." }
        val cleanup = route.cleanupFiles.toMutableList()
        val commands = expandActionCommands(action.actionCommands(), route.actionVariables) { field, slug ->
            resolveSecretPlaceholder(field, slug, cleanup)
        }
        require(commands.isNotEmpty()) { "The selected runbook action has no commands." }
        return route.copy(
            command = emptyList(),
            cleanupFiles = cleanup,
            persistenceName = null,
            startupActions = listOf(
                StartupActionSpec(action.text("name").ifBlank { "Action" }, action.text("execution", "remote"), commands, action.bool("suppress_output"))
            )
        )
    }

    private fun resolveSsh(connection: JsonObject): TerminalLaunchSpec {
        val effective = effective(connection)
        val host = connection.text("host")
        val port = connection.int("port", 22)
        val auth = authentication(connection)
        val cleanup = mutableListOf<Path>()
        val persistence = connection.text("ssh_persistence", "none").takeIf { it == "screen" || it == "tmux" } ?: "none"
        val socksProxyPort = if (effective.bool("ssh_unique_sock_proxy")) SocksProxyPortRegistry.reserve() else null
        val sessionName = createPersistenceName(connection.text("uuid"))
        val variables = commandVariables(connection, host, port, auth, null, socksProxyPort)
        val beforeActions = resolveActions(connection, "ssh_before_connection")
            .filter { it.text("execution", "remote") == "local" && actionSupportedHere(it) }
            .map { action ->
                StartupActionSpec(
                    name = action.text("name").ifBlank { "Action" },
                    execution = "local",
                    commands = expandActionCommands(action.actionCommands(), variables) { field, slug -> resolveSecretPlaceholder(field, slug, cleanup) },
                    suppressOutput = action.bool("suppress_output")
                )
            }
            .filter { it.commands.isNotEmpty() }
        val startupActions = resolveActions(connection, "ssh_after_connection")
            .filter(::actionSupportedHere)
            .map { action ->
                StartupActionSpec(
                    name = action.text("name").ifBlank { "Action" },
                    execution = action.text("execution", "remote"),
                    commands = expandActionCommands(action.actionCommands(), variables) { field, slug -> resolveSecretPlaceholder(field, slug, cleanup) },
                    suppressOutput = action.bool("suppress_output")
                )
            }
            .filter { it.commands.isNotEmpty() }
            .plus(shellIntegrationAction())
        val params = checkNotNull(shared.resolve(connection).terminalParams)
        return TerminalLaunchSpec(
            title = connection.text("name").ifBlank { host },
            command = emptyList(),
            protocol = "ssh",
            cleanupFiles = cleanup,
            beforeActions = beforeActions,
            startupActions = startupActions,
            actionVariables = variables,
            resolveActionCommands = { commands ->
                expandActionCommands(commands, variables) { field, slug -> resolveSecretPlaceholder(field, slug, cleanup) }
            },
            startupEnvironment = startupEnvironment(connection, host, port, auth, socksProxyPort),
            persistenceName = sessionName.takeIf { persistence != "none" },
            socksProxyPort = socksProxyPort,
            actions = mergedActions(config["ssh_actions"], connection["ssh_actions"])
                .filter(::actionSupportedHere),
            sshParams = params,
            commandStaggerMillis = config.staggerMillis()
        )
    }

    private fun effective(connection: JsonObject): JsonObject {
        val merged = if (connection.bool("override_globals")) connection else JsonObject(connection + config)
        return merged
    }

    // Built-in SFTP (libssh2): no sftp program, no key file on disk, no ProxyCommand string.
    // Built-in SFTP (libssh2): no sftp program, no key file on disk, no ProxyCommand string.
    private fun resolveSftpBuiltIn(connection: JsonObject): TerminalLaunchSpec {
        val resolved = shared.resolve(connection)
        val params = checkNotNull(resolved.fileTransferParams)
        val host = connection.text("host")
        val port = connection.int("port", 22)
        val auth = authentication(connection)
        val cleanup = mutableListOf<Path>()
        val variables = commandVariables(connection, host, port, auth, null, null)
        return TerminalLaunchSpec(
            title = connection.text("name").ifBlank { host },
            command = emptyList(),
            protocol = "sftp",
            cleanupFiles = cleanup,
            beforeActions = beforeActionSpecs(connection, "sftp_before_connection", variables, cleanup),
            actionVariables = variables,
            startupEnvironment = startupEnvironment(connection, host, port, auth, null),
            fileTransfer = params
        )
    }

    // Built-in FTP (the shared client Android and iOS use): no ftp program.
    private fun resolveFtpBuiltIn(connection: JsonObject): TerminalLaunchSpec {
        val resolved = shared.resolve(connection)
        val host = connection.text("host")
        val port = connection.int("port", 21)
        val auth = authentication(connection)
        val cleanup = mutableListOf<Path>()
        val variables = commandVariables(connection, host, port, auth, null, null)
        return TerminalLaunchSpec(
            title = connection.text("name").ifBlank { host },
            command = emptyList(),
            protocol = "ftp",
            cleanupFiles = cleanup,
            beforeActions = beforeActionSpecs(connection, "ftp_before_connection", variables, cleanup),
            actionVariables = variables,
            startupEnvironment = startupEnvironment(connection, host, port, auth, null),
            fileTransfer = checkNotNull(resolved.fileTransferParams)
        )
    }

    private fun beforeActionSpecs(connection: JsonObject, field: String, variables: Map<String, String>, cleanup: MutableList<Path>): List<StartupActionSpec> =
        resolveActions(connection, field)
            .filter { it.text("execution", "remote") == "local" && actionSupportedHere(it) }
            .map { action ->
                StartupActionSpec(
                    name = action.text("name").ifBlank { "Action" },
                    execution = "local",
                    commands = expandActionCommands(action.actionCommands(), variables) { field, slug -> resolveSecretPlaceholder(field, slug, cleanup) },
                    suppressOutput = action.bool("suppress_output")
                )
            }
            .filter { it.commands.isNotEmpty() }


    private fun resolveDatabase(connection: JsonObject): TerminalLaunchSpec {
        val resolved = shared.resolve(connection)
        val params = checkNotNull(resolved.databaseParams)
        val ssh = if (connection.text("database_route") == "ssh") {
            val profile = connections.firstOrNull { it.text("uuid") == connection.text("database_ssh_profile") && it.text("type", "ssh") == "ssh" }
                ?: error("The selected SSH connection is no longer available.")
            resolve(JsonObject(profile + mapOf("ssh_persistence" to JsonPrimitive("none"), "ssh_before_connection" to JsonArray(emptyList()), "ssh_after_connection" to JsonArray(emptyList()))))
        } else null
        return TerminalLaunchSpec(connection.text("name").ifBlank { params.host }, emptyList(), protocol = "mysql",
            database = params.copy(ssh = null),
            databaseSsh = ssh,
            actions = mergedActions(config["sql_actions"], connection["sql_actions"]))
    }

    private fun authentication(connection: JsonObject): Authentication {
        val identity = connection.text("identity_uuid").takeIf(String::isNotBlank)?.let { uuid -> secrets.firstOrNull { it.text("uuid") == uuid } }
        val type = identity?.text("type", "password").orEmpty()
        val user = when (type) {
            "login_password", "login_key", "ssh_agent" -> identity?.text("user").orEmpty().ifBlank { connection.text("auth_user") }
            else -> connection.text("auth_user")
        }
        return Authentication(
            user,
            when (type) { "login_password", "password" -> identity?.secret("password").orEmpty(); else -> connection.secret("auth_password") },
            when (type) { "login_key" -> identity?.secret("private_key").orEmpty(); else -> connection.secret("auth_private_key") },
            when (type) { "login_key" -> identity?.secret("key_passphrase").orEmpty(); else -> connection.secret("auth_key_passphrase") }
        )
    }

    private fun resolveActions(connection: JsonObject, field: String): List<JsonObject> {
        val actions = ((config["ssh_actions"] as? JsonArray).orEmpty() + (connection["ssh_actions"] as? JsonArray).orEmpty()).mapNotNull { it as? JsonObject }
            .associateBy { it.text("uuid") }
        return connection.stringList(field).mapNotNull(actions::get)
    }

    private fun commandVariables(
        connection: JsonObject,
        host: String,
        port: Int,
        auth: Authentication,
        keyFile: Path?,
        socksProxyPort: Int?
    ): Map<String, String> = commandVariablesFor(
        name = connection.text("name"), folder = connection.text("folder"), uuid = connection.text("uuid"), type = connection.text("type", "ssh"),
        host = host, resolvedHost = connection.text("host_rslv").ifBlank { host }, port = port,
        user = auth.user, password = auth.password, keyPassphrase = auth.passphrase,
        extras = mapOf(
            "identity_key_file" to keyFile?.toString().orEmpty(),
            "proxy_port" to socksProxyPort?.toString().orEmpty(),
            "proxy_host" to if (socksProxyPort != null) "127.0.0.1" else "",
            "proxy_url" to socksProxyPort?.let { "socks5://127.0.0.1:$it" }.orEmpty(),
            "home" to System.getProperty("user.home"),
            "config_dir" to configDirectory.toString()
        )
    )

    private fun startupEnvironment(
        connection: JsonObject,
        host: String,
        port: Int,
        auth: Authentication,
        socksProxyPort: Int?
    ): Map<String, String> = mapOf(
        "KAITERM_CONNECTION_NAME" to connection.text("name"),
        "KAITERM_CONNECTION_TYPE" to connection.text("type", "ssh"),
        "KAITERM_CONNECTION_FOLDER" to connection.text("folder"),
        "KAITERM_HOST" to host,
        "KAITERM_PORT" to port.toString(),
        "KAITERM_USER" to auth.user,
        "KAITERM_PROXY_PORT" to socksProxyPort?.toString().orEmpty(),
        "SHELL" to localShellProgram()
    )

    private fun localShellProgram(): String = config.text("shell_program").ifBlank {
        System.getenv("SHELL") ?: if (isWindows()) "powershell.exe" else "/bin/sh"
    }

    private fun resolveSecretPlaceholder(field: String, slug: String, cleanup: MutableList<Path>): String {
        val secret = findSecretBySlug(secrets, slug)
        return when (field.lowercase()) {
            "user" -> secret.text("user")
            "password" -> secret.secret("password")
            "key_passphrase" -> secret.secret("key_passphrase")
            "key_file" -> secret.secret("private_key").takeIf(String::isNotBlank)?.let { materializeKey(it).also(cleanup::add) }?.toString().orEmpty()
            else -> ""
        }
    }

    private fun materializeKey(value: String): Path {
        val temporaryDirectory = configDirectory.resolve("tmp")
        Files.createDirectories(temporaryDirectory)
        val path = Files.createTempFile(temporaryDirectory, "kaiterm-key-", ".pem")
        Files.writeString(path, value.trimEnd() + "\n")
        runCatching { Files.setPosixFilePermissions(path, setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)) }
        return path
    }

}

private data class Authentication(val user: String, val password: String, val privateKey: String, val passphrase: String)

internal fun mergedActions(globalActions: JsonElement?, connectionActions: JsonElement?): List<JsonObject> =
    ((globalActions as? JsonArray).orEmpty() + (connectionActions as? JsonArray).orEmpty())
        .mapNotNull { it as? JsonObject }
        .associateBy { it.text("uuid") }
        .values
        .toList()

private fun createPersistenceName(connectionUuid: String): String =
    PersistenceCommands.sessionName(connectionUuid, UUID.randomUUID().toString().replace("-", ""))
private fun JsonObject.text(key: String, fallback: String = "") = jsonStringOrDefault(key, fallback)
private fun JsonObject.int(key: String, fallback: Int) = jsonIntOrDefault(key, fallback)
private fun JsonObject.bool(key: String) = jsonBooleanOrDefault(key)
private fun JsonObject.stringList(key: String) = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
private fun JsonObject.secret(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun isWindows() = System.getProperty("os.name").startsWith("Windows", true)
