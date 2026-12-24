package dev.kaiterm.desktop

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal const val MCP_TOKEN_MASK = "********"
private const val MCP_SETUP_TIMEOUT_SECONDS = 30L

internal class McpSetupResult(val transcript: String, val outcome: String)

private val windows = System.getProperty("os.name").startsWith("Windows")

// User scope makes the server available from any directory; the default local scope is per project.
internal fun claudeAddArgs(url: String, token: String) =
    listOf("claude", "mcp", "add", "--scope", "user", "--transport", "http", "kaiterm", url, "--header", "Authorization: Bearer $token")

internal fun claudeRemoveArgs() = listOf("claude", "mcp", "remove", "kaiterm")
internal fun codexAddArgs(url: String) = listOf("codex", "mcp", "add", "kaiterm", "--url", url)
internal fun codexRemoveArgs() = listOf("codex", "mcp", "remove", "kaiterm")

internal fun codexConfigFile(): File =
    File(System.getenv("CODEX_HOME")?.takeIf { it.isNotEmpty() } ?: (System.getProperty("user.home") + "/.codex"), "config.toml")

/** Appends the token header to [file], on a line of its own. Only valid while the kaiterm table is the last one in the file. */
internal fun appendCodexHeader(file: File, token: String) {
    val needsNewline = file.exists() && file.length() > 0 && !file.readText().endsWith("\n")
    file.appendText((if (needsNewline) "\n" else "") + """http_headers = { Authorization = "Bearer $token" }""" + "\n")
}

internal fun maskToken(text: String, token: String) = if (token.isEmpty()) text else text.replace(token, MCP_TOKEN_MASK)

/** The command line shown in the transcript, quoting arguments that contain spaces. */
internal fun displayCommand(args: List<String>) = args.joinToString(" ") { if (' ' in it) "\"$it\"" else it }

// macOS GUI apps get a minimal PATH, so run through the login shell to apply the PATH of the user's profile.
// `-l -c` is enough for PATH set in .zprofile or .bash_profile (where Homebrew is added); `-i` is avoided because
// interactive shells print noise and may wait on a terminal.
internal fun shellCommand(args: List<String>, shell: String = System.getenv("SHELL").orEmpty().ifEmpty { "/bin/sh" }): List<String> =
    if (windows) listOf("cmd", "/c") + args
    else listOf(shell, "-l", "-c", args.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" })

private class StepResult(val exitCode: Int?, val output: String, val notFound: Boolean)

private fun runStep(args: List<String>): StepResult {
    val process = try {
        ProcessBuilder(shellCommand(args)).redirectErrorStream(true).start()
    } catch (e: java.io.IOException) {
        return StepResult(null, e.message.orEmpty(), true)
    }
    process.outputStream.close()
    val output = StringBuilder()
    val reader = thread(isDaemon = true) { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } }
    if (!process.waitFor(MCP_SETUP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        reader.join(1000)
        return StepResult(null, output.toString() + "Timed out after $MCP_SETUP_TIMEOUT_SECONDS seconds.\n", false)
    }
    reader.join()
    val code = process.exitValue()
    return StepResult(code, output.toString(), code == 127 || (windows && "is not recognized" in output))
}

/** Blocking: call off the UI thread. The transcript has the token masked. */
internal fun runMcpSetup(cli: String, url: String, token: String, codexConfig: File = codexConfigFile()): McpSetupResult {
    require(cli == "claude" || cli == "codex") { "Unknown MCP client $cli." }
    val transcript = StringBuilder()
    fun fail(message: String) = McpSetupResult(maskToken(transcript.toString(), token), message)
    fun step(args: List<String>): StepResult {
        transcript.appendLine("$ ${displayCommand(args)}")
        return runStep(args).also { transcript.append(it.output) }
    }
    // Removing first lets the add succeed when kaiterm already exists, and replaces a stale token.
    val remove = step(if (cli == "claude") claudeRemoveArgs() else codexRemoveArgs())
    if (remove.notFound) return fail("$cli was not found on this machine")
    val add = step(if (cli == "claude") claudeAddArgs(url, token) else codexAddArgs(url))
    if (add.notFound) return fail("$cli was not found on this machine")
    if (add.exitCode != 0) return fail(add.exitCode?.let { "Failed with exit code $it" } ?: "Failed: timed out")
    if (cli == "codex") {
        transcript.appendLine("$ append http_headers to $codexConfig")
        // Remove then add leaves the kaiterm table last in config.toml, so the appended key lands in it.
        try {
            appendCodexHeader(codexConfig, token)
        } catch (e: java.io.IOException) {
            return fail("Failed: ${e.message}")
        }
    }
    return McpSetupResult(maskToken(transcript.toString(), token), "Added")
}
