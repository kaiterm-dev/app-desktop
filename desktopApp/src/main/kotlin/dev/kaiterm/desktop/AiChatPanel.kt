package dev.kaiterm.desktop

import dev.kaiterm.shared.ai.AiChatSession
import dev.kaiterm.shared.ai.AiCommandProposal
import dev.kaiterm.shared.ai.AiMemoryProposal
import dev.kaiterm.shared.ai.AiMessage
import dev.kaiterm.shared.ai.AiTurnResult
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.swing.SwingUtilities

/**
 * Holds one AI Mode conversation for a single terminal pane: chat history, pending proposals, and the run/skip/save
 * actions. It exists from the moment the pane opens, so the panel shows while the connection is still being prepared;
 * [ready] hands it the chat session once the remote environment has been discovered. Owns its own coroutine scope (mirroring [FleetRunManager]'s convention) so an in-flight request can be
 * cancelled via [stop] without the caller having to manage a job. Only one turn runs at a time, Send is disabled
 * while [busy], so the user either waits for it to finish or hits Stop before sending anything else.
 */
@Stable
internal class AiChatController(
    val configurationName: String,
    val connectionName: String,
    private val terminalSession: LocalTerminalSession,
    private val persistMemory: (String) -> Unit
) {
    private var session: AiChatSession? = null
    // The UI thread, not IO: the lists below are read by the chat panel's layout, and changing them from another thread
    // mid-layout crashed it (index out of bounds). The session's network and terminal calls suspend instead of blocking.
    private val scope = CoroutineScope(SupervisorJob() + java.util.concurrent.Executor(SwingUtilities::invokeLater).asCoroutineDispatcher())
    val messages = mutableStateListOf<AiMessage>()
    val commands = mutableStateListOf<AiCommandProposal>()
    val memories = mutableStateListOf<AiMemoryProposal>()
    var busy by mutableStateOf(true)
        private set
    /** What the assistant is waiting for before it can chat; blank once it is ready or preparing failed. */
    var preparing by mutableStateOf("Connecting")
        private set
    var thinking by mutableStateOf(false)
        private set
    var runningCallId by mutableStateOf<String?>(null)
        private set
    var abortRequested by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    fun preparing(status: String) { preparing = status }

    fun ready(session: AiChatSession) {
        this.session = session
        preparing = ""
        busy = false
    }

    /** Preparing failed: the panel stays, showing [message], with sending disabled. */
    fun failed(message: String) {
        preparing = ""
        error = message
    }

    private fun appendResult(result: AiTurnResult) {
        if (result.text.isNotBlank()) messages += AiMessage("assistant", result.text)
        commands += result.commands
        memories += result.memories
    }

    private fun runTurn(defaultError: String, block: suspend (AiChatSession) -> AiTurnResult) {
        val session = session ?: return
        busy = true
        error = ""
        scope.launch {
            thinking = true
            try {
                appendResult(block(session))
            } catch (throwable: Throwable) {
                error = throwable.message ?: defaultError
            } finally {
                thinking = false
                busy = false
            }
        }
    }

    fun sendMessage(message: String) {
        val trimmed = message.trim()
        if (trimmed.isBlank() || busy) return
        messages += AiMessage("user", trimmed)
        runTurn("The AI request failed.") { it.chat(trimmed) }
    }

    fun run(proposal: AiCommandProposal) {
        val session = session
        if (busy || session == null) return
        runningCallId = proposal.callId
        abortRequested = false
        busy = true
        error = ""
        scope.launch {
            try {
                if (terminalSession.isAlternateScreenActive()) {
                    error = "A full-screen terminal application is active. Exit Less, Vim, Nano, top, or the current application before running an AI command."
                    return@launch
                }
                val result = terminalSession.runAiCommand(proposal.command, hideOutput = false) ?: AiCommandResult(false, "")
                val aborted = abortRequested
                commands.removeAll { it.callId == proposal.callId }
                thinking = true
                try {
                    appendResult(session.submitCommandResult(proposal, result.output, ok = result.ok && !aborted, aborted = aborted))
                } finally {
                    thinking = false
                }
            } catch (throwable: Throwable) {
                error = throwable.message ?: "Could not run the proposed command."
            } finally {
                runningCallId = null
                busy = false
            }
        }
    }

    fun abort() {
        abortRequested = true
        terminalSession.abortAiCommand()
    }

    /** Cancels the AI request currently in flight (the network wait, not a running shell command; see [abort]). */
    fun stop() {
        if (thinking) session?.stop()
    }

    fun skip(proposal: AiCommandProposal) {
        if (busy) return
        commands.removeAll { it.callId == proposal.callId }
        runTurn("Could not skip the command.") { it.declineCommand(proposal) }
    }

    fun save(memory: AiMemoryProposal) {
        memories.removeAll { it.callId == memory.callId }
        persistMemory(memory.text)
        session?.memoryResult(memory, saved = true)
    }

    fun dismiss(memory: AiMemoryProposal) {
        memories.removeAll { it.callId == memory.callId }
        session?.memoryResult(memory, saved = false)
    }

    fun dispose() {
        scope.cancel()
    }
}

