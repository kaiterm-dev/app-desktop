package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.ActionCommand
import dev.kaiterm.shared.actions.ActionCommandMode
import dev.kaiterm.shared.actions.StartupActionSpec
import java.net.URI

/** Tracks shell-reported directories without exposing OSC 7 to the terminal transcript. */
internal class CurrentDirectoryTracker(private val onDirectory: (String) -> Unit) {
    private companion object {
        const val PREFIX = "\u001B]7;"
        const val MAX_PENDING = 4096
    }

    private var pending = ""

    fun filter(chunk: String): String {
        val input = pending + chunk
        pending = ""
        val visible = StringBuilder()
        var offset = 0
        while (offset < input.length) {
            val start = input.indexOf(PREFIX, offset)
            if (start < 0) {
                val held = input.length - partialPrefixLength(input.substring(offset))
                pending = input.substring(held)
                return visible.append(input, offset, held).toString()
            }
            visible.append(input, offset, start)
            val bell = input.indexOf('\u0007', start + PREFIX.length)
            val st = input.indexOf("\u001B\\", start + PREFIX.length)
            val end = listOf(bell, st).filter { it >= 0 }.minOrNull()
            if (end == null) {
                // Bounded so an OSC 7 that never terminates cannot grow the buffer forever.
                if (input.length - start <= MAX_PENDING) pending = input.substring(start) else visible.append(input, start, input.length)
                return visible.toString()
            }
            directory(input.substring(start + PREFIX.length, end))?.let(onDirectory)
            offset = end + if (end == st) 2 else 1
        }
        return visible.toString()
    }

    /** Length of the longest tail of [text] that is a proper prefix of the OSC 7 introducer. */
    private fun partialPrefixLength(text: String): Int =
        (minOf(PREFIX.length - 1, text.length) downTo 1).firstOrNull { PREFIX.startsWith(text.takeLast(it)) } ?: 0

    private fun directory(uri: String): String? = runCatching { URI(uri).path }.getOrNull()
        ?: uri.removePrefix("file://").substringAfter('/', "").takeIf(String::isNotEmpty)?.let { "/$it" }
}

internal fun shellIntegrationAction() = StartupActionSpec(
    name = "KaiTerm shell integration",
    execution = "remote",
    commands = listOf(ActionCommand(
        "if [ -n \"${'$'}{BASH_VERSION-}\" ]; then __kaiterm_osc7() { printf '\\033]7;file://%s%s\\007' \"${'$'}{HOSTNAME:-localhost}\" \"${'$'}PWD\"; }; PROMPT_COMMAND=\"__kaiterm_osc7${'$'}{PROMPT_COMMAND:+;${'$'}PROMPT_COMMAND}\"; elif [ -n \"${'$'}{ZSH_VERSION-}\" ]; then __kaiterm_osc7() { printf '\\033]7;file://%s%s\\007' \"${'$'}{HOSTNAME:-localhost}\" \"${'$'}PWD\"; }; eval 'precmd_functions+=(__kaiterm_osc7)'; fi",
        ActionCommandMode.Hidden
    )),
    suppressOutput = true
)

/** The hook is POSIX shell code, so local Windows shells (PowerShell, cmd) do not get it. */
internal fun localShellIntegration() =
    if (System.getProperty("os.name").startsWith("Windows", true)) emptyList() else listOf(shellIntegrationAction())
