package dev.kaiterm.desktop

import dev.kaiterm.shared.sync.DefaultSettings
import dev.kaiterm.shared.ai.validateAiConfigurations
import dev.kaiterm.shared.automation.validateActions
import dev.kaiterm.shared.automation.validateRunbooks
import dev.kaiterm.shared.automation.validateTunnels
import dev.kaiterm.shared.secrets.isBlankSecret
import dev.kaiterm.shared.secrets.slugifySecret
import dev.kaiterm.shared.secrets.uniqueSecretSlug
import dev.kaiterm.shared.secrets.validateSecrets
import java.awt.Desktop
import java.net.URI
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontFamily
import kotlinx.serialization.json.*
@Composable
internal fun CollectionField(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean, document: JsonObject?, saved: JsonObject?) {
    val elements = (values[field.name] as? JsonArray).orEmpty()
    val spec = collectionSpecs[field.name]
    val effectiveDocument = document?.let { JsonObject(it + ("config" to JsonObject(values.toMap()))) }
    var query by remember(field.name) { mutableStateOf("") }
    if (spec == null) {
        SimpleStringListField(field, values, enabled)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, Modifier.weight(1f), fontWeight = FontWeight.Medium, color = fieldColor(enabled))
            CollectionAddButton(
                label = "Add ${spec.itemLabel.lowercase()}",
                onClick = {
                    val added = JsonObject(spec.defaults + ("uuid" to JsonPrimitive(java.util.UUID.randomUUID().toString())))
                    // New secrets and AI configurations go to the top of the list; every other collection keeps appending.
                    values[field.name] = JsonArray(if (field.name in setOf("encrypted_entities", "ai_configurations")) listOf<JsonElement>(added) + elements else elements + added)
                },
                enabled = enabled
            )
        }
        if (field.name == "encrypted_entities") {
            DesktopSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search Secrets") })
        } else if (field.name in setOf("ssh_actions", "sql_actions", "runbooks", "tunnels")) {
            DesktopSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search ${field.label}") })
        }
        if (elements.isEmpty()) {
            Text("No ${spec.itemLabel.lowercase()}s configured", color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        } else {
            val indexedElements = elements.mapIndexed { index, element -> index to element }
                .filter { (_, element) ->
                    field.name !in setOf("ssh_actions", "sql_actions", "runbooks", "tunnels") ||
                        collectionMatchesQuery(field.name, element as? JsonObject, query, effectiveDocument)
                }
            if (indexedElements.isEmpty()) {
                Text("No matching ${spec.itemLabel.lowercase()}s", color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                return@Column
            }
            if (field.name in setOf("ssh_actions", "sql_actions")) {
                // Group by the saved folder so editing the folder field only moves an action after Save.
                val savedFolders = remember(field.name, saved) {
                    (saved?.get(field.name) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                        .associate { it["uuid"].primitiveContentOrEmpty() to it["folder"].primitiveContentOrEmpty().trim().ifBlank { "General" } }
                }
                val (saved, added) = indexedElements.partition { (_, element) -> (element as? JsonObject)?.get("uuid").primitiveContentOrEmpty() in savedFolders }
                added.reversed().forEach { (index, element) -> CollectionElementRow(spec, elements, field, values, index, element, enabled, effectiveDocument) }
                saved.groupBy { (_, element) -> savedFolders.getValue((element as JsonObject)["uuid"].primitiveContentOrEmpty()) }
                    .toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (folder, entries) ->
                        ActionFolder(folder, entries.size) {
                            entries.forEach { (index, element) -> CollectionElementRow(spec, elements, field, values, index, element, enabled, effectiveDocument) }
                        }
                    }
            } else if (field.name == "ai_configurations") {
                // Sorted by the saved name so renaming only moves a configuration after Save; unsaved ones stay on top.
                val savedNames = remember(saved) {
                    (saved?.get(field.name) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                        .associate { it["uuid"].primitiveContentOrEmpty() to it["name"].primitiveContentOrEmpty() }
                }
                val (saved, added) = indexedElements.partition { (_, element) -> (element as? JsonObject)?.get("uuid").primitiveContentOrEmpty() in savedNames }
                (added + saved.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { (_, element) -> savedNames.getValue((element as JsonObject)["uuid"].primitiveContentOrEmpty()) }))
                    .forEach { (index, element) -> CollectionElementRow(spec, elements, field, values, index, element, enabled, effectiveDocument) }
            } else {
                indexedElements.filter { (_, element) -> field.name != "encrypted_entities" || secretMatchesQuery(element as? JsonObject, query) }.forEach { (index, element) ->
                    CollectionElementRow(spec, elements, field, values, index, element, enabled, effectiveDocument)
                }
            }
        }
    }
}

