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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontFamily
import kotlinx.serialization.json.*
@Composable
internal fun ShortcutSettings(values: MutableMap<String, JsonElement>) {
    // A saved config may override only some shortcuts; the rest keep their defaults, as in the app itself.
    val defaults = DefaultSettings.desktopConfig.getValue("keyboard_shortcuts") as JsonObject
    val bindings = shortcutDefinitions.associate { (name, _) ->
        name to ((values["keyboard_shortcuts"] as? JsonObject)?.get(name) ?: defaults[name]).primitiveContentOrEmpty()
    }
    shortcutDefinitions.forEach { (name, label) ->
        val binding = bindings.getValue(name)
        val duplicate = shortcutDefinitions.firstOrNull { (other, _) -> other != name && sameShortcut(binding, bindings.getValue(other)) }?.second
        ShortcutField(
            label = label,
            binding = binding,
            note = duplicate?.let { "Same shortcut as \"$it\"; only one of them works." },
            isError = duplicate != null,
            default = defaults[name].primitiveContentOrEmpty(),
            modifier = Modifier.fillMaxWidth().padding(bottom = DesktopDimensions.SpacingSm)
        ) {
            val current = values["keyboard_shortcuts"] as? JsonObject ?: JsonObject(emptyMap())
            values["keyboard_shortcuts"] = JsonObject(current.toMutableMap().apply { put(name, JsonPrimitive(it)) })
        }
    }
}

