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

internal data class SettingsCategory(val id: String, val label: String, val group: String)
internal enum class FieldType { Text, Number, Toggle, Choice, SearchChoice, Colors, Collection }
internal data class SettingsField(
    val name: String,
    val label: String,
    val type: FieldType = FieldType.Text,
    val category: String,
    val options: List<Pair<String, String>> = emptyList(),
    val children: List<Pair<String, String>> = emptyList(),
    val enabledBy: String? = null,
    val section: String? = null
)
internal enum class CollectionPropertyType { Text, Password, SecretMultiline, Number, Toggle, Choice, SearchChoice, Multiline, Lines, PlatformChoice, Commands }
internal data class CollectionProperty(
    val name: String,
    val label: String,
    val type: CollectionPropertyType = CollectionPropertyType.Text,
    val options: List<Pair<String, String>> = emptyList()
)
internal data class CollectionSpec(
    val itemLabel: String,
    val summaryField: String,
    val properties: List<CollectionProperty>,
    val defaults: Map<String, JsonElement>
)

internal val actionIconChoices = loadPhosphorIconChoices()

internal fun loadPhosphorIconChoices(): List<Pair<String, String>> {
    val names = runCatching {
        val text = Thread.currentThread().contextClassLoader.getResourceAsStream("phosphoricons/index.json")
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: return@runCatching emptyList<String>()
        Json.decodeFromString<List<String>>(text)
    }.getOrDefault(emptyList())

    return names.sorted()
        .let { icons -> if ("terminal" in icons) icons else listOf("terminal") + icons }
        .map { it to formatPhosphorIconLabel(it) }
}

internal fun formatPhosphorIconLabel(value: String): String =
    value.split('-').filter(String::isNotBlank).joinToString(" ") { part -> part.replaceFirstChar(Char::titlecase) }