@Composable
internal fun AiChatPanel(controller: AiChatController, modifier: Modifier = Modifier) {
    var input by remember { mutableStateOf("") }
    var composing by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val itemCount = controller.messages.size + controller.commands.size + controller.memories.size + if (controller.thinking) 1 else 0
    LaunchedEffect(itemCount) { if (itemCount > 0) listState.animateScrollToItem(itemCount - 1) }

    fun submit() {
        val text = input
        if (text.isBlank()) return
        input = ""
        controller.sendMessage(text)
    }

    Column(
        modifier
            .width(360.dp)
            .fillMaxHeight()
            .background(DesktopTheme.colorScheme.surfaceContainer)
            .border(BorderStroke(1.dp, DesktopTheme.colorScheme.outlineVariant))
            .padding(DesktopDimensions.SpacingMd),
        verticalArrangement = Arrangement.spacedBy(DesktopDimensions.SpacingSm)
    ) {
        Column {
            Text("AI assistant · ${controller.configurationName}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = DesktopTheme.colorScheme.onSurface)
            Text(controller.connectionName, fontSize = 11.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
        }
        DesktopHorizontalDivider()
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(controller.messages) { message -> AiMessageBubble(message) }
            if (controller.preparing.isNotBlank()) item { AiThinkingRow(controller.preparing) }
            if (controller.thinking) item { AiThinkingRow("Thinking", onStop = controller::stop) }
            items(controller.commands, key = { it.callId }) { proposal ->
                AiCommandProposalCard(
                    proposal = proposal,
                    enabled = !controller.busy && controller.runningCallId == null,
                    running = controller.runningCallId == proposal.callId,
                    abortRequested = controller.abortRequested,
                    onRun = { controller.run(proposal) },
                    onAbort = controller::abort,
                    onSkip = { controller.skip(proposal) }
                )
            }
            items(controller.memories, key = { it.callId }) { memory ->
                AiMemoryProposalCard(
                    memory = memory,
                    enabled = !controller.busy,
                    onSave = { controller.save(memory) },
                    onDismiss = { controller.dismiss(memory) }
                )
            }
        }
        if (controller.error.isNotBlank()) Text(controller.error, color = DesktopTheme.colorScheme.error, fontSize = 11.sp)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DesktopOutlinedTextField(
                value = input,
                onValueChange = { input = it },
                onComposingChange = { composing = it },
                modifier = Modifier.weight(1f).onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && !event.isShiftPressed && !composing) {
                        submit(); true
                    } else false
                },
                placeholder = { Text("Ask what to inspect or change...") },
                enabled = !controller.busy,
                minLines = 1
            )
            TextButton(enabled = input.isNotBlank() && !controller.busy, onClick = ::submit) { Text("Send") }
        }
    }
}

@Composable
private fun AiMessageBubble(message: AiMessage) {
    val background = when (message.role) {
        "user" -> DesktopTheme.colorScheme.primary.copy(alpha = 0.16f)
        "error" -> DesktopTheme.colorScheme.error.copy(alpha = 0.14f)
        else -> DesktopTheme.colorScheme.surfaceVariant
    }
    Box(Modifier.fillMaxWidth().background(background, DesktopShapes.Medium).padding(8.dp)) {
        Text(message.text, fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurface)
    }
}

@Composable
private fun AiThinkingRow(label: String, onStop: (() -> Unit)? = null) {
    var dotCount by remember { mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(450)
            dotCount = dotCount % 3 + 1
        }
    }
    Row(
        Modifier.fillMaxWidth()
            .background(DesktopTheme.colorScheme.surfaceVariant, DesktopShapes.Medium)
            .border(1.dp, DesktopTheme.colorScheme.outlineVariant, DesktopShapes.Medium)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(label + ".".repeat(dotCount), fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        if (onStop != null) TextButton(onClick = onStop) { Text("Stop") }
    }
}

@Composable
private fun AiCommandProposalCard(
    proposal: AiCommandProposal,
    enabled: Boolean,
    running: Boolean,
    abortRequested: Boolean,
    onRun: () -> Unit,
    onAbort: () -> Unit,
    onSkip: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth()
            .background(DesktopTheme.colorScheme.surfaceVariant, DesktopShapes.Medium)
            .border(1.dp, DesktopTheme.colorScheme.outlineVariant, DesktopShapes.Medium)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(formatAiRiskLabel(proposal.risk), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = aiRiskColor(proposal.risk))
        if (proposal.explanation.isNotBlank()) Text(proposal.explanation, fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurface)
        Text(proposal.command, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = DesktopTheme.colorScheme.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = enabled, onClick = onSkip) { Text("Skip") }
            if (running) TextButton(onClick = onAbort) { Text(if (abortRequested) "Send Ctrl+C again" else "Abort") }
            Button(enabled = enabled, onClick = onRun) { Text(if (running) "Running" else "Run") }
        }
    }
}

@Composable
private fun AiMemoryProposalCard(memory: AiMemoryProposal, enabled: Boolean, onSave: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(DesktopTheme.colorScheme.surfaceVariant, DesktopShapes.Medium)
            .border(1.dp, DesktopTheme.colorScheme.outlineVariant, DesktopShapes.Medium)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Memory", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DesktopTheme.colorScheme.onSurface)
        Text(memory.text, fontSize = 12.sp, color = DesktopTheme.colorScheme.onSurface)
        Text(memory.reason, fontSize = 11.sp, color = DesktopTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(enabled = enabled, onClick = onDismiss) { Text("Dismiss") }
            Button(enabled = enabled, onClick = onSave) { Text("Save") }
        }
    }
}

private fun formatAiRiskLabel(risk: String) = when (risk) {
    "read_only" -> "Read only"
    "destructive" -> "Destructive"
    else -> "Changes system"
}

private fun aiRiskColor(risk: String): Color = when (risk) {
    "read_only" -> StatusGreen
    "destructive" -> StatusRed
    else -> StatusAmber
}
