package dev.kaiterm.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private val mutedTextColor: Color @Composable get() = DesktopTheme.colorScheme.onSurfaceVariant
private fun JsonObject.string(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()

@Composable
internal fun TunnelManagerPage(
    document: JsonObject,
    manager: TunnelManager,
    stateVersion: Int,
    onChanged: () -> Unit,
    configDirectory: java.nio.file.Path
) {
    val tunnels = (document["config"]?.jsonObject?.get("tunnels") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val connections = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val starting = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(Unit) { while (true) { delay(1_000); onChanged() } }
    DesktopSurface(Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Tunnel manager", style = DesktopTheme.typography.titleLarge)
                    Text("Start and stop saved tunnels here.", color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    DesktopSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search tunnels") })
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 12.dp)) {
                        val filteredTunnels = tunnels.filter { tunnel ->
                            val connection = connections.firstOrNull { it.string("uuid") == tunnel.string("connection_uuid") }
                            query.trim().lowercase() in listOf(tunnel.toString(), connection?.toString().orEmpty()).joinToString(" ").lowercase()
                        }
                        if (tunnels.isEmpty()) Text("No saved tunnels", color = mutedTextColor)
                        else if (filteredTunnels.isEmpty()) Text("No matching tunnels", color = mutedTextColor)
                        filteredTunnels.forEach { tunnel ->
                            val uuid = tunnel.string("uuid")
                            val active = stateVersion.let { manager.isRunning(uuid) }
                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(if (active) StatusGreen else mutedTextColor, RoundedCornerShape(50)))
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(tunnel.string("name").ifBlank { "Tunnel" })
                                    Text("${tunnel.string("type").ifBlank { "local" }} · ${tunnel.string("bind_host").ifBlank { tunnel.string("listen_host").ifBlank { "127.0.0.1" } }}:${tunnel["listen_port"]?.jsonPrimitive?.contentOrNull.orEmpty()}", color = mutedTextColor, fontSize = 11.sp)
                                    manager.endpoint(uuid).takeIf(String::isNotBlank)?.let { Text("Endpoint: $it", color = mutedTextColor, fontSize = 11.sp) }
                                }
                                if (active) OutlinedButton(onClick = { manager.stop(uuid); onChanged() }) { Text("Stop") }
                                else Button(onClick = {
                                    starting[uuid] = true
                                    scope.launch {
                                        try {
                                            error = ""
                                            manager.start(tunnel, document, configDirectory)
                                        } catch (failure: kotlinx.coroutines.CancellationException) { throw failure }
                                        catch (failure: Exception) { error = failure.message ?: "Could not start tunnel" }
                                        finally { starting.remove(uuid); onChanged() }
                                    }
                                }, enabled = starting[uuid] != true && !manager.isStarting(uuid)) {
                                    Text(if (starting[uuid] == true || manager.isStarting(uuid)) "Starting..." else "Start")
                                }
                                if (active) TextButton(onClick = {
                                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(manager.endpoint(uuid)), null)
                                }, modifier = Modifier.padding(start = DesktopDimensions.SpacingSm)) { Text("Copy endpoint") }
                                if (active && tunnel.string("open_url").isNotBlank()) TextButton(onClick = { error = runCatching { manager.openUrl(tunnel); "" }.exceptionOrNull()?.message ?: "" }, modifier = Modifier.padding(start = DesktopDimensions.SpacingSm)) { Text("Open") }
                            }
                        }
                    }
                    if (error.isNotBlank()) Text(error, color = DesktopTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
}

