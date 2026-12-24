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
@Composable
internal fun ConnectionSettingsDialog(document: JsonObject, connection: JsonObject?, onSave: (JsonObject) -> Unit, onClose: () -> Unit, initialCategory: String = "general", onCreateSecret: (JsonObject) -> Unit = {}) {
    val values = remember { mutableStateMapOf<String, JsonElement>().apply {
        putAll(mapOf("uuid" to JsonPrimitive(java.util.UUID.randomUUID().toString()), "type" to JsonPrimitive("ssh"), "port" to JsonPrimitive(22),
            "database_route" to JsonPrimitive("direct"), "database_tls_mode" to JsonPrimitive("verify"), "database_timeout" to JsonPrimitive(30),
            "sftp_before_connection" to JsonArray(emptyList()), "ftp_before_connection" to JsonArray(emptyList())))
        putAll(connection.orEmpty())
    } }
    val isNew = connection?.get("uuid") == null
    var error by remember { mutableStateOf("") }
    val config = document["config"] as? JsonObject ?: JsonObject(emptyMap())
    val accentColor = parseComposeColor(config["accent_color"].primitiveContentOrEmpty())
    val mysql = values.text("type") == "mysql"
    val sftp = values.text("type") == "sftp"
    val ftp = values.text("type") == "ftp"
    val categories = buildList {
        add("general" to "General")
        add("connection" to "Connection")
        if (!mysql) add("startup" to "Startup")
        if (!mysql && !sftp && !ftp) add("commands" to "SSH Actions")
        if (mysql) add("sql-actions" to "SQL Actions")
    }
    var activeCategory by remember { mutableStateOf(initialCategory) }
    LaunchedEffect(values["type"]) {
        if (categories.none { it.first == activeCategory }) activeCategory = "general"
    }
    // Top level, not inside the General page: that page re-enters composition on every tab switch and would reset a typed port.
    LaunchedEffect(values["type"]) {
        if (isNew) values["port"] = JsonPrimitive(when (values.text("type")) { "mysql" -> 3306; "ftp" -> 21; else -> 22 })
    }
    fun save() {
        val selectedSecret = (config["encrypted_entities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .firstOrNull { it["uuid"].primitiveContentOrEmpty() == values.text("identity_uuid") }
        val databaseUser = selectedSecret?.get("user").primitiveContentOrEmpty().ifBlank { values.text("auth_user") }
        if (values.text("name").isBlank() || values.text("host").isBlank() || values.text("port").toDoubleOrNull()?.toInt() !in 1..65535) error = "Enter a name, host, and valid port."
        else if (mysql && databaseUser.isBlank()) error = "Enter a database username."
        else {
            try { onSave(JsonObject(values)); onClose() }
            catch (failure: Exception) { error = "Could not save: ${failure.message ?: failure::class.simpleName}" }
        }
    }
    DialogWindow(onCloseRequest = onClose, title = "Connection", icon = appIconPainter(), state = rememberParentCenteredDialogState(820.dp, 720.dp)) {
        CompositionLocalProvider(LocalDialogSubmit provides ::save) {
        DesktopSurface(Modifier.width(820.dp)) {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(DesktopDimensions.TitleBarHeight).padding(
                        start = DesktopDimensions.SpacingMd,
                        end = DesktopDimensions.SpacingMd
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (isNew) "New connection" else "Edit connection", style = DesktopTheme.typography.headlineSmall)
                }
                DesktopHorizontalDivider()
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.width(180.dp).padding(DesktopDimensions.SpacingSm)) {
                        categories.forEach { (id, label) ->
                            Text(
                                label,
                                modifier = Modifier.fillMaxWidth()
                                    .background(if (activeCategory == id) accentColor.copy(alpha = 0.18f) else Color.Transparent, DesktopShapes.Small)
                                    .clickable { activeCategory = id }
                                    .heightIn(min = DesktopDimensions.TreeRowHeight)
                                    .padding(horizontal = DesktopDimensions.SpacingSm, vertical = DesktopDimensions.SpacingXs),
                                color = if (activeCategory == id) accentColor else DesktopTheme.colorScheme.onSurface,
                                fontSize = 13.sp
                            )
                        }
                    }
                    DesktopVerticalDivider()
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(DesktopDimensions.SpacingMd), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                    Text(categories.first { it.first == activeCategory }.second, style = DesktopTheme.typography.titleLarge)
                    if (activeCategory == "general") {
                    DesktopOutlinedTextField(values.text("name"), { values["name"] = JsonPrimitive(it) }, Modifier.fillMaxWidth().focusRequester(focusRequester), label = { Text("Name") }, singleLine = true)
                    SettingsControl(SettingsField("folder", "Folder", category = ""), values)
                    SettingsControl(SettingsField("type", "Type", FieldType.Choice, "", listOf(
                        "ssh" to "SSH", "sftp" to "SFTP", "ftp" to "FTP", "mysql" to "MySQL / MariaDB"
                    )), values)
                    if (!mysql && !sftp && !ftp) {
                        DesktopOutlinedTextField(values.text("ai_context"), { values["ai_context"] = JsonPrimitive(it.take(4000)) }, Modifier.fillMaxWidth(),
                            label = { Text("AI context") }, placeholder = { Text("For example: This is a Proxmox server, or this web server runs Nginx.") }, minLines = 3)
                    }
                    val secrets = (config["encrypted_entities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    val supportedSecrets = if (ftp || mysql) setOf("password", "login_password") else setOf("password", "login_password", "login_key", "ssh_agent")
                    var quickCreateSecretOpen by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                        Box(Modifier.weight(1f)) {
                            SearchChoiceField(SettingsField("identity_uuid", "Secret", FieldType.SearchChoice, "", listOf("" to "Enter credentials here") + secrets
                                .filter { it["type"].primitiveContentOrEmpty() in supportedSecrets }
                                .map { it["uuid"].primitiveContentOrEmpty() to it["label"].primitiveContentOrEmpty() }), values, true)
                        }
                        TextButton(onClick = { quickCreateSecretOpen = true }) { Text("New secret") }
                    }
                    if (quickCreateSecretOpen) {
                        QuickCreateSecretDialog(
                            existingSlugs = secrets.map { it["slug"].primitiveContentOrEmpty() }.toSet(),
                            onCreate = { secret ->
                                onCreateSecret(secret)
                                values["identity_uuid"] = JsonPrimitive(secret["uuid"].primitiveContentOrEmpty())
                            },
                            onClose = { quickCreateSecretOpen = false }
                        )
                    }
                    val selectedSecret = secrets.firstOrNull { it["uuid"].primitiveContentOrEmpty() == values.text("identity_uuid") }
                    if (selectedSecret == null || selectedSecret["type"].primitiveContentOrEmpty() == "password") {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                            Box(Modifier.weight(1f)) { SettingsControl(SettingsField("auth_user", "Username", category = ""), values) }
                            if (selectedSecret == null) {
                                var passwordRevealed by remember { mutableStateOf(false) }
                                DesktopOutlinedTextField(value = values.text("auth_password"), onValueChange = { values["auth_password"] = JsonPrimitive(it) }, label = { Text("Password") },
                                    visualTransformation = secretTransformation(passwordRevealed), singleLine = true, modifier = Modifier.weight(1f),
                                    trailingIcon = { SecretVisibilityToggle(passwordRevealed, { passwordRevealed = !passwordRevealed }) })
                            }
                        }
                    }
                    if (selectedSecret == null) {
                        if (!mysql && !ftp) {
                            SecretMultilineField(values.text("auth_private_key"), { values["auth_private_key"] = JsonPrimitive(it) }, "Private key")
                            var passphraseRevealed by remember { mutableStateOf(false) }
                            DesktopOutlinedTextField(values.text("auth_key_passphrase"), { values["auth_key_passphrase"] = JsonPrimitive(it) }, Modifier.fillMaxWidth(),
                                label = { Text("Key passphrase") }, visualTransformation = secretTransformation(passphraseRevealed), singleLine = true,
                                trailingIcon = { SecretVisibilityToggle(passphraseRevealed, { passphraseRevealed = !passphraseRevealed }) })
                        }
                    }
                    }
                    if (activeCategory == "connection") {
                    SettingsControl(SettingsField("host", "Host", category = ""), values)
                    SettingsControl(SettingsField("port", "Port", FieldType.Number, ""), values)
                    if (mysql) {
                        SettingsControl(SettingsField("database_name", "Default database", category = ""), values)
                        SettingsControl(SettingsField("database_route", "Route", FieldType.Choice, "", listOf("direct" to "Direct", "ssh" to "Via SSH")), values)
                        if (values.text("database_route") == "ssh") {
                            val choices = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                                .filter { it["type"].primitiveContentOrEmpty() == "ssh" }.map { it["uuid"].primitiveContentOrEmpty() to it["name"].primitiveContentOrEmpty() }
                            SettingsControl(SettingsField("database_ssh_profile", "SSH connection", FieldType.SearchChoice, "", choices), values)
                        }
                        SettingsControl(SettingsField("override_globals", "Override global settings", FieldType.Toggle, ""), values)
                        if (values["override_globals"]?.jsonPrimitive?.booleanOrNull == true) {
                            SettingsControl(SettingsField("probe_connection_port", "Probe connection port", FieldType.Toggle, ""), values)
                            SettingsControl(SettingsField("probe_connection_timeout", "Probe connection timeout", FieldType.Number, "", enabledBy = "probe_connection_port"), values)
                            settingsFields.filter { it.category == "mysql" }.forEach { field ->
                                if (field.name != "database_tls_certificate" || values.text("database_tls_mode") == "verify")
                                    SettingsControl(if (field.name == "database_tls_certificate") field.copy(options = certificateChoices(config)) else field, values)
                            }
                        }
                    } else if (sftp) {
                        val choices = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                            .filter { it["type"].primitiveContentOrEmpty() == "ssh" }
                            .map { it["uuid"].primitiveContentOrEmpty() to it["name"].primitiveContentOrEmpty() }
                        SettingsControl(SettingsField("sftp_proxy_jump", "Proxy jump", FieldType.SearchChoice, "", listOf("" to "None") + choices), values)
                        SettingsControl(SettingsField("override_globals", "Override global settings", FieldType.Toggle, ""), values)
                        if (values["override_globals"]?.jsonPrimitive?.booleanOrNull == true) {
                            SettingsControl(SettingsField("probe_connection_port", "Probe connection port", FieldType.Toggle, ""), values)
                            SettingsControl(SettingsField("probe_connection_timeout", "Probe connection timeout", FieldType.Number, "", enabledBy = "probe_connection_port"), values)
                            settingsFields.filter { fieldVisible(it.name) && it.category == "sftp" }.forEach { SettingsControl(it.copy(category = ""), values) }
                        }
                    } else if (ftp) {
                        SettingsControl(SettingsField("override_globals", "Override global settings", FieldType.Toggle, ""), values)
                        if (values["override_globals"]?.jsonPrimitive?.booleanOrNull == true) {
                            SettingsControl(SettingsField("probe_connection_port", "Probe connection port", FieldType.Toggle, ""), values)
                            SettingsControl(SettingsField("probe_connection_timeout", "Probe connection timeout", FieldType.Number, "", enabledBy = "probe_connection_port"), values)
                            settingsFields.filter { fieldVisible(it.name) && it.category == "ftp" }.forEach { SettingsControl(it.copy(category = ""), values) }
                        }
                    } else {
                        val choices = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                            .filter { it["type"].primitiveContentOrEmpty() == "ssh" && it["uuid"].primitiveContentOrEmpty() != values.text("uuid") }
                            .map { it["uuid"].primitiveContentOrEmpty() to it["name"].primitiveContentOrEmpty() }
                        SettingsControl(SettingsField("ssh_proxy_jump", "Proxy jump", FieldType.SearchChoice, "", listOf("" to "None") + choices), values)
                        SettingsControl(SettingsField("ssh_persistence", "Connection persistence", FieldType.Choice, "", listOf("none" to "None", "screen" to "screen", "tmux" to "tmux")), values)
                        SettingsControl(SettingsField("override_globals", "Override global settings", FieldType.Toggle, ""), values)
                        if (values["override_globals"]?.jsonPrimitive?.booleanOrNull == true) {
                            SettingsControl(SettingsField("probe_connection_port", "Probe connection port", FieldType.Toggle, ""), values)
                            SettingsControl(SettingsField("probe_connection_timeout", "Probe connection timeout", FieldType.Number, "", enabledBy = "probe_connection_port"), values)
                            settingsFields.filter { fieldVisible(it.name) && it.category == "ssh" }.forEach { SettingsControl(it.copy(category = ""), values) }
                        }
                    }
                    }
                    if (activeCategory == "startup") {
                        val beforeCaption = "Runs on this computer, before the connection is made."
                        if (sftp) ActionReferenceListField("Before connection starts", beforeCaption, "sftp_before_connection", values, config, execution = "local")
                        else if (ftp) ActionReferenceListField("Before connection starts", beforeCaption, "ftp_before_connection", values, config, execution = "local")
                        else {
                            ActionReferenceListField("Before connection starts", beforeCaption, "ssh_before_connection", values, config, execution = "local")
                            DesktopHorizontalDivider(Modifier.padding(vertical = DesktopDimensions.SpacingXs))
                            ActionReferenceListField("After connection connects", "Runs on the remote host, right after you're connected.", "ssh_after_connection", values, config)
                        }
                    }
                    if (activeCategory == "commands" || activeCategory == "sql-actions") {
                        settingsFields.filter { fieldVisible(it.name) && it.category == activeCategory }.forEach { SettingsControl(it, values, saved = connection) }
                    }
                    if (error.isNotEmpty()) Text(error, color = DesktopTheme.colorScheme.error)
                    }
                }
                DesktopHorizontalDivider()
                Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = DesktopDimensions.SpacingMd), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClose) { Text("Cancel") }
                    Button(onClick = ::save) { Text("Save") }
                }
            }
        }
        }
    }
}

