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
import androidx.compose.material3.ExposedDropdownMenu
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
internal fun List<Pair<String, String>>.sortedForDropdown(): List<Pair<String, String>> {
    val (pinned, rest) = partition { it.first.isBlank() }
    return pinned + rest.sortedBy { it.second }
}

@Composable
internal fun SearchChoiceField(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean, onSelect: ((String) -> Unit)? = null) {
    var expanded by remember { mutableStateOf(false) }
    val selectedValue = values.text(field.name)
    val selectedLabel = field.options.firstOrNull { it.first == selectedValue }?.second ?: selectedValue
    val iconChoice = field.name == "icon"
    DesktopDropdownTrigger(
        displayText = selectedLabel,
        onClick = { expanded = true },
        enabled = enabled,
        label = if (field.label.isBlank()) null else ({ Text(field.label) }),
        modifier = Modifier.fillMaxWidth()
    )
    if (expanded) SearchChoicePicker(
        label = field.label.ifBlank { "Choose a value" },
        selectedValue = selectedValue,
        options = field.options,
        iconChoice = iconChoice,
        onDismiss = { expanded = false },
        onSelect = { value ->
            values[field.name] = JsonPrimitive(value)
            onSelect?.invoke(value)
            expanded = false
        }
    )
}

@Composable
private fun SearchChoicePicker(
    label: String,
    selectedValue: String,
    options: List<Pair<String, String>>,
    iconChoice: Boolean,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val selectedLabel = options.firstOrNull { it.first == selectedValue }?.second ?: selectedValue
    var query by remember(selectedValue) { mutableStateOf(selectedLabel) }
    val matches = options.sortedForDropdown().filter { query.isBlank() || query == selectedLabel || it.second.contains(query, ignoreCase = true) }
    var highlighted by remember(matches, selectedValue) { mutableIntStateOf(matches.indexOfFirst { it.first == selectedValue }.coerceAtLeast(0)) }
    val listState = rememberLazyListState()
    val searchFocus = remember { FocusRequester() }
    var selectAllRequest by remember { mutableIntStateOf(0) }
    fun move(step: Int) {
        if (matches.isNotEmpty()) highlighted = (highlighted + step + matches.size) % matches.size
    }
    LaunchedEffect(Unit) {
        searchFocus.requestFocus()
        selectAllRequest++
    }
    LaunchedEffect(highlighted) {
        if (highlighted >= 0) listState.scrollToItem((highlighted - 2).coerceAtLeast(0))
    }
    Popup(CenteredPopupPositionProvider, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true, dismissOnClickOutside = true)) {
        DesktopSurface(
            modifier = Modifier.width(440.dp),
            shape = DesktopShapes.Medium,
            color = DesktopTheme.colorScheme.surfaceContainer,
            border = androidx.compose.foundation.BorderStroke(1.dp, DesktopTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(DesktopDimensions.SpacingMd), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Text(label, style = DesktopTheme.typography.titleLarge)
                DesktopOutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    selectAllRequest = selectAllRequest,
                    fieldModifier = Modifier.focusRequester(searchFocus).onPreviewKeyEvent { event ->
                        if (event.key !in setOf(Key.DirectionUp, Key.DirectionDown, Key.Enter, Key.NumPadEnter)) false
                        else if (event.type != KeyEventType.KeyDown) true
                        else {
                            when (event.key) {
                                Key.DirectionUp -> move(-1)
                                Key.DirectionDown -> move(1)
                                else -> matches.getOrNull(highlighted)?.let { onSelect(it.first) }
                            }
                            true
                        }
                    }
                    )
                DesktopSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = DesktopShapes.Small,
                    border = androidx.compose.foundation.BorderStroke(1.dp, DesktopTheme.colorScheme.outline)
                ) {
                    if (matches.isEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(DesktopDimensions.SpacingMd), contentAlignment = Alignment.Center) { Text("No matches") }
                    } else {
                        LazyColumn(Modifier.heightIn(max = 340.dp), state = listState) {
                            itemsIndexed(matches) { index, (value, itemLabel) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(DesktopDimensions.FieldHeight).background(
                                        when {
                                            index == highlighted -> DesktopTheme.colorScheme.primary.copy(alpha = 0.24f)
                                            value == selectedValue -> DesktopTheme.colorScheme.primary.copy(alpha = 0.10f)
                                            else -> Color.Transparent
                                        }
                                    ).clickable { onSelect(value) }.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (iconChoice) SettingsPhosphorIcon(value, Modifier.size(DesktopDimensions.IconSize))
                                    Text(itemLabel, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal fun ChoiceField(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val selectedValue = values.text(field.name)
    val selectedLabel = field.options.firstOrNull { it.first == selectedValue }?.second ?: selectedValue
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        DesktopOutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = if (field.label.isBlank()) null else ({ Text(field.label) }),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
            singleLine = true
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            field.options.forEach { (value, label) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(label, fontSize = 14.sp) },
                    onClick = {
                        values[field.name] = JsonPrimitive(value)
                        expanded = false
                    },
                    modifier = Modifier.height(DesktopDimensions.FieldHeight)
                )
            }
        }
    }
}

@Composable
internal fun ToggleField(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(field.label, Modifier.weight(1f), color = fieldColor(enabled))
        DesktopSwitch(
            checked = values.boolean(field.name),
            onCheckedChange = { values[field.name] = JsonPrimitive(it) },
            enabled = enabled
        )
    }
}