internal fun collectionMatchesQuery(collection: String, item: JsonObject?, query: String, document: JsonObject?): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isBlank()) return true
    val config = document?.get("config")?.jsonObject
    val connections = (document?.get("connections") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val actions = (config?.get("ssh_actions") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    fun JsonObject.text(key: String) = jsonStringOrDefault(key)
    fun JsonObject.searchText() = listOf(
        text("name"), text("folder"), text("host"), text("target_host"), text("bind_host"),
        this["commands"]?.toString().orEmpty(), this["folder_paths"]?.toString().orEmpty()
    ).joinToString(" ")
    val linkedConnections = when (collection) {
        "tunnels" -> listOf(item?.text("connection_uuid").orEmpty())
        "runbooks" -> (item?.get("connection_uuids") as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
        else -> emptyList()
    }
    val linkedAction = item?.text("action_uuid").orEmpty()
    val searchableText = buildList {
        item?.let { add(it.searchText()) }
        connections.filter { it.text("uuid") in linkedConnections }.forEach { add(it.searchText()) }
        actions.firstOrNull { it.text("uuid") == linkedAction }?.let { add(it.searchText()) }
    }.joinToString(" ")
    return needle in searchableText.lowercase()
}

@Composable
private fun ActionFolder(name: String, count: Int, content: @Composable () -> Unit) {
    var expanded by remember(name) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = DesktopDimensions.SpacingSm / 2), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (expanded) phosphorIcon("caret-down") else phosphorIcon("caret-right"), null, Modifier.size(17.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
            Icon(phosphorIcon("folder"), null, Modifier.size(16.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
            Text("$name ($count)", Modifier.padding(start = 6.dp), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
        if (expanded) Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) { content() }
    }
}

@Composable
private fun CollectionElementRow(
    spec: CollectionSpec,
    elements: List<JsonElement>,
    field: SettingsField,
    values: MutableMap<String, JsonElement>,
    index: Int,
    element: JsonElement,
    enabled: Boolean,
    document: JsonObject?
) {
                val item = element as? JsonObject ?: JsonObject(emptyMap())
                StructuredCollectionRow(spec, item, index, enabled, document, onChange = { updated ->
                    values[field.name] = JsonArray(elements.mapIndexed { itemIndex, existing -> if (itemIndex == index) updated else existing })
                }, onDelete = {
                    values[field.name] = JsonArray(elements.filterIndexed { itemIndex, _ -> itemIndex != index })
                })
}

@Composable
private fun SimpleStringListField(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean) {
    val elements = (values[field.name] as? JsonArray).orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, Modifier.weight(1f), fontWeight = FontWeight.Medium, color = fieldColor(enabled))
            CollectionAddButton("Add", enabled) { values[field.name] = JsonArray(elements + JsonPrimitive("")) }
        }
        elements.forEachIndexed { index, element ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
                DesktopOutlinedTextField(
                    element.jsonPrimitive.contentOrNull.orEmpty(),
                    { text -> values[field.name] = JsonArray(elements.mapIndexed { i, value -> if (i == index) JsonPrimitive(text) else value }) },
                    Modifier.weight(1f), singleLine = true, enabled = enabled
                )
                IconButton({ values[field.name] = JsonArray(elements.filterIndexed { i, _ -> i != index }) }, enabled = enabled) {
                    Icon(phosphorIcon("trash"), "Remove", tint = DesktopTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun StructuredCollectionRow(
    spec: CollectionSpec,
    item: JsonObject,
    index: Int,
    enabled: Boolean,
    document: JsonObject?,
    onChange: (JsonObject) -> Unit,
    onDelete: () -> Unit,
    showDelete: Boolean = true,
    otherSecretSlugs: Set<String> = emptySet()
) {
    var expanded by remember(item["uuid"], index) { mutableStateOf(item[spec.summaryField].primitiveContentOrEmpty().isBlank()) }
    val summary = item[spec.summaryField].primitiveContentOrEmpty().ifBlank { "${spec.itemLabel} ${index + 1}" }
    Column(
        Modifier.fillMaxWidth().background(DesktopTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f), DesktopShapes.Small)
            .padding(
                start = DesktopDimensions.SpacingSm,
                end = DesktopDimensions.SpacingSm,
                top = DesktopDimensions.SpacingXs / 2,
                bottom = if (expanded) DesktopDimensions.SpacingSm else DesktopDimensions.SpacingXs / 2
            ),
        verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)
    ) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
            Icon(if (expanded) phosphorIcon("caret-down") else phosphorIcon("caret-right"), null, Modifier.size(17.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
            Text(summary, Modifier.weight(1f).padding(start = 5.dp), fontWeight = FontWeight.Medium, fontSize = 13.sp)
            if (showDelete) IconButton(onClick = onDelete, enabled = enabled, modifier = Modifier.size(28.dp)) {
                Icon(phosphorIcon("trash"), "Delete $summary", Modifier.size(16.dp), tint = DesktopTheme.colorScheme.error)
            }
        }
        if (expanded) {
            val visibleProperties = spec.properties.filter { collectionPropertyVisible(spec, item, it) }
                .filterNot { spec === collectionSpecs["runbooks"] && it.name in setOf("connection_uuids", "folder_paths") }
            if (spec === collectionSpecs["encrypted_entities"]) {
                listOf(setOf("label", "slug", "type"), setOf("user", "password")).forEach { names ->
                    val rowProperties = visibleProperties.filter { it.name in names }
                    if (rowProperties.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                        rowProperties.forEach { property ->
                            Box(Modifier.weight(1f)) {
                                CollectionPropertyField(spec, property, item, enabled, document) { value ->
                                    val updated = JsonObject(item + (property.name to value))
                                    onChange(
                                        if (property.name == "label") withAutoSlug(item, updated, otherSecretSlugs + otherSecretSlugsIn(document, item))
                                        else updated
                                    )
                                }
                            }
                        }
                    }
                }
            }
            visibleProperties.filterNot {
                spec === collectionSpecs["encrypted_entities"] && it.name in setOf("label", "slug", "type", "user", "password")
            }.forEach { property ->
                if (spec === collectionSpecs["ai_configurations"] && property.name == "model") {
                    AiModelField(item, enabled) { value -> onChange(JsonObject(item + (property.name to value))) }
                } else {
                CollectionPropertyField(spec, property, item, enabled, document) { value ->
                    var updated = JsonObject(item + (property.name to value))
                    if (spec === collectionSpecs["ssh_actions"] && property.name == "execution") {
                        updated = normalizeActionForExecution(updated)
                    }
                    onChange(updated)
                }
                }
            }
            if (spec === collectionSpecs["runbooks"] && document != null) RunbookTargetsField(item, document, enabled, onChange)
        }
    }
}

@Composable
private fun RunbookTargetsField(item: JsonObject, document: JsonObject, enabled: Boolean, onChange: (JsonObject) -> Unit) {
    var query by remember(item["uuid"]) { mutableStateOf("") }
    var selectedOnly by remember(item["uuid"]) { mutableStateOf(false) }
    val selectedConnections = (item["connection_uuids"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
    val selectedFolders = (item["folder_paths"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
    val connections = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { it["type"].primitiveContentOrEmpty().ifBlank { "ssh" } == "ssh" }
        .sortedWith(compareBy({ it["folder"].primitiveContentOrEmpty().lowercase() }, { it["name"].primitiveContentOrEmpty().lowercase() }))
    fun update(connectionUuids: Set<String> = selectedConnections, folderPaths: Set<String> = selectedFolders) = onChange(JsonObject(item + mapOf(
        "connection_uuids" to JsonArray(connectionUuids.map(::JsonPrimitive)),
        "folder_paths" to JsonArray(folderPaths.map(::JsonPrimitive))
    )))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        DesktopSearchField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search SSH hosts or folders") }, enabled = enabled)
        Row(verticalAlignment = Alignment.CenterVertically) {
            DesktopSwitch(selectedOnly, { selectedOnly = it }, enabled)
            Text("Show included only", modifier = Modifier.padding(start = 8.dp))
        }
        Text("Connections and folders", fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
        val needle = query.trim().lowercase()
        Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            connections.map { it["folder"].primitiveContentOrEmpty().trim('/') }.filter(String::isNotBlank).distinct().sortedBy(String::lowercase).forEach { folder ->
                if ((!selectedOnly || folder in selectedFolders) && (needle.isBlank() || needle in folder.lowercase())) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DesktopCheckbox(folder in selectedFolders, { checked -> update(folderPaths = if (checked) selectedFolders + folder else selectedFolders - folder) }, enabled)
                    Text("Folder: $folder", Modifier.padding(start = DesktopDimensions.SpacingSm), fontSize = 13.sp)
                }
            }
            connections.forEach { connection ->
                val uuid = connection["uuid"].primitiveContentOrEmpty()
                val label = listOf(connection["folder"].primitiveContentOrEmpty().trim('/'), connection["name"].primitiveContentOrEmpty()).filter(String::isNotBlank).joinToString("/")
                if ((!selectedOnly || uuid in selectedConnections) && (needle.isBlank() || needle in label.lowercase())) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DesktopCheckbox(uuid in selectedConnections, { checked -> update(connectionUuids = if (checked) selectedConnections + uuid else selectedConnections - uuid) }, enabled)
                    Text(label, Modifier.padding(start = DesktopDimensions.SpacingSm), fontSize = 13.sp)
                }
            }
        }
    }
}

// A provider-aware model picker with a Refresh button that hits the live model-list endpoints
// (see fetchProviderModels/fetchOllamaModels in AiAssistant.kt), plus setup links for two providers.
@Composable
private fun AiModelField(item: JsonObject, enabled: Boolean, onChange: (JsonElement) -> Unit) {
    val provider = item["provider"].primitiveContentOrEmpty().ifBlank { "openai" }
    val apiKey = item["api_key"].primitiveContentOrEmpty()
    val currentModel = item["model"].primitiveContentOrEmpty()
    val providerLabel = when (provider) { "xai" -> "Grok (xAI)"; "gemini" -> "Gemini"; "nvidia" -> "NVIDIA"; "groq" -> "Groq"; "cloudflare" -> "Cloudflare Workers AI"; "ollama" -> "Ollama"; else -> "OpenAI" }
    var models by remember(item["uuid"]) { mutableStateOf(emptyList<String>()) }
    var status by remember(item["uuid"]) { mutableStateOf("") }
    var loading by remember(item["uuid"]) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun refresh() {
        loading = true
        status = if (provider == "ollama") "Running ollama list..." else "Loading models from $providerLabel..."
        scope.launch {
            try {
                val fetched = fetchProviderModels(provider, apiKey, item["account_id"].primitiveContentOrEmpty())
                models = fetched
                status = if (fetched.isEmpty()) "$providerLabel returned no models for this API key."
                    else "${fetched.size} model${if (fetched.size == 1) "" else "s"} available."
                if (currentModel.isBlank() && fetched.isNotEmpty()) onChange(JsonPrimitive(fetched.first()))
            } catch (error: Exception) {
                status = error.message ?: "Could not load $providerLabel models."
            } finally {
                loading = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        if (provider == "openai" || provider == "gemini") {
            val (setupText, setupLabel, setupUrl) = if (provider == "openai")
                Triple("Sign in to the OpenAI Platform, open API keys, create a new secret key, copy it here, then refresh the model list.", "Open OpenAI Platform", "https://platform.openai.com/")
            else Triple("Sign in to Google AI Studio, open API Keys, choose Create API key, copy the key here, then refresh the model list.", "Open Google AI Studio", "https://aistudio.google.com/app/apikey")
            Text(setupText, fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { runCatching { Desktop.getDesktop().browse(URI(setupUrl)) } }) { Text(setupLabel) }
        }
        val options = (models + listOfNotNull(currentModel.takeIf { it.isNotBlank() && it !in models })).distinct().map { it to it }
        val temporary = remember(item["uuid"], currentModel, models) { mutableStateMapOf<String, JsonElement>().apply { put("model", JsonPrimitive(currentModel)) } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
            Box(Modifier.weight(1f)) {
                SearchChoiceField(SettingsField("model", "$providerLabel model", FieldType.Choice, "", options), temporary, enabled)
            }
            TextButton(onClick = ::refresh, enabled = enabled && !loading) { Text(if (loading) "Refreshing…" else "Refresh") }
        }
        LaunchedEffect(temporary["model"]) { temporary["model"]?.let(onChange) }
        if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CollectionPropertyField(spec: CollectionSpec, property: CollectionProperty, item: JsonObject, enabled: Boolean, document: JsonObject?, onChange: (JsonElement) -> Unit) {
    when (property.type) {
        CollectionPropertyType.Commands -> ActionCommandsField(
            value = item[property.name] as? JsonArray ?: JsonArray(emptyList()),
            localExecution = spec === collectionSpecs["ssh_actions"] && item["execution"].primitiveContentOrEmpty() == "local",
            sql = spec === collectionSpecs["sql_actions"],
            enabled = enabled,
            onChange = onChange
        )
        CollectionPropertyType.PlatformChoice -> PlatformChoiceField(item[property.name] as? JsonArray ?: JsonArray(emptyList()), enabled, onChange)
        CollectionPropertyType.Toggle -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(property.label, Modifier.weight(1f), fontSize = 13.sp)
            DesktopSwitch((item[property.name] as? JsonPrimitive)?.booleanOrNull ?: false, { onChange(JsonPrimitive(it)) }, enabled = enabled)
        }
        CollectionPropertyType.Choice -> {
            val field = SettingsField(property.name, property.label, FieldType.Choice, "", property.options)
            val temporary = remember(item, property.name) { mutableStateMapOf<String, JsonElement>().apply { put(property.name, item[property.name] ?: JsonPrimitive("")) } }
            ChoiceField(field, temporary, enabled)
            LaunchedEffect(temporary[property.name]) { temporary[property.name]?.let(onChange) }
        }
        CollectionPropertyType.SearchChoice -> {
            val current = item[property.name]?.jsonPrimitive?.contentOrNull.orEmpty()
            val options = when (property.name) {
                "connection_uuid" -> (document?.get("connections") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    .filter { it["type"].primitiveContentOrEmpty().ifBlank { "ssh" } == "ssh" }
                    .map { connection -> connection["uuid"].primitiveContentOrEmpty() to listOf(connection["folder"].primitiveContentOrEmpty(), connection["name"].primitiveContentOrEmpty()).filter(String::isNotBlank).joinToString(" / ") }
                "action_uuid" -> (document?.get("config")?.jsonObject?.get("ssh_actions") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    .filter { it["execution"].primitiveContentOrEmpty().ifBlank { "remote" } == "remote" }
                    .map { action -> action["uuid"].primitiveContentOrEmpty() to listOf(action["folder"].primitiveContentOrEmpty(), action["name"].primitiveContentOrEmpty()).filter(String::isNotBlank).joinToString(" / ") }
                else -> property.options
            }
            val field = SettingsField(property.name, property.label, FieldType.SearchChoice, "", options)
            val temporary = remember(item, property.name) { mutableStateMapOf<String, JsonElement>().apply { put(property.name, JsonPrimitive(current)) } }
            SearchChoiceField(field, temporary, enabled)
            LaunchedEffect(temporary[property.name]) { temporary[property.name]?.let(onChange) }
        }
        CollectionPropertyType.SecretMultiline -> SecretMultilineField(
            item[property.name].primitiveContentOrEmpty(), { onChange(JsonPrimitive(it)) }, property.label, enabled,
            encryptedValuePlaceholder(property, item[property.name])
        )
        else -> {
            val current = when (property.type) {
                CollectionPropertyType.Lines -> (item[property.name] as? JsonArray)?.joinToString("\n") { value -> (value as? JsonPrimitive)?.contentOrNull ?: value.toString() }
                    ?: item[property.name].primitiveContentOrEmpty()
                else -> item[property.name].primitiveContentOrEmpty()
            }
            val password = property.type == CollectionPropertyType.Password
            var revealed by remember { mutableStateOf(false) }
            DesktopOutlinedTextField(
                current,
                { text ->
                    onChange(when (property.type) {
                        CollectionPropertyType.Number -> JsonPrimitive(text.toIntOrNull() ?: 0)
                        CollectionPropertyType.Lines -> JsonArray(text.lines().map(String::trim).filter(String::isNotEmpty).map(::JsonPrimitive))
                        else -> JsonPrimitive(text)
                    })
                },
                Modifier.fillMaxWidth(),
                label = { Text(property.label) },
                placeholder = encryptedValuePlaceholder(property, item[property.name])?.let { saved -> ({ Text(saved) }) },
                visualTransformation = if (password) secretTransformation(revealed) else androidx.compose.ui.text.input.VisualTransformation.None,
                trailingIcon = if (password) ({ SecretVisibilityToggle(revealed, { revealed = !revealed }, enabled) }) else null,
                singleLine = property.type != CollectionPropertyType.Multiline && property.type != CollectionPropertyType.Lines,
                minLines = if (property.type == CollectionPropertyType.Multiline || property.type == CollectionPropertyType.Lines) 3 else 1,
                enabled = enabled
            )
        }
    }
}

/** A multi-line secret such as a private key: shown as dots until revealed. */
@Composable
internal fun SecretMultilineField(value: String, onChange: (String) -> Unit, label: String, enabled: Boolean = true, savedPlaceholder: String? = null, modifier: Modifier = Modifier.fillMaxWidth()) {
    var revealed by remember { mutableStateOf(false) }
    DesktopOutlinedTextField(
        value, onChange, modifier, label = { Text(label) },
        placeholder = savedPlaceholder?.let { saved -> ({ Text(saved) }) },
        visualTransformation = secretTransformation(revealed),
        trailingIcon = { SecretVisibilityToggle(revealed, { revealed = !revealed }, enabled) },
        minLines = 3, enabled = enabled
    )
}

internal fun secretTransformation(revealed: Boolean): androidx.compose.ui.text.input.VisualTransformation =
    if (revealed) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation()

@Composable
internal fun SecretVisibilityToggle(revealed: Boolean, onToggle: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onToggle, enabled = enabled, modifier = Modifier.size(28.dp)) {
        Icon(if (revealed) phosphorIcon("eye-slash") else phosphorIcon("eye"), if (revealed) "Hide" else "Show",
            Modifier.size(16.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun JsonElement?.primitiveContentOrEmpty(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun encryptedValuePlaceholder(property: CollectionProperty, value: JsonElement?): String? {
    if (value !is JsonObject || value["__kaiterm_secret"]?.jsonPrimitive?.booleanOrNull != true) return null
    return when (property.name) {
        "password" -> "Saved password"
        "key_passphrase" -> "Saved key passphrase"
        "private_key" -> "Saved private key"
        "api_key" -> "Saved API key"
        else -> "Saved value"
    }
}

@Composable
internal fun PlatformChoiceField(value: JsonArray, enabled: Boolean, onChange: (JsonElement) -> Unit) {
    val selected = value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet().ifEmpty { setOf("all") }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
        Text("Platform", fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
        listOf("all" to "All platforms", "linux" to "Linux", "macos" to "macOS", "windows" to "Windows").forEach { (platform, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                DesktopCheckbox(platform in selected, { checked ->
                    val next = when {
                        platform == "all" && checked -> setOf("all")
                        platform == "all" -> setOf("all")
                        checked -> (selected - "all") + platform
                        else -> (selected - platform).ifEmpty { setOf("all") }
                    }
                    onChange(JsonArray(listOf("all", "linux", "macos", "windows").filter(next::contains).map(::JsonPrimitive)))
                }, enabled)
                Text(label, Modifier.padding(start = DesktopDimensions.SpacingXs), fontSize = 13.sp)
            }
        }
    }
}

@Composable
internal fun ActionCommandsField(value: JsonArray, localExecution: Boolean, sql: Boolean, enabled: Boolean, onChange: (JsonElement) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (sql) "SQL statements" else "Commands", Modifier.weight(1f), fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
            CollectionAddButton(if (sql) "Add statement" else "Add command", enabled) {
                onChange(JsonArray(value + commandJson("", "text")))
            }
        }
        value.forEachIndexed { index, element ->
            val objectValue = element as? JsonObject
            val command = objectValue?.get("command")?.jsonPrimitive?.contentOrNull.orEmpty()
            val mode = objectValue?.get("mode")?.jsonPrimitive?.contentOrNull ?: "text"
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)
            ) {
                DesktopOutlinedTextField(command, { text ->
                    onChange(JsonArray(value.mapIndexed { itemIndex, existing ->
                        if (itemIndex != index) existing else commandJson(text, mode)
                    }))
                }, Modifier.weight(1f), singleLine = true, enabled = enabled)
                if (!localExecution) {
                    val modeField = SettingsField("mode", "", FieldType.Choice, "", listOf("text" to "Text", "hidden" to "Hidden", "password" to "Password"))
                    val modeValue = remember(element) { mutableStateMapOf<String, JsonElement>("mode" to JsonPrimitive(mode)) }
                    Box(Modifier.width(125.dp)) { ChoiceField(modeField, modeValue, enabled) }
                    LaunchedEffect(modeValue["mode"]) {
                        modeValue["mode"]?.jsonPrimitive?.contentOrNull?.let { selectedMode ->
                            onChange(JsonArray(value.mapIndexed { itemIndex, existing -> if (itemIndex != index) existing else commandJson(command, selectedMode) }))
                        }
                    }
                }
                IconButton({ onChange(JsonArray(value.filterIndexed { itemIndex, _ -> itemIndex != index })) }, enabled = enabled) {
                    Icon(phosphorIcon("trash"), "Remove command", Modifier.size(16.dp), tint = DesktopTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun CollectionAddButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(phosphorIcon("plus"), null, Modifier.size(16.dp), tint = Color.White)
            Spacer(Modifier.width(5.dp))
            Text(label)
        }
    }
}

internal fun secretMatchesQuery(secret: JsonObject?, query: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    return listOf("label", "slug", "user").any { key -> needle in secret?.get(key).primitiveContentOrEmpty().lowercase() }
}

// A slug that was never typed by hand follows the label: blank, or the slug of the previous label (plus a
// uniqueness suffix). Once the user edits the slug itself it is left alone.
internal fun isAutoSlug(label: String, slug: String): Boolean =
    slug.isBlank() || Regex("^${Regex.escape(slugifySecret(label))}(-\\d+)?$").matches(slug)

internal fun withAutoSlug(before: JsonObject, after: JsonObject, otherSlugs: Set<String>): JsonObject {
    if (!isAutoSlug(before["label"].primitiveContentOrEmpty(), before["slug"].primitiveContentOrEmpty())) return after
    val label = after["label"].primitiveContentOrEmpty()
    val slug = if (label.isBlank()) "" else uniqueSecretSlug(slugifySecret(label), otherSlugs)
    return JsonObject(after + ("slug" to JsonPrimitive(slug)))
}

internal fun otherSecretSlugsIn(document: JsonObject?, item: JsonObject): Set<String> =
    ((document?.get("config") as? JsonObject)?.get("encrypted_entities") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { it["uuid"].primitiveContentOrEmpty() != item["uuid"].primitiveContentOrEmpty() }
        .map { it["slug"].primitiveContentOrEmpty() }.filter(String::isNotBlank).toSet()

// Lets a connection's identity field create a reusable secret without leaving the connection editor,
// a "New secret" quick-create overlay, reusing the same row UI as the full Secrets
// settings page (StructuredCollectionRow) so the two stay in sync as secret types evolve.
@Composable
internal fun QuickCreateSecretDialog(existingSlugs: Set<String>, onCreate: (JsonObject) -> Unit, onClose: () -> Unit) {
    val spec = collectionSpecs.getValue("encrypted_entities")
    var item by remember {
        mutableStateOf(JsonObject(spec.defaults + mapOf("uuid" to JsonPrimitive(java.util.UUID.randomUUID().toString()), "type" to JsonPrimitive("login_password"))))
    }
    var error by remember { mutableStateOf<String?>(null) }
    fun create() {
        if (isBlankSecret(item)) { error = "Enter the new secret details."; return }
        val withSlug = if (item["slug"].primitiveContentOrEmpty().isBlank())
            JsonObject(item + ("slug" to JsonPrimitive(uniqueSecretSlug(slugifySecret(item["label"].primitiveContentOrEmpty()), existingSlugs))))
        else item
        val message = validateSecrets(listOf(withSlug))
        if (message != null) { error = message; return }
        onCreate(withSlug)
        onClose()
    }
    // Replaces the connection editor's save, which would otherwise reach this dialog's fields.
    CompositionLocalProvider(LocalDialogSubmit provides ::create) {
    val openedItem = remember { item }
    DialogWindow(onCloseRequest = onClose, onPreviewKeyEvent = dismissOnEscapeUnlessDirty({ item != openedItem }, onClose), title = "New secret", icon = appIconPainter(), state = rememberParentCenteredDialogState(440.dp, 410.dp)) {
        DesktopSurface(Modifier.width(440.dp)) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Text("New global secret", style = DesktopTheme.typography.titleLarge)
                Text(
                    "Create a reusable secret without leaving this connection. Existing secrets can be managed in Settings › Secrets.",
                    fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant
                )
                Column {
                    StructuredCollectionRow(spec, item, 0, true, null, onChange = { item = it }, onDelete = {}, showDelete = false, otherSecretSlugs = existingSlugs)
                }
                error?.let { Text(it, color = DesktopTheme.colorScheme.error, fontSize = 12.sp) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                    TextButton(onClick = onClose) { Text("Cancel") }
                    Button(onClick = ::create) { Text("Create secret") }
                }
            }
        }
    }
    }
}

internal fun collectionPropertyVisible(spec: CollectionSpec, item: JsonObject, property: CollectionProperty): Boolean {
    if (spec === collectionSpecs["ssh_actions"]) {
        val local = item["execution"].primitiveContentOrEmpty() == "local"
        if (property.name in setOf("suppress_output", "platforms")) return local
    }
    if (spec === collectionSpecs["ai_configurations"] && property.name == "api_key") {
        return item["provider"].primitiveContentOrEmpty().ifBlank { "openai" } != "ollama"
    }
    if (spec === collectionSpecs["ai_configurations"] && property.name == "account_id") {
        return item["provider"].primitiveContentOrEmpty() == "cloudflare"
    }
    if (spec !== collectionSpecs["encrypted_entities"]) return true
    val type = item["type"].primitiveContentOrEmpty().ifBlank { "password" }
    return when (property.name) {
        "label", "slug", "type" -> true
        "user" -> type !in setOf("password", "tls_certificate")
        "password" -> type !in setOf("login_key", "ssh_agent", "tls_certificate")
        "key_passphrase", "private_key" -> type == "login_key"
        "public_key" -> type in setOf("login_key", "ssh_agent", "tls_certificate")
        "agent_fingerprint" -> type == "ssh_agent"
        else -> false
    }
}

internal fun normalizeActionForExecution(item: JsonObject): JsonObject {
    if (item["execution"].primitiveContentOrEmpty() != "local") {
        return JsonObject(item + ("suppress_output" to JsonPrimitive(false)))
    }
    val commands = (item["commands"] as? JsonArray).orEmpty().map { entry ->
        commandJson((entry as? JsonObject)?.get("command").primitiveContentOrEmpty(), "text")
    }
    val platforms = (item["platforms"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: JsonArray(listOf(JsonPrimitive("all")))
    return JsonObject(item + mapOf("commands" to JsonArray(commands), "platforms" to platforms))
}

internal fun commandJson(command: String, mode: String): JsonElement = buildJsonObject { put("command", command); put("mode", mode) }