/** Click the field, then press the new shortcut. Keys a shortcut cannot use are ignored; Tab still moves focus on. */
@Composable
internal fun ShortcutField(
    label: String,
    binding: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    isError: Boolean = false,
    default: String? = null,
    onChange: (String) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var capturing by remember { mutableStateOf(false) }
    fun change(value: String) {
        onChange(value)
        focusManager.clearFocus()
    }
    DesktopOutlinedTextField(
        value = if (capturing) "" else shortcutLabel(binding),
        onValueChange = {},
        readOnly = true,
        modifier = modifier
            .onFocusChanged { capturing = it.hasFocus }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val keyCode = event.key.nativeKeyCode
                val noModifiers = !event.isCtrlPressed && !event.isMetaPressed && !event.isAltPressed && !event.isShiftPressed
                when {
                    keyCode == java.awt.event.KeyEvent.VK_TAB -> return@onPreviewKeyEvent false
                    noModifiers && keyCode in setOf(java.awt.event.KeyEvent.VK_BACK_SPACE, java.awt.event.KeyEvent.VK_DELETE) -> change("")
                    else -> shortcutBinding(keyCode, event.isCtrlPressed, event.isMetaPressed, event.isAltPressed, event.isShiftPressed)?.let(::change)
                }
                true
            },
        label = { Text(label) },
        placeholder = { Text(if (capturing) "Press a shortcut, or Backspace to clear it" else "Not set") },
        trailingIcon = default?.takeIf { it != binding }?.let { value ->
            {
                IconButton(onClick = { change(value) }, modifier = Modifier.size(28.dp)) {
                    Icon(phosphorIcon("clock-counter-clockwise"), "Reset to default", Modifier.size(16.dp), tint = DesktopTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        supportingText = note?.let {
            { Text(it, fontSize = 12.sp, color = if (isError) DesktopTheme.colorScheme.error else DesktopTheme.colorScheme.onSurfaceVariant) }
        },
        isError = isError,
        singleLine = true
    )
}

@Composable
internal fun VariablesPanel() {
    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
        variableRows.forEach { (name, description) ->
            Row(Modifier.fillMaxWidth()) {
                Text(name, color = DesktopTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(190.dp))
                Text(description, color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        }
    }
}

@Composable
internal fun AccountPanel(document: JsonObject, service: DesktopDataService, onDocumentChange: (JsonObject) -> Unit, onSyncStateChange: () -> Unit) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var recoveryCode by remember { mutableStateOf("") }
    var syncPassword by remember { mutableStateOf("") }
    var verificationSent by remember { mutableStateOf(false) }
    var recoveryVisible by remember { mutableStateOf(false) }
    var passkeyPending by remember { mutableStateOf(false) }
    var passkeyCode by remember { mutableStateOf("") }
    var signedIn by remember { mutableStateOf(service.signedIn) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<DataConfirmation?>(null) }
    var passwordRequest by remember { mutableStateOf<PasswordRequest?>(null) }
    val verificationCodeFocus = remember { FocusRequester() }

    fun runOperation(block: suspend () -> String) {
        scope.launch {
            busy = true
            message = runCatching { block() }.fold({ it }, { it.message ?: "Operation failed." })
            onSyncStateChange()
            busy = false
        }
    }

    fun confirm(action: DataConfirmation) {
        confirmation = action
    }

    fun startEmailVerification() {
        if (busy || verificationSent || email.isBlank()) return
        runOperation {
            service.startEmail(email)
            verificationSent = true
            "Verification code sent."
        }
    }

    fun verifyEmailVerification() {
        if (busy || code.isBlank()) return
        runOperation {
            val account = service.verifyEmail(email, code)
            signedIn = true
            "Signed in as $account."
        }
    }

    fun signInWithRecoveryCode() {
        if (busy || email.isBlank() || recoveryCode.isBlank()) return
        runOperation {
            val account = service.loginWithRecoveryCode(email, recoveryCode)
            signedIn = true
            "Signed in as $account. That recovery code has now been used."
        }
    }

    fun savePassphrase() {
        if (busy || syncPassword.length < 8) return
        runOperation {
            service.saveSyncPassphrase(syncPassword)
            "Sync passphrase saved. Choose Download Cloud or Upload Local."
        }
    }

    LaunchedEffect(verificationSent) {
        if (verificationSent) verificationCodeFocus.requestFocus()
    }

    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
    Text("Account", fontWeight = FontWeight.SemiBold)
    if (!signedIn) {
        Text(
            "First time here? Verify your account by email once, then add a passkey after signing in.",
            color = DesktopTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier
        )
        DesktopOutlinedTextField(
            email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Email") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (verificationSent) verificationCodeFocus.requestFocus() else startEmailVerification() })
        )
        if (verificationSent) {
            DesktopOutlinedTextField(
                code, { code = it }, Modifier.fillMaxWidth().focusRequester(verificationCodeFocus), label = { Text("Verification code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { verifyEmailVerification() })
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
            Button(onClick = ::startEmailVerification, enabled = !busy && !verificationSent && email.isNotBlank()) { Text("Continue with email") }
            if (verificationSent) {
                Button(onClick = ::verifyEmailVerification, enabled = !busy && code.isNotBlank()) { Text("Verify") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
            OutlinedButton(onClick = {
                runOperation {
                    passkeyCode = ""
                    passkeyPending = true
                    try {
                        service.signInWithPasskey()
                    } finally {
                        passkeyPending = false
                    }
                    signedIn = true
                    "Signed in with your passkey."
                }
            }, enabled = !busy) { Text("Sign in with Passkey") }
        }
        if (passkeyPending) {
            Text(
                "Approve the passkey in your browser, then type the code it shows.",
                color = DesktopTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )
            DesktopOutlinedTextField(
                passkeyCode, { passkeyCode = it.filter(Char::isDigit).take(6); service.enterPasskeyCode(passkeyCode) }, Modifier.fillMaxWidth(),
                label = { Text("Code shown in the browser") }, singleLine = true
            )
        }
        TextButton(onClick = { recoveryVisible = !recoveryVisible }) {
            Text(if (recoveryVisible) "Hide recovery code" else "Use a recovery code")
        }
        if (recoveryVisible) {
            DesktopOutlinedTextField(
                recoveryCode, { recoveryCode = it }, Modifier.fillMaxWidth(),
                label = { Text("Recovery code") }, singleLine = true,
                keyboardActions = KeyboardActions(onDone = { signInWithRecoveryCode() })
            )
            OutlinedButton(onClick = { signInWithRecoveryCode() }, enabled = !busy && email.isNotBlank() && recoveryCode.isNotBlank()) {
                Text("Use Recovery Code")
            }
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Signed in${service.accountEmail?.let { " as $it" }.orEmpty()}.", Modifier.weight(1f), color = DesktopTheme.colorScheme.primary)
            TextButton(onClick = { runOperation { service.logout(); signedIn = false; "Signed out." } }, enabled = !busy) { Text("Logout") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
            OutlinedButton(onClick = { runOperation { service.enrollPasskey(); "Passkey added. Keep the recovery codes shown in your browser safe." } }, enabled = !busy) {
                Text("Add Passkey")
            }
            TextButton(onClick = { service.resetLocalCredentials(); signedIn = false; message = "Sign in again." }, enabled = !busy) {
                Text("Sign In Again")
            }
        }
        service.syncErrorMessage?.let { error ->
            Column(
                Modifier.fillMaxWidth()
                    .background(DesktopTheme.colorScheme.error.copy(alpha = 0.10f), DesktopShapes.Small)
                    .border(1.dp, DesktopTheme.colorScheme.error.copy(alpha = 0.55f), DesktopShapes.Small)
                    .padding(DesktopDimensions.SpacingSm),
                verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)
            ) {
                Text("Sync problem", color = DesktopTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                Text(error, color = DesktopTheme.colorScheme.error, fontSize = 12.sp)
                Text("Use Sync now to retry, or choose Download Cloud or Upload Local if the histories conflict.",
                    color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        }
        if (service.signedIn) {
            var syncPasswordRevealed by remember { mutableStateOf(false) }
            DesktopOutlinedTextField(
                syncPassword, { syncPassword = it }, Modifier.fillMaxWidth(), label = { Text("Sync passphrase") },
                visualTransformation = secretTransformation(syncPasswordRevealed), singleLine = true,
                trailingIcon = { SecretVisibilityToggle(syncPasswordRevealed, { syncPasswordRevealed = !syncPasswordRevealed }) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { savePassphrase() })
            )
            Row(horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
                Button(onClick = ::savePassphrase, enabled = !busy && syncPassword.length >= 8) { Text("Save") }
                Button(onClick = { confirm(DataConfirmation.Download) }, enabled = !busy && (syncPassword.length >= 8 || service.hasSyncPassphrase)) { Text("Download Cloud") }
                OutlinedButton(onClick = { confirm(DataConfirmation.Upload) }, enabled = !busy && (syncPassword.length >= 8 || service.hasSyncPassphrase)) { Text("Upload Local") }
            }
        }
    }

    DesktopHorizontalDivider()
    Text("Backup / Restore", fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Button(onClick = { passwordRequest = PasswordRequest.Export }, enabled = !busy) { Text("Backup") }
        OutlinedButton(onClick = {
            runOperation {
                val file = service.selectBackupForRestore()
                if (file == null) "" else {
                    passwordRequest = PasswordRequest.Restore(file)
                    ""
                }
            }
        }, enabled = !busy) { Text("Restore") }
    }

    DesktopHorizontalDivider()
    Text("Connections CSV", fontWeight = FontWeight.SemiBold)
    Text("CSV files contain plaintext credentials and private keys.", color = DesktopTheme.colorScheme.error, fontSize = 12.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingXs)) {
        Button(onClick = { confirm(DataConfirmation.ImportCsv) }, enabled = !busy) { Text("Import CSV") }
        OutlinedButton(onClick = { confirm(DataConfirmation.ExportCsv) }, enabled = !busy) { Text("Download CSV") }
        TextButton(onClick = {
            runOperation { service.exportCsvTemplate()?.let { "CSV template written to ${it.path}." } ?: "Export canceled." }
        }, enabled = !busy) { Text("CSV template") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = DesktopTheme.colorScheme.primary, trackColor = DesktopTheme.colorScheme.outlineVariant)
    if (message.isNotBlank()) Text(message, color = DesktopTheme.colorScheme.primary, fontSize = 12.sp)
    }

    confirmation?.let { action ->
        CompactAlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(action.title) },
            text = { Text(action.message) },
            confirmButton = {
                Button(onClick = {
                    confirmation = null
                    when (action) {
                        DataConfirmation.Download -> runOperation {
                            service.download(syncPassword, document, onDocumentChange); "Cloud settings downloaded."
                        }
                        DataConfirmation.Upload -> runOperation { service.upload(document, syncPassword); "Local settings uploaded." }
                        is DataConfirmation.Restore -> runOperation {
                            val restored = service.restoreBackup(action.file, action.password, document)
                            onDocumentChange(restored)
                            "Backup restored."
                        }
                        DataConfirmation.ImportCsv -> runOperation {
                            service.importCsv(document)?.let { (file, merged, skipped) ->
                                onDocumentChange(merged); "Imported ${file.name}${if (skipped > 0) "; skipped $skipped rows" else ""}."
                            } ?: "Import canceled."
                        }
                        DataConfirmation.ExportCsv -> runOperation {
                            service.exportCsv(document)?.let { "CSV written to ${it.path}." } ?: "Export canceled."
                        }
                    }
                }) { Text(action.confirmLabel) }
            },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } }
        )
    }

    passwordRequest?.let { request ->
        PasswordDialog(
            title = if (request is PasswordRequest.Export) "Export Backup Password" else "Restore Backup Password",
            description = if (request is PasswordRequest.Export) {
                "Enter a password of at least 8 characters. Settings remain readable JSON, while passwords, private keys, passphrases, and API keys are encrypted."
            } else {
                "Enter the password used to encrypt this backup's secret fields."
            },
            confirmPassword = request is PasswordRequest.Export,
            onDismiss = { passwordRequest = null },
            onSubmit = { password ->
                passwordRequest = null
                when (request) {
                    PasswordRequest.Export -> runOperation {
                        service.exportBackup(document, password)?.let { "Password-protected backup exported to ${it.path}." } ?: ""
                    }
                    is PasswordRequest.Restore -> {
                        confirmation = DataConfirmation.Restore(request.file, password)
                    }
                }
            }
        )
    }
}

@Composable
internal fun McpPanel() {
    val url = "http://127.0.0.1:${McpServer.port}/mcp"
    val token = McpServer.token.ifEmpty { "<token>" }
    var portText by remember(McpServer.port) { mutableStateOf(McpServer.port.toString()) }
    val json = """{"mcpServers": {"kaiterm": {"url": "$url", "headers": {"Authorization": "Bearer $token"}}}}"""
    val scope = rememberCoroutineScope()
    var runningClient by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Pair<String, McpSetupResult>?>(null) }
    val clients = listOf(
        Triple("claude", "Claude Code", "Adds KaiTerm for your user, so it works from any directory."),
        Triple("codex", "Codex", "Adds KaiTerm to your Codex configuration.")
    )
    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
        Text("Let AI apps that support MCP list your connections, open them and run commands in KaiTerm's terminals. KaiTerm must be running with this enabled; AI apps connect to it and never start it.", color = DesktopTheme.colorScheme.onSurfaceVariant)
        Text(
            "The AI client asks you to approve tool calls, and the tools can run commands on your connections, so enable this only for AI apps you trust.",
            color = DesktopTheme.colorScheme.onSurfaceVariant
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Enable MCP server", Modifier.weight(1f))
            DesktopSwitch(checked = McpServer.enabled, onCheckedChange = McpServer::enable)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Read-only (no commands, input, closing, file writes or memories)", Modifier.weight(1f))
            DesktopSwitch(checked = McpServer.readOnly, onCheckedChange = McpServer::changeReadOnly)
        }
        val portValid = portText.toIntOrNull()?.let { it in 1024..65535 } == true
        fun applyPort() { portText.toIntOrNull()?.takeIf { it != McpServer.port }?.let(McpServer::changePort) }
        // Applied once typing pauses, so the server is not restarted on every digit of a longer port.
        LaunchedEffect(portText) { delay(600); applyPort() }
        DesktopOutlinedTextField(
            portText, { portText = it }, Modifier.fillMaxWidth(),
            label = { Text("Port (1024 to 65535)") }, singleLine = true, isError = !portValid,
            keyboardActions = KeyboardActions(onDone = { applyPort() })
        )
        Text(
            when {
                McpServer.error.isNotEmpty() -> McpServer.error
                McpServer.running -> "Status: Running on $url"
                else -> "Status: Off"
            },
            color = if (McpServer.error.isNotEmpty()) DesktopTheme.colorScheme.error else DesktopTheme.colorScheme.onSurfaceVariant
        )
        Text("Setup", style = DesktopTheme.typography.titleSmall, color = DesktopTheme.colorScheme.primary, modifier = Modifier.padding(top = DesktopDimensions.SpacingSm))
        clients.forEach { (cli, label, description) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label)
                    Text(description, color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                TextButton(
                    enabled = runningClient == null && McpServer.token.isNotEmpty(),
                    onClick = {
                        runningClient = cli
                        scope.launch {
                            val setup = withContext(Dispatchers.IO) { runMcpSetup(cli, url, McpServer.token) }
                            result = label to setup
                            runningClient = null
                        }
                    }
                ) { Text(if (runningClient == cli) "Adding..." else "Add") }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Other clients (mcpServers JSON)")
                Text(maskToken(json, McpServer.token), color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            TextButton(onClick = { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(json), null) }) { Text("Copy") }
        }
        OutlinedButton(onClick = McpServer::regenerateToken) { Text("Regenerate token") }
        Text("Regenerating stops the old token from working. Update the AI apps afterwards.", color = DesktopTheme.colorScheme.onSurfaceVariant)
    }
    result?.let { (label, setup) ->
        CompactAlertDialog(
            onDismissRequest = { result = null },
            title = { Text("Add to $label") },
            text = {
                Column {
                    Text(setup.outcome, fontWeight = FontWeight.SemiBold, color = if (setup.outcome == "Added") DesktopTheme.colorScheme.onSurface else DesktopTheme.colorScheme.error)
                    Text(
                        setup.transcript.trimEnd(), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).padding(top = 8.dp).verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = { Button(onClick = { result = null }) { Text("OK") } },
            width = 560.dp
        )
    }
}

@Composable
internal fun AboutPanel() {
    Column(verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)) {
        Image(appIconPainter(), contentDescription = null, modifier = Modifier.size(72.dp))
        Text("KaiTerm", style = DesktopTheme.typography.headlineMedium)
        Text("Kotlin/JVM desktop application", color = DesktopTheme.colorScheme.onSurfaceVariant)
        Text("Version $appVersion")
        Text("License: GPL 3.0")
        TextButton(onClick = { runCatching { Desktop.getDesktop().browse(URI("https://github.com/kaiterm-dev/app-desktop")) } }) { Text("Source code") }
    }
}

/** A whole number is stored as an integer (22, not 22.0), anything else as a decimal; unreadable text is 0. */
internal fun jvmSettingDefaults(): Map<String, JsonElement> =
    ((DefaultSettings.document.getValue("config") as JsonObject) + DefaultSettings.desktopConfig) +
        ("shell_program" to JsonPrimitive(defaultLocalShell()))

internal sealed class DataConfirmation(val title: String, val message: String, val confirmLabel: String) {
    data object Download : DataConfirmation("Download cloud settings?", "This replaces the settings currently shown by KaiTerm.", "Download")
    data object Upload : DataConfirmation("Upload local settings?", "This replaces the encrypted cloud configuration when its revision still matches.", "Upload")
    data class Restore(val file: java.io.File, val password: String) : DataConfirmation(
        "Restore this password-protected backup?", "Local settings will be replaced.", "Restore"
    )
    data object ImportCsv : DataConfirmation("Import connections?", "New secrets and connections will be added to local settings.", "Import")
    data object ExportCsv : DataConfirmation("Export plaintext connections?", "Anyone with the CSV can read its passwords and private keys.", "Export")
}

internal sealed interface PasswordRequest {
    data object Export : PasswordRequest
    data class Restore(val file: java.io.File) : PasswordRequest
}

@Composable
internal fun PasswordDialog(
    title: String,
    description: String,
    confirmPassword: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit
) {
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val mismatch = confirmPassword && confirmation.isNotEmpty() && password != confirmation
    val focusRequester = remember { FocusRequester() }
    val canSubmit = password.length >= 8 && (!confirmPassword || password == confirmation)
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    CompactAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(description, color = DesktopTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                var passwordRevealed by remember { mutableStateOf(false) }
                var confirmationRevealed by remember { mutableStateOf(false) }
                DesktopOutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focusRequester),
                    label = { Text("Password") }, visualTransformation = secretTransformation(passwordRevealed), singleLine = true,
                    trailingIcon = { SecretVisibilityToggle(passwordRevealed, { passwordRevealed = !passwordRevealed }) },
                    keyboardOptions = KeyboardOptions(imeAction = if (confirmPassword) ImeAction.Next else ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit(password) })
                )
                if (confirmPassword) {
                    DesktopOutlinedTextField(
                        confirmation, { confirmation = it }, Modifier.fillMaxWidth().padding(top = 6.dp),
                        label = { Text("Confirm password") }, visualTransformation = secretTransformation(confirmationRevealed), singleLine = true,
                        trailingIcon = { SecretVisibilityToggle(confirmationRevealed, { confirmationRevealed = !confirmationRevealed }) },
                        isError = mismatch,
                        supportingText = if (mismatch) ({ Text("Backup passwords do not match.") }) else null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (canSubmit) onSubmit(password) })
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(password) },
                enabled = canSubmit
            ) { Text(if (confirmPassword) "Export" else "Restore") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