internal val phosphorPathRegex = Regex("""<path[^>]*\sd="([^"]+)"""")

@Composable
internal fun SettingsPhosphorIcon(icon: String, modifier: Modifier = Modifier) {
    Icon(
        phosphorIcon(icon),
        contentDescription = null,
        tint = DesktopTheme.colorScheme.onSurface,
        modifier = modifier
    )
}

internal val phosphorIcons = HashMap<String, ImageVector>()

internal fun phosphorIcon(icon: String): ImageVector = phosphorIcons.getOrPut(icon) {
    val text = Thread.currentThread().contextClassLoader.getResourceAsStream("phosphoricons/$icon.svg")
        ?.bufferedReader()
        ?.use { it.readText() }
        ?: Thread.currentThread().contextClassLoader.getResourceAsStream("phosphoricons/terminal.svg")
            ?.bufferedReader()
            ?.use { it.readText() }
            .orEmpty()
    val paths = phosphorPathRegex.findAll(text).mapNotNull { match ->
        runCatching { PathParser().parsePathString(match.groupValues[1]).toNodes() }.getOrNull()
    }.toList()
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 256f, viewportHeight = 256f).apply {
        paths.forEach { nodes ->
            // Phosphor's regular outlines are 16 units wide; an 8 unit stroke on the filled shape makes them bold (24).
            addPath(pathData = nodes, fill = SolidColor(Color.Black), stroke = SolidColor(Color.Black), strokeLineWidth = 8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }
    }.build()
}

internal val collectionSpecs = mapOf(
    "encrypted_entities" to CollectionSpec("Secret", "label", listOf(
        CollectionProperty("label", "Label"), CollectionProperty("slug", "Slug"),
        CollectionProperty("type", "Type", CollectionPropertyType.Choice, listOf(
            "password" to "Password", "login_password" to "Login password", "login_key" to "Login key",
            "ssh_agent" to "SSH agent identity", "tls_certificate" to "TLS CA certificate"
        )),
        CollectionProperty("user", "Username"), CollectionProperty("password", "Password", CollectionPropertyType.Password),
        CollectionProperty("key_passphrase", "Key passphrase", CollectionPropertyType.Password),
        CollectionProperty("private_key", "Private key", CollectionPropertyType.SecretMultiline), CollectionProperty("public_key", "Public key", CollectionPropertyType.Multiline),
        CollectionProperty("agent_fingerprint", "Agent key fingerprint")
    ), mapOf("label" to JsonPrimitive(""), "slug" to JsonPrimitive(""), "type" to JsonPrimitive("password"))),
    "ssh_actions" to CollectionSpec("Action", "name", listOf(
        CollectionProperty("name", "Name"), CollectionProperty("execution", "Execution", CollectionPropertyType.Choice, listOf("remote" to "Remote", "local" to "Local")),
        CollectionProperty("platforms", "Platform", CollectionPropertyType.PlatformChoice),
        CollectionProperty("show_in_context_menu", "Show in terminal context menu", CollectionPropertyType.Toggle),
        CollectionProperty("show_in_sidebar", "Show in sidebar", CollectionPropertyType.Toggle),
        CollectionProperty("icon", "Icon", CollectionPropertyType.SearchChoice, actionIconChoices),
        CollectionProperty("folder", "Folder"),
        CollectionProperty("suppress_output", "Suppress output", CollectionPropertyType.Toggle),
        CollectionProperty("commands", "Commands", CollectionPropertyType.Commands)
    ), mapOf("name" to JsonPrimitive(""), "execution" to JsonPrimitive("remote"), "icon" to JsonPrimitive("terminal"), "commands" to JsonArray(emptyList()), "show_in_context_menu" to JsonPrimitive(true), "show_in_sidebar" to JsonPrimitive(false))),
    "sql_actions" to CollectionSpec("SQL Action", "name", listOf(
        CollectionProperty("name", "Name"),
        CollectionProperty("show_in_context_menu", "Show in terminal context menu", CollectionPropertyType.Toggle),
        CollectionProperty("show_in_sidebar", "Show in sidebar", CollectionPropertyType.Toggle),
        CollectionProperty("icon", "Icon", CollectionPropertyType.SearchChoice, actionIconChoices),
        CollectionProperty("folder", "Folder"),
        CollectionProperty("commands", "SQL statements", CollectionPropertyType.Commands)
    ), mapOf("name" to JsonPrimitive(""), "action_kind" to JsonPrimitive("sql"), "execution" to JsonPrimitive("remote"), "commands" to JsonArray(emptyList()), "show_in_context_menu" to JsonPrimitive(true))),
    "runbooks" to CollectionSpec("Runbook", "name", listOf(
        CollectionProperty("name", "Name"), CollectionProperty("connection_uuids", "Fleet hosts and folders", CollectionPropertyType.Lines),
        CollectionProperty("folder_paths", "Folder paths", CollectionPropertyType.Lines), CollectionProperty("action_uuid", "Action", CollectionPropertyType.SearchChoice)
    ), mapOf("name" to JsonPrimitive(""), "connection_uuids" to JsonArray(emptyList()), "folder_paths" to JsonArray(emptyList()), "action_uuid" to JsonPrimitive(""))),
    "tunnels" to CollectionSpec("Tunnel", "name", listOf(
        CollectionProperty("name", "Name"), CollectionProperty("connection_uuid", "Host", CollectionPropertyType.SearchChoice),
        CollectionProperty("type", "Type", CollectionPropertyType.Choice, listOf("local" to "Local", "remote" to "Remote", "dynamic" to "Dynamic SOCKS")),
        CollectionProperty("bind_host", "Bind address"), CollectionProperty("listen_port", "Listen port", CollectionPropertyType.Number),
        CollectionProperty("target_host", "Target host"), CollectionProperty("target_port", "Target port", CollectionPropertyType.Number),
        CollectionProperty("open_url", "Open URL"), CollectionProperty("auto_start", "Start automatically", CollectionPropertyType.Toggle)
    ), mapOf("name" to JsonPrimitive(""), "type" to JsonPrimitive("local"), "bind_host" to JsonPrimitive("127.0.0.1"), "listen_port" to JsonPrimitive(0), "target_port" to JsonPrimitive(0))),
    "ai_configurations" to CollectionSpec("AI configuration", "name", listOf(
        CollectionProperty("name", "Name"), CollectionProperty("provider", "Provider", CollectionPropertyType.Choice, listOf(
            "openai" to "OpenAI", "xai" to "Grok (xAI)", "gemini" to "Gemini", "nvidia" to "NVIDIA", "groq" to "Groq", "cloudflare" to "Cloudflare Workers AI", "ollama" to "Ollama"
        )), CollectionProperty("account_id", "Cloudflare account ID"), CollectionProperty("api_key", "API key", CollectionPropertyType.Password), CollectionProperty("model", "Model")
    ), mapOf("name" to JsonPrimitive(""), "provider" to JsonPrimitive("openai"), "model" to JsonPrimitive("")))
)

internal val settingsCategories = listOf(
    SettingsCategory("appearance", "Appearance", "Workspace"),
    SettingsCategory("terminal", "Terminal", "Workspace"),
    SettingsCategory("connections", "Connections", "Workspace"),
    SettingsCategory("secrets", "Secrets", "Workspace"),
    SettingsCategory("ssh", "SSH", "Protocols"),
    SettingsCategory("sftp", "SFTP", "Protocols"),
    SettingsCategory("ftp", "FTP", "Protocols"),
    SettingsCategory("mysql", "MySQL / MariaDB", "Protocols"),
    SettingsCategory("commands", "SSH Actions", "Automation"),
    SettingsCategory("sql-actions", "SQL Actions", "Automation"),
    SettingsCategory("runbooks", "Runbooks", "Automation"),
    SettingsCategory("tunnels", "Tunnels", "Automation"),
    SettingsCategory("ai", "AI", "Automation"),
    SettingsCategory("mcp", "MCP Server", "Automation"),
    SettingsCategory("shortcuts", "Shortcuts", "Advanced"),
    SettingsCategory("variables", "Variables", "Advanced"),
    SettingsCategory("sync", "Account & Data", "KaiTerm"),
    SettingsCategory("about", "About", "KaiTerm")
)

internal val HOST_KEY_CHOICES = listOf("ask" to "Ask when new or changed", "accept-new" to "Trust new, refuse changed", "off" to "Don't check")
internal fun fieldVisible(name: String) = name !in setOf("ssh_additional_options", "sftp_additional_options")

/** Options only the built-in (libssh2) SSH client has; they replace the OpenSSH "Additional options" for the common cases. */
internal fun libssh2Fields(prefix: String, category: String) = listOf(
    SettingsField("${prefix}_keepalive_interval", "Keepalive interval (seconds, 0 turns it off)", FieldType.Number, category),
    SettingsField("${prefix}_keepalive_count", "Unanswered keepalives before disconnecting", FieldType.Number, category),
    SettingsField("${prefix}_ciphers", "Ciphers (comma separated, empty for the default)", FieldType.Text, category),
    SettingsField("${prefix}_macs", "MACs (comma separated, empty for the default)", FieldType.Text, category),
    SettingsField("${prefix}_kex_algorithms", "Key exchange algorithms (comma separated, empty for the default)", FieldType.Text, category),
    SettingsField("${prefix}_host_key_algorithms", "Host key algorithms (comma separated, empty for the default)", FieldType.Text, category),
    SettingsField("${prefix}_address_family", "Address family", FieldType.Choice, category, listOf("any" to "Any", "ipv4" to "IPv4 only", "ipv6" to "IPv6 only")),
    SettingsField("${prefix}_agent_socket", "SSH agent socket (empty for SSH_AUTH_SOCK)", FieldType.Text, category),
    SettingsField("${prefix}_known_hosts_file", "Also trust keys in this known_hosts file (for example ~/.ssh/known_hosts)", FieldType.Text, category)
)

internal val settingsFields = listOf(
    SettingsField("font_family", "Font family", FieldType.SearchChoice, "appearance", options = terminalFontFamilies.map { it to it }),
    SettingsField("font_size", "Font size", FieldType.Number, "appearance"),
    SettingsField("color_mode", "Color mode", FieldType.Choice, "appearance", listOf("system" to "System", "light" to "Light", "dark" to "Dark")),
    SettingsField("theme", "Theme", FieldType.SearchChoice, "appearance", options = loadThemeOptions()),
    SettingsField("interface_colors", "Interface color", FieldType.Colors, "appearance", children = listOf("accent_color" to "Accent")),
    SettingsField("show_connection_type", "Show connection type", FieldType.Toggle, "appearance"),
    SettingsField("show_connection_host", "Show connection host", FieldType.Toggle, "appearance"),
    SettingsField("tree_colors_enabled", "Customize tree colors", FieldType.Toggle, "appearance"),
    SettingsField("tree_colors", "Connection tree colors", FieldType.Colors, "appearance", children = listOf(
        "tree_color_folder" to "Folder", "tree_color_cluster" to "Cluster", "tree_color_ssh" to "SSH",
        "tree_color_sftp" to "SFTP", "tree_color_ftp" to "FTP", "tree_color_mysql" to "MySQL / MariaDB"
    ), enabledBy = "tree_colors_enabled"),
    SettingsField("sidebar_on_right", "Sidebar on right", FieldType.Toggle, "appearance"),
    SettingsField("window_controls_on_left", "Window controls on left", FieldType.Toggle, "appearance"),
    SettingsField("use_system_window_decorations", "Use system window decorations (restart required)", FieldType.Toggle, "appearance"),

    SettingsField("cursor_shape", "Cursor shape", FieldType.Choice, "terminal", listOf("block" to "Block", "underline" to "Underline", "bar" to "Bar")),
    SettingsField("on_disconnect_behavior", "On disconnect", FieldType.Choice, "terminal", listOf("wait_for_key" to "Wait for key", "exit" to "Close immediately")),
    SettingsField("scrollback_lines", "Scrollback lines", FieldType.Number, "terminal"),
    SettingsField("retain_terminal_history_on_reconnect", "Retain terminal history on reconnect", FieldType.Toggle, "terminal"),
    SettingsField("hide_commands_from_history", "Hide KaiTerm commands from shell history", FieldType.Toggle, "terminal"),
    SettingsField("scroll_on_keystroke", "Scroll on keystroke", FieldType.Toggle, "terminal"),
    SettingsField("scrollbar_visible", "Scrollbar visible", FieldType.Toggle, "terminal"),
    SettingsField("audible_bell", "Audible bell", FieldType.Toggle, "terminal"),
    SettingsField("shell_program", "Shell program (local terminals)", category = "terminal"),
    SettingsField("word_separators", "Extra word separators (double-click), e.g. =;,", FieldType.Text, "terminal"),

    SettingsField("probe_connection_port", "Probe connection port", FieldType.Toggle, "connections"),
    SettingsField("probe_connection_timeout", "Probe connection timeout", FieldType.Number, "connections", enabledBy = "probe_connection_port"),
    SettingsField("connection_stagger", "Connections, commands, and port probe stagger (seconds, 0.1 increments)", FieldType.Number, "connections"),
    SettingsField("encrypted_entities", "Secrets", FieldType.Collection, "secrets"),

    SettingsField("ssh_compression", "Compression", FieldType.Toggle, "ssh"),
    SettingsField("ssh_unique_sock_proxy", "Unique SOCKS proxy", FieldType.Toggle, "ssh"),
    SettingsField("ssh_timeout", "Timeout", FieldType.Number, "ssh"),
    SettingsField("ssh_host_key_checking", "Host key checking", FieldType.Choice, "ssh", listOf("ask" to "Ask when new or changed", "accept-new" to "Trust new, refuse changed", "off" to "Don't check")),
    SettingsField("ssh_actions", "SSH Actions", FieldType.Collection, "commands"),

    SettingsField("sql_actions", "SQL Actions", FieldType.Collection, "sql-actions"),
    SettingsField("database_tls_mode", "TLS", FieldType.Choice, "mysql", listOf("disabled" to "Disabled", "trust" to "Enabled, trust everything", "verify" to "Enabled, verify certificate")),
    SettingsField("database_tls_certificate", "CA certificate", FieldType.SearchChoice, "mysql"),
    SettingsField("database_timeout", "Timeout", FieldType.Number, "mysql"),
    SettingsField("sftp_compression", "Compression", FieldType.Toggle, "sftp"),
    SettingsField("sftp_timeout", "Timeout", FieldType.Number, "sftp"),
    SettingsField("sftp_host_key_checking", "Host key checking", FieldType.Choice, "sftp", listOf("ask" to "Ask when new or changed", "accept-new" to "Trust new, refuse changed", "off" to "Don't check")),

    SettingsField("ftp_active", "Active", FieldType.Toggle, "ftp"),
    SettingsField("ftp_passive", "Passive", FieldType.Toggle, "ftp"),
    SettingsField("ftp_trace", "Trace", FieldType.Toggle, "ftp"),
    SettingsField("ftp_verbose", "Verbose", FieldType.Toggle, "ftp"),
    SettingsField("ftp_host_key_checking", "Certificate checking", FieldType.Choice, "ftp", listOf("ask" to "Ask when new or changed", "accept-new" to "Trust new, refuse changed", "off" to "Don't check")),
    SettingsField("ftp_tls", "TLS (FTPS)", FieldType.Choice, "ftp", listOf("auto" to "Use when offered", "required" to "Required", "off" to "Off (plain text)")),
    SettingsField("runbooks", "Fleet Runbooks", FieldType.Collection, "runbooks"),
    SettingsField("tunnels", "SSH tunnels", FieldType.Collection, "tunnels"),
    SettingsField("ai_configurations", "AI configurations", FieldType.Collection, "ai"),

) + libssh2Fields("ssh", "ssh") + libssh2Fields("sftp", "sftp")

internal val shortcutDefinitions = listOf(
    "edit_selected" to "Edit selected item",
    "focus_search" to "Focus search",
    "toggle_connection_tree" to "Collapse or expand connection tree",
    "split_horizontal" to "Split horizontally",
    "split_vertical" to "Split vertically",
    "search_terminal" to "Search",
    "copy_terminal" to "Copy terminal selection",
    "paste_terminal" to "Paste into terminal",
    "duplicate_terminal" to "Duplicate terminal",
    "open_local_terminal" to "Open local terminal",
    "switch_tab_previous" to "Previous tab",
    "switch_tab_next" to "Next tab"
)

internal val variableRows = listOf(
    "{name}" to "The name of the connection.", "{type}" to "The connection type.",
    "{folder}" to "The folder the connection belongs to.", "{host}" to "The hostname or IP address.",
    "{host_rslv}" to "The selected host resolved to an IP address.",
    "{port}" to "The connection port.", "{identity_user}" to "The username from the selected secret.",
    "{identity_password}" to "The password from the selected secret.", "{identity_key_file}" to "Path to the selected secret key file.",
    "{identity_key_passphrase}" to "The passphrase for the selected secret key.", "{proxy_port}" to "The dynamic SOCKS proxy port.",
    "{proxy_host}" to "The SOCKS proxy host.", "{proxy_url}" to "The SOCKS proxy URL.",
    "{uuid}" to "The connection UUID.", "{connection_path}" to "The folder plus connection name.",
    "{user_host}" to "The SSH-style user@host target.", "{host_port}" to "The host:port pair.",
    "{home}" to "The current user home directory.", "{config_dir}" to "KaiTerm configuration directory.",
    "{password slug}" to "A saved secret password by slug.", "{user slug}" to "A saved secret username by slug.",
    "{key_file slug}" to "A saved secret key file by slug.", "{key_passphrase slug}" to "A saved secret key passphrase by slug."
)

@Composable
internal fun GlobalSettingsPage(
    document: JsonObject,
    dataService: DesktopDataService,
    initialCategory: String? = null,
    onSyncStateChange: () -> Unit = {},
    onDocumentChange: (JsonObject) -> Unit,
    onSave: (JsonObject) -> Unit,
    onClose: () -> Unit,
    onDirtyChange: (Boolean) -> Unit = {}
) {
    val visibleCategories = settingsCategories
    // Keyed on the saved config, so a restore, import or sync made while this page is open is not overwritten by a stale draft.
    val savedConfig = document["config"]?.jsonObject ?: JsonObject(emptyMap())
    val values = remember(savedConfig) {
        mutableStateMapOf<String, JsonElement>().apply {
            putAll(jvmSettingDefaults())
            putAll(savedConfig)
        }
    }
    val openedValues = remember(values) { values.toMap() }
    val dirty = values.toMap() != openedValues
    SideEffect { onDirtyChange(dirty) }
    var activeCategory by remember { mutableStateOf(initialCategory?.takeIf { id -> visibleCategories.any { it.id == id } } ?: visibleCategories.first().id) }
        var secretsError by remember { mutableStateOf<String?>(null) }
        fun save() {
            val secrets = (values["encrypted_entities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            fun rows(key: String) = (values[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val problem = listOf(
                "secrets" to validateSecrets(secrets),
                "commands" to validateActions(rows("ssh_actions")),
                "tunnels" to validateTunnels(rows("tunnels")),
                "runbooks" to validateRunbooks(rows("runbooks")),
                "ai" to validateAiConfigurations(rows("ai_configurations"))
            ).firstOrNull { it.second != null }
            if (problem != null) {
                secretsError = problem.second
                activeCategory = problem.first
                return
            }
            secretsError = null
            values["encrypted_entities"] = JsonArray(secrets.filterNot(::isBlankSecret))
            onSave(JsonObject(document + ("config" to JsonObject(values.toMap()))))
        }

    CompositionLocalProvider(LocalDialogSubmit provides ::save) {
        DesktopSurface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(DesktopDimensions.TitleBarHeight).padding(
                        start = DesktopDimensions.SpacingMd,
                        end = DesktopDimensions.SpacingMd
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Settings", style = DesktopTheme.typography.headlineSmall)
                }
                DesktopHorizontalDivider()
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    SettingsNavigation(visibleCategories, activeCategory, parseComposeColor(values.text("accent_color")), onCategory = { activeCategory = it })
                    DesktopVerticalDivider()
                    SettingsPanel(activeCategory, values, document, dataService, onDocumentChange, onSyncStateChange, Modifier.weight(1f).fillMaxHeight())
                }
                DesktopHorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().height(44.dp).padding(horizontal = DesktopDimensions.SpacingMd),
                    horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    secretsError?.let { Text(it, color = DesktopTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.weight(1f)) }
                    TextButton(onClick = onClose) { Text("Cancel") }
                    Button(onClick = ::save) { Text("Save") }
                }
            }
        }
    }
}