private enum class BulkValueType { Text, Number, Toggle, Choice, Lines, Multiline, Password, References, Collection }
private data class BulkConnectionField(val name: String, val label: String, val type: BulkValueType = BulkValueType.Text, val options: List<Pair<String, String>> = emptyList())

private fun bulkConnectionFields(document: JsonObject): List<BulkConnectionField> {
    val connections = (document["connections"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val connectionChoices = listOf("" to "None") + connections.filter { it["type"].primitiveContentOrEmpty() == "ssh" }
        .map { it["uuid"].primitiveContentOrEmpty() to it["name"].primitiveContentOrEmpty() }
    val secrets = (document["config"]?.jsonObject?.get("encrypted_entities") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val secretChoices = listOf("" to "Enter credentials here") + secrets.map { it["uuid"].primitiveContentOrEmpty() to it["label"].primitiveContentOrEmpty() }
    val certificates = listOf("" to "System trust store") + secrets.filter { it["type"].primitiveContentOrEmpty() == "tls_certificate" }
        .map { it["uuid"].primitiveContentOrEmpty() to it["label"].primitiveContentOrEmpty() }
    fun toggle(name: String, label: String) = BulkConnectionField(name, label, BulkValueType.Toggle)
    fun number(name: String, label: String) = BulkConnectionField(name, label, BulkValueType.Number)
    fun lines(name: String, label: String) = BulkConnectionField(name, label, BulkValueType.Lines)
    return listOf(
        BulkConnectionField("name", "General - Name"),
        BulkConnectionField("type", "General - Type", BulkValueType.Choice, listOf("ssh" to "SSH", "sftp" to "SFTP", "ftp" to "FTP", "mysql" to "MySQL / MariaDB")),
        BulkConnectionField("folder", "General - Folder"),
        BulkConnectionField("ai_context", "General - SSH - AI context", BulkValueType.Multiline),
        BulkConnectionField("identity_uuid", "General - Secret", BulkValueType.Choice, secretChoices),
        BulkConnectionField("auth_user", "General - Username"),
        BulkConnectionField("auth_password", "General - Password", BulkValueType.Password),
        BulkConnectionField("auth_private_key", "General - SSH/SFTP - Private key", BulkValueType.Multiline),
        BulkConnectionField("auth_key_passphrase", "General - SSH/SFTP - Key passphrase", BulkValueType.Password),
        BulkConnectionField("host", "Connection - Host"), number("port", "Connection - Port"),
        BulkConnectionField("database_name", "Connection - MYSQL - Default database"),
        BulkConnectionField("database_route", "Connection - MYSQL - Route", BulkValueType.Choice, listOf("direct" to "Direct", "ssh" to "Via SSH")),
        BulkConnectionField("database_ssh_profile", "Connection - MYSQL - SSH connection", BulkValueType.Choice, connectionChoices),
        BulkConnectionField("database_tls_mode", "Connection - MYSQL - TLS", BulkValueType.Choice, listOf("disabled" to "Disabled", "trust" to "Enabled, trust everything", "verify" to "Enabled, verify certificate")),
        BulkConnectionField("database_tls_certificate", "Connection - MYSQL - CA certificate", BulkValueType.Choice, certificates),
        number("database_timeout", "Connection - MYSQL - Timeout"),
        BulkConnectionField("ssh_proxy_jump", "Connection - SSH - Proxy jump", BulkValueType.Choice, connectionChoices),
        BulkConnectionField("ssh_persistence", "Connection - SSH - Connection persistence", BulkValueType.Choice, listOf("none" to "None", "screen" to "screen", "tmux" to "tmux")),
        BulkConnectionField("sftp_proxy_jump", "Connection - SFTP - Proxy jump", BulkValueType.Choice, connectionChoices),
        toggle("override_globals", "Connection - Override global settings"),
        toggle("probe_connection_port", "Connection - Probe connection port"), number("probe_connection_timeout", "Connection - Probe connection timeout"),
        toggle("ssh_compression", "Connection - SSH - Compression"),
        toggle("ssh_unique_sock_proxy", "Connection - SSH - Unique SOCKS proxy"), number("ssh_timeout", "Connection - SSH - Timeout"),
        lines("ssh_additional_options", "Connection - SSH - Additional options"), BulkConnectionField("ssh_before_connection", "Startup - SSH - Before connection starts", BulkValueType.References),
        BulkConnectionField("ssh_after_connection", "Startup - SSH - After connection connects", BulkValueType.References), BulkConnectionField("ssh_actions", "Commands - SSH - SSH Actions", BulkValueType.Collection),
        BulkConnectionField("sql_actions", "Sql-actions - MYSQL - SQL Actions", BulkValueType.Collection), toggle("sftp_compression", "Connection - SFTP - Compression"),
        number("sftp_timeout", "Connection - SFTP - Timeout"), lines("sftp_additional_options", "Connection - SFTP - Additional options"),
        BulkConnectionField("sftp_before_connection", "Startup - SFTP - Before connection starts", BulkValueType.References), toggle("ftp_active", "Connection - FTP - Active"),
        toggle("ftp_passive", "Connection - FTP - Passive"), toggle("ftp_trace", "Connection - FTP - Trace"),
        toggle("ftp_verbose", "Connection - FTP - Verbose"), BulkConnectionField("ftp_before_connection", "Startup - FTP - Before connection starts", BulkValueType.References),
        *listOf("ssh" to "SSH", "sftp" to "SFTP").flatMap { (p, label) ->
            libssh2Fields(p, p).map { f ->
                val type = when (f.type) { FieldType.Number -> BulkValueType.Number; FieldType.Choice -> BulkValueType.Choice; else -> BulkValueType.Text }
                BulkConnectionField(f.name, "Connection - $label - ${f.label}", type, f.options)
            }
        }.toTypedArray(),
        BulkConnectionField("ssh_host_key_checking", "Connection - SSH - Host key checking", BulkValueType.Choice, HOST_KEY_CHOICES),
        BulkConnectionField("sftp_host_key_checking", "Connection - SFTP - Host key checking", BulkValueType.Choice, HOST_KEY_CHOICES),
        BulkConnectionField("ftp_tls", "Connection - FTP - TLS (FTPS)", BulkValueType.Choice, listOf("auto" to "Use when offered", "required" to "Required", "off" to "Off (plain text)")),
        BulkConnectionField("ftp_host_key_checking", "Connection - FTP - Certificate checking", BulkValueType.Choice, HOST_KEY_CHOICES)
    ).filter { fieldVisible(it.name) }
}

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal fun BulkConnectionEditDialog(document: JsonObject, title: String, count: Int, onSave: (String, JsonElement) -> Unit, onClose: () -> Unit) {
    val fields = remember(document) { bulkConnectionFields(document) }
    var selectedField by remember { mutableStateOf<BulkConnectionField?>(null) }
    var fieldMenuOpen by remember { mutableStateOf(false) }
    var choiceMenuOpen by remember { mutableStateOf(false) }
    var text by remember(selectedField) { mutableStateOf(when (selectedField?.name) { "port" -> "22"; "database_timeout" -> "30"; else -> "" }) }
    var toggle by remember(selectedField) { mutableStateOf(false) }
    var choice by remember(selectedField) { mutableStateOf(when (selectedField?.name) { "type" -> "ssh"; "database_route" -> "direct"; "database_tls_mode" -> "verify"; "ssh_persistence" -> "none"; else -> "" }) }
    val structuredValue = remember(selectedField) { mutableStateMapOf<String, JsonElement>().apply { selectedField?.let { put(it.name, JsonArray(emptyList())) } } }
    var confirm by remember { mutableStateOf(false) }
    val canSave = selectedField != null && (selectedField?.name !in setOf("name", "host") || text.isNotBlank())
    fun value(): JsonElement = when (selectedField?.type) {
        BulkValueType.Number -> numberValue(text)
        BulkValueType.Toggle -> JsonPrimitive(toggle)
        BulkValueType.Choice -> if (choice.isBlank() && selectedField?.name in setOf("identity_uuid", "database_ssh_profile", "database_tls_certificate", "ssh_proxy_jump", "sftp_proxy_jump")) JsonNull else JsonPrimitive(choice)
        BulkValueType.Lines -> JsonArray(text.lines().map(String::trim).filter(String::isNotBlank).map(::JsonPrimitive))
        BulkValueType.References, BulkValueType.Collection -> structuredValue[selectedField?.name] ?: JsonArray(emptyList())
        else -> if (text.isBlank() && selectedField?.name in setOf("auth_password", "auth_private_key", "auth_key_passphrase")) JsonNull else JsonPrimitive(text)
    }
    DialogWindow(onCloseRequest = onClose, onPreviewKeyEvent = dismissOnEscapeUnlessDirty({ selectedField != null }, onClose), title = title, icon = appIconPainter(), state = rememberParentCenteredDialogState(500.dp, 340.dp), resizable = false) {
        CompositionLocalProvider(LocalDialogSubmit provides { if (canSave) confirm = true }) {
        DesktopSurface(Modifier.width(500.dp)) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                Text("$title ($count)", style = DesktopTheme.typography.titleLarge)
                Text("$count connection${if (count == 1) " will" else "s will"} be updated.", color = DesktopTheme.colorScheme.onSurfaceVariant)
                Text("Field", fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
                ExposedDropdownMenuBox(expanded = fieldMenuOpen, onExpandedChange = { fieldMenuOpen = it }) {
                    DesktopOutlinedTextField(
                        value = selectedField?.label.orEmpty(),
                        onValueChange = {},
                        readOnly = true,
                        placeholder = { Text("Choose a field…") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = fieldMenuOpen) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        singleLine = true
                    )
                    ExposedDropdownMenu(expanded = fieldMenuOpen, onDismissRequest = { fieldMenuOpen = false }) {
                        fields.sortedBy { it.label }.forEach { field ->
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(field.label) },
                                onClick = { selectedField = field; fieldMenuOpen = false },
                                modifier = Modifier.height(DesktopDimensions.FieldHeight)
                            )
                        }
                    }
                }
                selectedField?.let { field ->
                    when (field.type) {
                        BulkValueType.Toggle -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Text("New value", Modifier.weight(1f)); DesktopSwitch(toggle, { toggle = it }) }
                        BulkValueType.Choice -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("New value", fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
                            ExposedDropdownMenuBox(expanded = choiceMenuOpen, onExpandedChange = { choiceMenuOpen = it }) {
                                val label = field.options.firstOrNull { it.first == choice }?.second.orEmpty()
                                DesktopOutlinedTextField(
                                    value = label,
                                    onValueChange = {},
                                    readOnly = true,
                                    placeholder = { Text("Choose a value…") },
                                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = choiceMenuOpen) },
                                    modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                                    singleLine = true
                                )
                                ExposedDropdownMenu(expanded = choiceMenuOpen, onDismissRequest = { choiceMenuOpen = false }) {
                                    field.options.sortedForDropdown().forEach { (value, option) ->
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(option) },
                                            onClick = { choice = value; choiceMenuOpen = false },
                                            modifier = Modifier.height(DesktopDimensions.FieldHeight)
                                        )
                                    }
                                }
                            }
                        }
                        BulkValueType.References -> {
                            val isBefore = field.name.endsWith("before_connection")
                            ActionReferenceListField(
                                "New value",
                                if (isBefore) "Runs on this computer, before the connection is made." else "Runs on the remote host, right after you're connected.",
                                field.name, structuredValue, document["config"]?.jsonObject ?: JsonObject(emptyMap()),
                                execution = if (isBefore) "local" else null
                            )
                        }
                        BulkValueType.Collection -> SettingsControl(SettingsField(field.name, "New value", FieldType.Collection, ""), structuredValue)
                        else -> {
                            val password = field.type == BulkValueType.Password
                            var revealed by remember { mutableStateOf(false) }
                            DesktopOutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("New value") },
                                visualTransformation = if (password) secretTransformation(revealed) else androidx.compose.ui.text.input.VisualTransformation.None,
                                trailingIcon = if (password) ({ SecretVisibilityToggle(revealed, { revealed = !revealed }) }) else null,
                                singleLine = field.type !in setOf(BulkValueType.Lines, BulkValueType.Multiline), minLines = 3)
                        }
                    }
                }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End)) {
                    TextButton(onClick = onClose) { Text("Cancel") }
                    Button(onClick = { confirm = true }, enabled = canSave) { Text("Save") }
                }
            }
        }
        }
    }
    if (confirm) CompactAlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("Update connections?") },
        text = { Text("Set \"${selectedField?.label}\" on $count connection${if (count == 1) "" else "s"}?") },
        confirmButton = { Button(onClick = { selectedField?.let { onSave(it.name, value()) } }) { Text("Update") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun ActionReferenceListField(
    label: String,
    caption: String,
    name: String,
    values: MutableMap<String, JsonElement>,
    config: JsonObject,
    execution: String? = null
) {
    val selected = (values[name] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
    val actions = ((config["ssh_actions"] as? JsonArray).orEmpty() + (values["ssh_actions"] as? JsonArray).orEmpty()).mapNotNull { it as? JsonObject }
        .filter { execution == null || it["execution"].primitiveContentOrEmpty().ifBlank { "remote" } == execution }
    fun actionLabel(action: JsonObject) = listOf(action["folder"].primitiveContentOrEmpty().trim('/'), action["name"].primitiveContentOrEmpty()).filter(String::isNotBlank).joinToString(" / ")
    Column(
        Modifier.fillMaxWidth()
            .background(DesktopTheme.colorScheme.surfaceVariant.copy(alpha = 0.20f), DesktopShapes.Medium)
            .border(1.dp, DesktopTheme.colorScheme.outlineVariant, DesktopShapes.Medium)
            .padding(DesktopDimensions.SpacingSm),
        verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)
    ) {
        Text(label, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text(caption, fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
        if (selected.isEmpty()) {
            Text("No actions added.", fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = DesktopDimensions.SpacingXs))
        }
        selected.forEach { uuid ->
            val action = actions.firstOrNull { it["uuid"].primitiveContentOrEmpty() == uuid }
            Row(
                Modifier.fillMaxWidth().background(DesktopTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), DesktopShapes.Small)
                    .padding(start = DesktopDimensions.SpacingSm, end = DesktopDimensions.SpacingXs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(action?.let(::actionLabel).orEmpty().ifBlank { "Unavailable action" }, Modifier.weight(1f), fontSize = 13.sp)
                IconButton(onClick = { values[name] = JsonArray(selected.filter { it != uuid }.map(::JsonPrimitive)) }, modifier = Modifier.size(28.dp)) {
                    Icon(phosphorIcon("trash"), "Remove action", Modifier.size(16.dp), tint = DesktopTheme.colorScheme.error)
                }
            }
        }
        val available = actions.filter { it["uuid"].primitiveContentOrEmpty() !in selected }
        if (available.isNotEmpty()) {
            DesktopHorizontalDivider(Modifier.padding(vertical = DesktopDimensions.SpacingXs / 2))
            var addMenuOpen by remember(name, selected) { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Add action", fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
                ExposedDropdownMenuBox(expanded = addMenuOpen, onExpandedChange = { addMenuOpen = it }) {
                    DesktopOutlinedTextField(
                        value = "",
                        onValueChange = {},
                        readOnly = true,
                        placeholder = { Text("Choose action") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = addMenuOpen) },
                        modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
                        singleLine = true
                    )
                    ExposedDropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                        available.sortedBy { actionLabel(it).lowercase() }.forEach { action ->
                            val uuid = action["uuid"].primitiveContentOrEmpty()
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(actionLabel(action), fontSize = 14.sp) },
                                onClick = {
                                    values[name] = JsonArray((selected + uuid).map(::JsonPrimitive))
                                    addMenuOpen = false
                                },
                                modifier = Modifier.height(DesktopDimensions.FieldHeight)
                            )
                        }
                    }
                }
            }
        }
    }
}
