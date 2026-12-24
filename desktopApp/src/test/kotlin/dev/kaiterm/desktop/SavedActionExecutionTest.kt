package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.StartupActionSpec
import com.jediterm.terminal.ArrayTerminalDataStream
import com.jediterm.terminal.emulator.JediEmulator
import com.jediterm.terminal.ui.JediTermWidget
import com.jediterm.terminal.ui.settings.DefaultSettingsProvider
import com.pty4j.PtyProcessBuilder
import dev.kaiterm.shared.actions.ActionCommand
import dev.kaiterm.shared.actions.ActionCommandMode
import java.nio.file.Files
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SavedActionExecutionTest {
    @Test
    fun manualPasswordActionRunsWithoutDetectedPrompt() {
        val writes = mutableListOf<String>()
        val runner = ActionRunner(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), writes::add)
        runner.filter("test$ ")
        runner.filter("sudo is waiting")

        runner.enqueueAction(DesktopAction(
            "password", "Password", "", "terminal", listOf("secret"),
            entries = listOf(ActionCommand("secret", ActionCommandMode.Password))
        ))

        assertEquals(listOf("secret\r"), writes)
    }

    @Test
    fun localSidebarPasswordActionResolvesNamedSecret() {
        val document = buildJsonObject {
            putJsonObject("config") {
                putJsonArray("encrypted_entities") {
                    add(buildJsonObject { put("slug", "server-pass"); put("type", "password"); put("password", "resolved-secret") })
                }
                putJsonArray("ssh_actions") {
                    add(buildJsonObject {
                        put("uuid", "password"); put("name", "Password"); put("show_in_sidebar", true)
                        putJsonArray("commands") {
                            add(buildJsonObject { put("command", "{password server-pass}"); put("mode", "password") })
                        }
                    })
                }
            }
        }

        val action = document.sidebarActions().single()
        assertEquals(listOf(ActionCommand("resolved-secret", ActionCommandMode.Password)), action.entries)
        assertEquals(listOf("resolved-secret"), action.command)
        withShell(listOf(StartupActionSpec("Init", "remote", listOf(ActionCommand("true"))))) { shell ->
            assertEquals(0, shell.result())
            shell.connector.send("read -r pp; [ \"x\$pp\" = xresolved-secret ] && touch accepted\r")
            shell.waitForOutput("touch accepted")
            shell.connector.enqueueAction(action)
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("accepted")))
            assertFalse(shell.output.contains("{password server-pass}"))
        }
    }

    @Test
    fun passwordInputIsQueuedWithoutItsOwnMarker() {
        val writes = mutableListOf<String>()
        val runner = ActionRunner(
            listOf(StartupActionSpec("Password", "remote", listOf(
                ActionCommand("read -s value"), ActionCommand("secret", ActionCommandMode.Password)
            ))), emptyList(), emptyList(), emptyList(), emptyMap(), writes::add
        )
        runner.filter("test$ ")
        val markedCommand = writes.single()
        assertTrue(markedCommand.startsWith(" "))
        runner.filter("$markedCommand\r\nPassword: ")
        assertEquals("secret\r", writes.last())
        assertFalse(writes.last().contains("KaiTermStatus="))
        assertFalse(writes.last().startsWith(" "))
        val marker = Regex("KaiTermStatus=([0-9a-f]+):").find(markedCommand)!!.groupValues[1]
        runner.filter("\u001B]1337;KaiTermStatus=$marker:0\u0007")
        assertEquals("root# ", runner.filter("root# "))
    }

    @Test
    fun markedCommandsAreHiddenFromShellHistory() {
        val writes = mutableListOf<String>()
        val runner = ActionRunner(
            listOf(StartupActionSpec("Startup", "remote", listOf(ActionCommand("echo secret-ish")))),
            emptyList(), emptyList(), emptyList(), emptyMap(), writes::add
        )
        runner.filter("test$ ")
        val line = writes.single()
        assertTrue(line.startsWith(" "))
        assertTrue(line.contains("; echo secret-ish; __kaiterm_rc="))
    }

    @Test
    fun markedCommandsAreLeftAloneWhenHistoryHidingIsOff() {
        dev.kaiterm.shared.actions.HistoryHiding.enabled = false
        try {
            val writes = mutableListOf<String>()
            val runner = ActionRunner(
                listOf(StartupActionSpec("Startup", "remote", listOf(ActionCommand("echo hi")))),
                emptyList(), emptyList(), emptyList(), emptyMap(), writes::add
            )
            runner.filter("test$ ")
            assertTrue(writes.single().startsWith("echo hi; __kaiterm_rc="))
        } finally {
            dev.kaiterm.shared.actions.HistoryHiding.enabled = true
        }
    }

    @Test
    fun manualActionWaitsForRunningMarkerAndStopsOnFailure() {
        val writes = mutableListOf<String>()
        var result: Int? = null
        val runner = ActionRunner(
            listOf(StartupActionSpec("Startup", "remote", listOf(ActionCommand("sleep 1")))),
            emptyList(), emptyList(), emptyList(), emptyMap(), writes::add
        ).also { it.onActionsFinished = { code, _ -> result = code } }

        runner.filter("test$ ")
        val startup = writes.single()
        runner.enqueueAction(DesktopAction("manual", "Manual", "", "terminal", listOf("false", "touch should-not-run")))
        runner.filter("$startup\r\n")
        assertEquals(1, writes.size)

        runner.filter(statusResponse(startup, 0))
        val manual = writes.last()
        assertEquals(2, writes.size)
        assertTrue(manual.startsWith(" "))
        runner.filter("$manual\r\n")
        runner.filter(statusResponse(manual, 1))

        assertEquals(1, result)
        assertEquals(2, writes.size)
    }

    @Test
    fun failedStartupCommandStopsRemainingStepsAndLaterActions() {
        withShell(listOf(
            StartupActionSpec("Fail", "remote", listOf(ActionCommand("false"), ActionCommand("touch should-not-run"))),
            StartupActionSpec("Later", "remote", listOf(ActionCommand("touch later-action")))
        )) { shell ->
            assertEquals(1, shell.result())
            assertFalse(Files.exists(shell.directory.resolve("should-not-run")))
            assertFalse(Files.exists(shell.directory.resolve("later-action")))
            shell.connector.enqueueAction(DesktopAction("manual", "Recovery", "", "terminal", listOf("touch recovery")))
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("recovery")))
        }
    }

    @Test
    fun successfulCommandsKeepTheirShellState() {
        withShell(listOf(StartupActionSpec("Success", "remote", listOf(
            ActionCommand("mkdir child"), ActionCommand("cd child"), ActionCommand("touch completed")
        )))) { shell ->
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("child/completed")))
        }
    }

    @Test
    fun passwordResponseWaitsForTheOriginalCommandsExitStatus() {
        withShell(listOf(StartupActionSpec("Password", "remote", listOf(
            ActionCommand("read -s -p 'Password: ' value; [ \"\$value\" = correct ]"),
            ActionCommand("incorrect", ActionCommandMode.Password), ActionCommand("touch should-not-run")
        )))) { shell ->
            assertEquals(1, shell.result())
            assertFalse(Files.exists(shell.directory.resolve("should-not-run")))
        }
    }

    @Test
    fun automatedPasswordModeHidesInputWithoutRequiringAPasswordPrompt() {
        withShell(listOf(StartupActionSpec("Password", "remote", listOf(
            ActionCommand("touch password-mode-ran", ActionCommandMode.Password),
            ActionCommand("touch after-password-mode")
        )))) { shell ->
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("password-mode-ran")))
            assertTrue(Files.exists(shell.directory.resolve("after-password-mode")))
            assertFalse(shell.output.contains("touch password-mode-ran"))
        }
    }

    @Test
    fun passwordOnlyActionSendsNoStatusMarker() {
        withShell(listOf(StartupActionSpec("Password", "remote", listOf(
            ActionCommand("touch password-only-ran", ActionCommandMode.Password)
        )))) { shell ->
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("password-only-ran")))
            assertFalse(shell.output.contains("KaiTermStatus="))
        }
    }

    @Test
    fun passwordInputDoesNotWaitForCommandStatusMarker() {
        withShell(listOf(StartupActionSpec("Password", "remote", listOf(
            ActionCommand("PROMPT_COMMAND='sleep 0.1'"),
            ActionCommand("read -s -p 'Password: ' value; [ \"\$value\" = correct ]"),
            ActionCommand("correct", ActionCommandMode.Password), ActionCommand("touch completed")
        )))) { shell ->
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("completed")))
        }
    }

    @Test
    fun passwordStartedShellRendersOnePromptWithoutAnExtraBlankLine() {
        val script = Files.createTempFile("kaiterm-password-shell", ".sh")
        Files.writeString(script, "read -s -p 'Password: ' value; printf '\\n'; [ \"\$value\" = correct ]")
        try {
            withShell(listOf(StartupActionSpec("Shell", "remote", listOf(
                ActionCommand("/bin/bash '$script'"), ActionCommand("correct", ActionCommandMode.Password)
            )))) { shell ->
                assertEquals(0, shell.result())
                val widget = JediTermWidget(240, 24, DefaultSettingsProvider())
                try {
                    val emulator = JediEmulator(ArrayTerminalDataStream(shell.output.toString().toCharArray()), widget.terminal)
                    while (emulator.hasNext()) emulator.next()
                    val screen = widget.terminalTextBuffer
                    assertEquals("test$ ", screen.getLine(widget.terminal.cursorY - 1).text)
                    assertEquals("Password: ", screen.getLine(widget.terminal.cursorY - 2).text)
                    assertFalse(shell.output.contains("printf '\\r\\033[2K"))
                    assertFalse(shell.output.contains("correct\r\n"))
                } finally {
                    widget.close()
                }
            }
        } finally {
            Files.deleteIfExists(script)
        }
    }

    @Test
    fun manualSidebarActionUsesStatusMarkerAndStopsOnExitCode() {
        withShell(listOf(StartupActionSpec("Init", "remote", listOf(ActionCommand("true"))))) { shell ->
            assertEquals(0, shell.result())
            shell.connector.enqueueAction(DesktopAction("manual", "Manual", "", "terminal", listOf("false", "touch manual-ran")))
            assertEquals(1, shell.result())
            assertFalse(Files.exists(shell.directory.resolve("manual-ran")))
        }
    }

    @Test
    fun manualLocalActionStopsOnExitCode() {
        withShell(listOf(StartupActionSpec("Init", "remote", listOf(ActionCommand("true"))))) { shell ->
            assertEquals(0, shell.result())
            shell.connector.enqueueAction(DesktopAction(
                "manual", "Manual", "", "terminal",
                listOf("false", "touch '${shell.directory}/manual-local-ran'"),
                execution = "local"
            ))
            assertFalse(Files.exists(shell.directory.resolve("manual-local-ran")))
        }
    }

    @Test
    fun manualPasswordModeCommandIsSentWithoutWaitingForAPasswordPrompt() {
        withShell(listOf(StartupActionSpec("Init", "remote", listOf(ActionCommand("true"))))) { shell ->
            assertEquals(0, shell.result())
            val beforeManualAction = shell.output.length
            shell.connector.enqueueAction(DesktopAction(
                "manual", "Manual", "", "terminal",
                command = listOf("touch manual-password-ran"),
                entries = listOf(ActionCommand("touch manual-password-ran", ActionCommandMode.Password))
            ))
            assertEquals(0, shell.result())
            assertTrue(Files.exists(shell.directory.resolve("manual-password-ran")))
            assertFalse(shell.output.substring(beforeManualAction).contains("touch manual-password-ran"))
        }
    }

    @Test
    fun manualMultiStepActionChecksTheCommandStatusAfterPasswordInput() {
        withShell(listOf(StartupActionSpec("Init", "remote", listOf(ActionCommand("true"))))) { shell ->
            assertEquals(0, shell.result())
            shell.connector.enqueueAction(DesktopAction(
                "manual", "Manual", "", "terminal",
                command = listOf(
                    "read -s -p 'Password: ' value; [ \"\$value\" = correct ]",
                    "wrong",
                    "touch manual-after-password"
                ),
                entries = listOf(
                    ActionCommand("read -s -p 'Password: ' value; [ \"\$value\" = correct ]"),
                    ActionCommand("wrong", ActionCommandMode.Password),
                    ActionCommand("touch manual-after-password")
                )
            ))
            assertEquals(1, shell.result())
            assertFalse(Files.exists(shell.directory.resolve("manual-after-password")))
        }
    }

    @Test
    fun localStartupFailureStopsBeforeRemoteCommands() {
        withShell(listOf(
            StartupActionSpec("Local", "local", listOf(ActionCommand("false"))),
            StartupActionSpec("Remote", "remote", listOf(ActionCommand("touch should-not-run")))
        )) { shell ->
            assertEquals(1, shell.result())
            assertFalse(Files.exists(shell.directory.resolve("should-not-run")))
        }
    }

    private fun withShell(actions: List<StartupActionSpec>, test: (Shell) -> Unit) {
        org.junit.Assume.assumeTrue(Files.isExecutable(java.nio.file.Path.of("/bin/bash")))
        Shell(actions).use(test)
    }

    private fun statusResponse(command: String, code: Int): String {
        val id = checkNotNull(Regex("KaiTermStatus=([0-9a-f]+):").find(command)).groupValues[1]
        return "\u001B]1337;KaiTermStatus=$id:$code\u0007test$ "
    }

    private class Shell(actions: List<StartupActionSpec>) : AutoCloseable {
        val directory = Files.createTempDirectory("kaiterm-action-test")
        private val command = listOf("/bin/bash", "--noprofile", "--norc", "-i")
        private val process = PtyProcessBuilder().setCommand(command.toTypedArray()).setDirectory(directory.toString())
            .setEnvironment(HashMap(System.getenv()).apply { put("PS1", "test$ "); put("PROMPT_COMMAND", ""); put("TERM", "xterm") }).start()
        val connector = Pty4jConnector(process, command, emptyList(), emptyList(), emptyList(), actions, mapOf("SHELL" to "/bin/bash"))
        val output = StringBuffer()
        private val completions = LinkedBlockingQueue<Int>()
        private val reader: Thread

        init {
            var pendingResult: Int? = null
            connector.onActionsFinished = { code, _ -> pendingResult = code }
            reader = thread(isDaemon = true) {
                val buffer = CharArray(4096)
                runCatching {
                    while (true) {
                        val count = connector.read(buffer, 0, buffer.size)
                        if (count < 0) break
                        output.append(buffer, 0, count)
                        pendingResult?.let { completions.add(it); pendingResult = null }
                    }
                }
            }
        }

        fun result(): Int = assertNotNull(completions.poll(10, TimeUnit.SECONDS), "Action did not finish")

        fun waitForOutput(text: String) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!output.contains(text) && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue(output.contains(text), "Terminal output did not contain: $text")
        }

        override fun close() {
            process.destroyForcibly()
            reader.join(2000)
            connector.close()
            directory.toFile().deleteRecursively()
        }
    }
}