@Composable
internal fun TextField(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean) {
    val number = field.type == FieldType.Number
    // A number field keeps its own text so it can be cleared or half typed; a text field edits the value directly.
    var numberText by remember(field.name) { mutableStateOf(values.text(field.name).removeSuffix(".0")) }
    DesktopOutlinedTextField(
        value = if (number) numberText else values.text(field.name),
        onValueChange = {
            if (number) {
                numberText = it
                values[field.name] = numberValue(it)
            } else {
                values[field.name] = JsonPrimitive(it)
            }
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(field.label) },
        enabled = enabled,
        singleLine = true
    )
}

@Composable
internal fun ColorFields(field: SettingsField, values: MutableMap<String, JsonElement>, enabled: Boolean) {
    var picker by remember { mutableStateOf<Pair<String, String>?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Text(field.label, fontWeight = FontWeight.Medium, color = fieldColor(enabled))
        field.children.chunked(3).forEach { rowFields ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowFields.forEach { (name, label) ->
                    val text = values.text(name).ifBlank { "#ffffff" }
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DesktopSurface(
                            modifier = Modifier.size(46.dp).clickable(enabled = enabled) { picker = name to label },
                            color = parseComposeColor(text),
                            shape = DesktopShapes.Small,
                            border = androidx.compose.foundation.BorderStroke(1.dp, DesktopTheme.colorScheme.outline)
                        ) {}
                        DesktopOutlinedTextField(
                            value = text,
                            onValueChange = { values[name] = JsonPrimitive(it) },
                            modifier = Modifier.weight(1f).padding(start = 6.dp),
                            label = { Text(label) },
                            enabled = enabled,
                            singleLine = true
                        )
                    }
                }
                repeat(3 - rowFields.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    picker?.let { (name, label) ->
        DarkColorPickerDialog(
            label = label,
            initial = values.text(name).ifBlank { "#ffffff" },
            onDismiss = { picker = null },
            onChoose = { selected -> values[name] = JsonPrimitive(selected); picker = null }
        )
    }
}

internal fun numberValue(text: String): JsonPrimitive {
    val value = text.trim().toDoubleOrNull() ?: 0.0
    return if (value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e9) JsonPrimitive(value.toInt()) else JsonPrimitive(value)
}

internal fun MutableMap<String, JsonElement>.boolean(name: String): Boolean = this[name]?.jsonPrimitive?.booleanOrNull ?: false
internal fun MutableMap<String, JsonElement>.text(name: String): String = this[name]?.jsonPrimitive?.contentOrNull.orEmpty()
internal fun fieldColor(enabled: Boolean) = if (enabled) Color.Unspecified else Color.Gray
internal fun parseComposeColor(value: String): Color = runCatching { Color(value.removePrefix("#").toLong(16) or 0xFF000000) }.getOrDefault(Color.White)

@Composable
internal fun DarkColorPickerDialog(label: String, initial: String, onDismiss: () -> Unit, onChoose: (String) -> Unit) {
    val color = parseComposeColor(initial)
    var red by remember(initial) { mutableStateOf(color.red) }
    var green by remember(initial) { mutableStateOf(color.green) }
    var blue by remember(initial) { mutableStateOf(color.blue) }
    val selected = Color(red, green, blue)
    val hex = "#%02x%02x%02x".format((red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())
    Popup(CenteredPopupPositionProvider, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true, dismissOnClickOutside = true)) {
        var receivedFocus by remember { mutableStateOf(false) }
        val focused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(focused) {
            if (focused) receivedFocus = true
            else if (receivedFocus) onDismiss()
        }
        DesktopSurface(
            modifier = Modifier.width(420.dp),
            shape = DesktopShapes.Medium,
            color = DesktopTheme.colorScheme.surfaceContainer,
            border = androidx.compose.foundation.BorderStroke(1.dp, DesktopTheme.colorScheme.outline)
        ) {
            Column(Modifier.padding(DesktopDimensions.SpacingMd), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Text("Choose $label color", style = DesktopTheme.typography.titleLarge)
                DesktopSurface(Modifier.fillMaxWidth().height(48.dp), color = selected, shape = DesktopShapes.Medium) {}
                Text(hex, fontWeight = FontWeight.SemiBold)
                ColorSlider("Red", red) { red = it }
                ColorSlider("Green", green) { green = it }
                ColorSlider("Blue", blue) { blue = it }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(onClick = { onChoose(hex) }) { Text("Choose") }
                }
            }
        }
    }
}

@Composable
private fun ColorSlider(label: String, value: Float, onValueChange: (Float) -> Unit) {
    Row(Modifier.height(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(52.dp), fontSize = 12.sp)
        Slider(value, onValueChange, modifier = Modifier.weight(1f).height(24.dp))
        Text((value * 255).toInt().toString(), modifier = Modifier.width(34.dp), fontSize = 12.sp)
    }
}

internal fun loadThemeOptions(): List<Pair<String, String>> = runCatching {
    val text = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream("themes.json")) {
        "themes.json is missing."
    }.bufferedReader().use { it.readText() }
    Json.parseToJsonElement(text).jsonArray.mapNotNull { element ->
        element.jsonObject["name"]?.jsonPrimitive?.contentOrNull?.let { it to it }
    }
}.getOrElse { error("Could not load themes.json: ${it.message}") }

internal fun certificateChoices(config: JsonObject): List<Pair<String, String>> =
    listOf("" to "System trust store") + (config["encrypted_entities"] as? JsonArray).orEmpty().mapNotNull { value ->
        val secret = value as? JsonObject ?: return@mapNotNull null
        if (secret["type"].primitiveContentOrEmpty() != "tls_certificate") null
        else secret["uuid"].primitiveContentOrEmpty() to secret["label"].primitiveContentOrEmpty()
    }
