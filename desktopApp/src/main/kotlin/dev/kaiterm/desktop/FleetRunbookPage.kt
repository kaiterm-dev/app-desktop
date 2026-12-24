package dev.kaiterm.desktop

import dev.kaiterm.shared.automation.FleetRun
import dev.kaiterm.shared.automation.FleetHostResult
import dev.kaiterm.shared.automation.FleetRunState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.*

private val mutedTextColor: Color @Composable get() = DesktopTheme.colorScheme.onSurfaceVariant

@Composable
internal fun FleetRunbookPage(
    document: JsonObject,
    manager: FleetRunManager,
    configDirectory: java.nio.file.Path
) {
    val runbooks = (document["config"]?.jsonObject?.get("runbooks") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .sortedBy { it.string("name").lowercase() }
    val connections = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val actions = (document["config"]?.jsonObject?.get("ssh_actions") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val actionNames = (document["config"]?.jsonObject?.get("ssh_actions") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .associate { it.string("uuid") to it.string("name") }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    var query by remember { mutableStateOf("") }
    DesktopSurface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Text("Fleet Runbooks", style = DesktopTheme.typography.titleLarge)
                Text("Run saved fleet workflows here.", color = mutedTextColor, fontSize = 12.sp)
                DesktopSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search runbooks") })
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                    val filteredRunbooks = runbooks.filter { runbook ->
                        val selectedHosts = (runbook["connection_uuids"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
                        val action = actions.firstOrNull { it.string("uuid") == runbook.string("action_uuid") }
                        query.trim().lowercase() in listOf(
                            runbook.toString(),
                            action?.toString().orEmpty(),
                            connections.filter { it.string("uuid") in selectedHosts }.joinToString(" ")
                        ).joinToString(" ").lowercase()
                    }
                    if (runbooks.isEmpty()) Text("No saved runbooks", color = mutedTextColor)
                    else if (filteredRunbooks.isEmpty()) Text("No matching runbooks", color = mutedTextColor)
                    filteredRunbooks.forEach { runbook ->
                        val uuid = runbook.string("uuid")
                        val run = manager.runs[uuid] ?: FleetRunState()
                        val busy = run.busy
                        Column(Modifier.fillMaxWidth().border(1.dp, DesktopTheme.colorScheme.outline, RoundedCornerShape(7.dp))
                            .background(DesktopTheme.colorScheme.surfaceContainer, RoundedCornerShape(7.dp))
                            .padding(DesktopDimensions.SpacingSm), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(runbook.string("name").ifBlank { "Runbook" }, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                Text(run.status.replaceFirstChar(Char::uppercase), color = fleetStatusColor(run.status), fontSize = 12.sp)
                                if (busy) OutlinedButton(onClick = { manager.stop(uuid) }, Modifier.padding(start = DesktopDimensions.SpacingSm)) { Text("Stop") }
                                else Button(onClick = { manager.start(runbook, document, configDirectory) }, Modifier.padding(start = DesktopDimensions.SpacingSm)) { Text("Run") }
                            }
                            if (run.results.isNotEmpty()) {
                                val connections = run.connectionResults()
                                Text(FleetRun.summary(run.allStatuses()), color = mutedTextColor, fontSize = 12.sp)
                                FleetResultGroup("Connection", connections, "connection:$uuid", expanded)
                                FleetResultGroup(actionNames[runbook.string("action_uuid")].orEmpty().ifBlank { "Action" }, run.results, "action:$uuid", expanded)
                            }
                        }
                    }
                }
            }
        }
}

private fun fleetResultSummary(results: List<FleetHostResult>): String = FleetRun.summary(results.map { it.status })

private fun fleetResultStatus(results: List<FleetHostResult>): String = FleetRun.aggregate(results.map { it.status })

@Composable
private fun FleetResultGroup(label: String, results: List<FleetHostResult>, key: String, expanded: MutableMap<String, Boolean>) {
    val color = fleetStatusColor(fleetResultStatus(results))
    Column(Modifier.fillMaxWidth().border(1.dp, DesktopTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))) {
        Row(Modifier.fillMaxWidth().clickable { expanded[key] = expanded[key] != true }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(if (expanded[key] == true) phosphorIcon("caret-down") else phosphorIcon("caret-right"), null, Modifier.size(16.dp), tint = mutedTextColor)
            Box(Modifier.size(8.dp).background(color, androidx.compose.foundation.shape.CircleShape))
            Column {
                Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(fleetResultSummary(results), color = mutedTextColor, fontSize = 11.sp)
            }
        }
        if (expanded[key] == true) Column(Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            results.forEachIndexed { index, result ->
                val hostKey = "$key:$index"
                val hostColor = fleetStatusColor(result.status)
                Column(Modifier.fillMaxWidth().border(1.dp, DesktopTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))) {
                    Row(Modifier.fillMaxWidth().clickable { expanded[hostKey] = expanded[hostKey] != true }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(if (expanded[hostKey] == true) phosphorIcon("caret-down") else phosphorIcon("caret-right"), null, Modifier.size(16.dp), tint = mutedTextColor)
                        Box(Modifier.size(8.dp).background(hostColor, androidx.compose.foundation.shape.CircleShape))
                        Text(result.name, color = hostColor, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    val details = result.details()
                    if (expanded[hostKey] == true && details.isNotBlank()) {
                        Text(ansiText(details, DesktopTheme.colorScheme.onSurface),
                            Modifier.fillMaxWidth().heightIn(max = 180.dp).background(DesktopTheme.colorScheme.background)
                                .verticalScroll(rememberScrollState()).padding(8.dp), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun fleetStatusColor(status: String): Color = when (status) {
    "completed", "passed" -> Color(0xFF57E389)
    "failed" -> StatusRed
    "cancelled", "skipped" -> StatusAmber
    "running", "cancelling" -> DesktopTheme.colorScheme.primary
    else -> mutedTextColor
}


private fun JsonObject.string(key: String): String = this[key]?.jsonPrimitive?.contentOrNull.orEmpty()
