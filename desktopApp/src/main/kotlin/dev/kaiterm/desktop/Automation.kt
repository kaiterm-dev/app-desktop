package dev.kaiterm.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.Point
import java.awt.Window
import java.awt.geom.Point2D
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/**
 * Opt-in local automation socket, started by the `--automation` flag.
 *
 * A running instance listens on `automation.sock` in its config directory, so only the user who owns that
 * directory can drive it. Each request and reply is one JSON line:
 *
 *     {"command": "open", "args": {"target": "settings", "category": "ssh"}}
 *     {"ok": true, "result": ...}   or   {"ok": false, "error": "..."}
 *
 * Commands start on the UI thread through the handler the main window registers; the handler returns a future so a
 * slow command (running a shell command, waiting for a connection) does not block the UI. `--automate <command> [json-args]`
 * sends one request to a running instance from the command line.
 */
internal object Automation {
    /** Set only by `--automation`: per-element bounds tracking is for the screenshotter and costs a layout callback per element. */
    @Volatile var trackTargets = false
    @Volatile var handler: ((String, JsonObject) -> CompletableFuture<JsonElement>)? = null
    private var server: ServerSocketChannel? = null
    private var socketFile: Path? = null
    private val targets = ConcurrentHashMap<String, JsonObject>()
    /** The tree element, named like [targets], whose context menu the `menu` command asked to open. */
    var requestedMenu by mutableStateOf<String?>(null)
    /** Where the next menu opens, as fractions of its window, instead of at the pointer. */
    @Volatile var menuLocation: Point2D.Float? = null

    private fun socketPath(configDirectory: Path): Path = configDirectory.resolve("automation.sock")

    @Synchronized
    fun start(configDirectory: Path) {
        if (server != null) return
        val path = socketPath(configDirectory)
        // Anything left at the path is stale: a second instance on this config directory is refused by the single-instance lock.
        Files.deleteIfExists(path)
        val channel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            channel.bind(UnixDomainSocketAddress.of(path))
        } catch (failure: Exception) {
            channel.close()
            throw failure
        }
        runCatching { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------")) }
        server = channel
        socketFile = path
        thread(isDaemon = true, name = "kaiterm-automation") {
            while (channel.isOpen) {
                val client = runCatching { channel.accept() }.getOrNull() ?: break
                thread(isDaemon = true, name = "kaiterm-automation-client") { serve(client) }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        socketFile?.let { runCatching { Files.deleteIfExists(it) } }
        server = null
        socketFile = null
    }

    init {
        Runtime.getRuntime().addShutdownHook(Thread { stop() })
    }

    /** Completes a future with [block]'s result on [scope], for handlers that wait on something. */
    fun <T : JsonElement> async(scope: CoroutineScope, block: suspend () -> T): CompletableFuture<JsonElement> {
        val future = CompletableFuture<JsonElement>()
        scope.launch {
            try { future.complete(block()) } catch (failure: CancellationException) { future.cancel(false) } catch (failure: Throwable) { future.completeExceptionally(failure) }
        }
        return future
    }

    private fun serve(client: SocketChannel) = client.use {
        val reader = Channels.newReader(client, Charsets.UTF_8).buffered()
        val writer = Channels.newWriter(client, Charsets.UTF_8)
        reader.lineSequence().forEach { line ->
            writer.write("${respond(line)}\n")
            writer.flush()
        }
    }

    /** Runs one command through the registered handler on the UI thread and waits for its result; throws the command's error. */
    fun execute(command: String, args: JsonObject): JsonElement {
        val handle = handler ?: error("KaiTerm is still starting.")
        var pending: Result<CompletableFuture<JsonElement>>? = null
        SwingUtilities.invokeAndWait { pending = runCatching { handle(command, args) } }
        // The handler bounds its own waits (command and connection timeouts), so this does not hang.
        return try { pending!!.getOrThrow().get() } catch (failure: ExecutionException) { throw failure.cause ?: failure }
    }

    private fun respond(line: String): JsonObject = runCatching {
        val request = Json.parseToJsonElement(line).jsonObject
        execute(request["command"]?.jsonPrimitive?.contentOrNull ?: error("Missing command."), request["args"] as? JsonObject ?: JsonObject(emptyMap()))
    }.fold(
        onSuccess = { JsonObject(mapOf("ok" to JsonPrimitive(true), "result" to it)) },
        onFailure = { JsonObject(mapOf("ok" to JsonPrimitive(false), "error" to JsonPrimitive(it.message ?: it.toString()))) }
    )

    fun request(configDirectory: Path, command: String, args: JsonObject): JsonObject =
        SocketChannel.open(UnixDomainSocketAddress.of(socketPath(configDirectory))).use { channel ->
            val writer = Channels.newWriter(channel, Charsets.UTF_8)
            writer.write("${JsonObject(mapOf("command" to JsonPrimitive(command), "args" to args))}\n")
            writer.flush()
            val reply = Channels.newReader(channel, Charsets.UTF_8).buffered().readLine() ?: error("KaiTerm closed the automation connection.")
            Json.parseToJsonElement(reply).jsonObject
        }

    /** Element bounds as fractions of their window, keyed by names such as `connection:<uuid>` or `workspace`. */
    fun targets(): Map<String, JsonObject> = targets.toMap()

    fun updateTarget(name: String, coordinates: LayoutCoordinates) {
        val root = coordinates.findRootCoordinates().size
        if (root.width == 0 || root.height == 0) return
        val bounds = coordinates.boundsInRoot()
        targets[name] = JsonObject(mapOf(
            "x" to JsonPrimitive(bounds.left / root.width),
            "y" to JsonPrimitive(bounds.top / root.height),
            "width" to JsonPrimitive(bounds.width / root.width),
            "height" to JsonPrimitive(bounds.height / root.height)
        ))
    }

    fun removeTarget(name: String) = targets.remove(name)

    fun takeMenuLocation(window: Window): Point? = menuLocation?.let {
        menuLocation = null
        Point((window.width * it.x).toInt(), (window.height * it.y).toInt())
    }
}

/** Reports this element's position to automation clients while automation is enabled. */
@Composable
internal fun Modifier.automationTarget(name: String): Modifier {
    if (!Automation.trackTargets) return this
    DisposableEffect(name) { onDispose { Automation.removeTarget(name) } }
    return onGloballyPositioned { Automation.updateTarget(name, it) }
}