@Composable
private fun SettingsNavigation(categories: List<SettingsCategory>, active: String, accentColor: Color, onCategory: (String) -> Unit) {
    Column(
        Modifier.width(180.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(DesktopDimensions.SpacingSm)
    ) {
        var previousGroup = ""
        categories.forEach { category ->
            if (category.group != previousGroup) {
                Text(
                    category.group.uppercase(),
                    color = DesktopTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 8.dp, top = if (previousGroup.isEmpty()) 4.dp else 10.dp, bottom = 2.dp)
                )
                previousGroup = category.group
            }
            DesktopNavigationItem(
                label = { Text(category.label, fontSize = 13.sp) },
                selected = active == category.id,
                onClick = { onCategory(category.id) },
                modifier = Modifier.fillMaxWidth().height(DesktopDimensions.TreeRowHeight),
                selectedColor = accentColor
            )
        }
    }
}

@Composable
private fun SettingsPanel(
    category: String,
    values: MutableMap<String, JsonElement>,
    document: JsonObject,
    dataService: DesktopDataService,
    onDocumentChange: (JsonObject) -> Unit,
    onSyncStateChange: () -> Unit,
    modifier: Modifier
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(DesktopDimensions.SpacingMd)) {
        Text(settingsCategories.first { it.id == category }.label, style = DesktopTheme.typography.titleLarge)
        Spacer(Modifier.height(DesktopDimensions.SpacingSm))
        when (category) {
            "shortcuts" -> ShortcutSettings(values)
            "variables" -> VariablesPanel()
            "sync" -> AccountPanel(document, dataService, onDocumentChange, onSyncStateChange)
            "about" -> AboutPanel()
            "mcp" -> McpPanel()
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
                    var previousSection: String? = null
                    settingsFields.filter { fieldVisible(it.name) && it.category == category && (!isMac || it.name != "window_controls_on_left") }.forEach { field ->
                        if (field.section != null && field.section != previousSection) {
                            Text(
                                field.section,
                                style = DesktopTheme.typography.titleSmall,
                                color = DesktopTheme.colorScheme.primary,
                                modifier = if (previousSection == null) Modifier else Modifier.padding(top = DesktopDimensions.SpacingSm)
                            )
                        }
                        if (field.name != "database_tls_certificate" || values.text("database_tls_mode") == "verify") {
                            SettingsControl(if (field.name == "database_tls_certificate") field.copy(options = certificateChoices(JsonObject(values))) else field, values, document)
                        }
                        previousSection = field.section
                    }
                }
            }
        }
        if (category == "secrets") Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun SettingsControl(field: SettingsField, values: MutableMap<String, JsonElement>, document: JsonObject? = null, saved: JsonObject? = null) {
    val enabled = field.enabledBy?.let { values.boolean(it) } ?: true
    Box(Modifier.fillMaxWidth()) {
        when (field.type) {
            FieldType.Toggle -> ToggleField(field, values, enabled)
            FieldType.Choice -> ChoiceField(field, values, enabled)
            FieldType.SearchChoice -> SearchChoiceField(field, values, enabled)
            FieldType.Colors -> ColorFields(field, values, enabled)
            FieldType.Collection -> CollectionField(field, values, enabled, document, saved ?: document?.get("config") as? JsonObject)
            FieldType.Text, FieldType.Number -> TextField(field, values, enabled)
        }
    }
}
