package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.StartupActionSpec
import dev.kaiterm.shared.actions.ActionCommand
import dev.kaiterm.shared.actions.ActionCommandMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ActionRunnerTest {
    private fun runner(vararg commands: ActionCommand, stagger: Long = 0, written: MutableList<String>): ActionRunner =
        ActionRunner(listOf(StartupActionSpec("Action", "remote", commands.toList(), false)), emptyList(), emptyList(), emptyList(), emptyMap(), { written += it }, stagger)

    @Test
    fun startsOnBareAndAlternativePromptCharacters() {
        for (prompt in listOf("user@host:~$ ", "$ ", "# ", "host% ", "% ", "PS C:\\>", "> ")) {
            val written = mutableListOf<String>()
            runner(ActionCommand("uptime", ActionCommandMode.Text), written = written).filter("Last login: today\r\n$prompt")
            assertTrue(written.singleOrNull()?.contains("; uptime; __kaiterm_rc=") == true, "prompt \"$prompt\" should start the actions, wrote $written")
        }
    }

    @Test
    fun aBannerLineEndingInUserIsNotTreatedAsALoginPrompt() {
        val written = mutableListOf<String>()
        val runner = ActionRunner(listOf(StartupActionSpec("Action", "remote", listOf(ActionCommand("uptime", ActionCommandMode.Text)), false)), emptyList(), listOf("alice"), emptyList(), emptyMap(), { written += it }, 0)
        runner.filter("Welcome user:\r\nLast login: today\r\n")
        assertTrue(written.isEmpty(), "a banner line must not receive the saved username, wrote $written")
    }

    @Test
    fun passwordStepWaitsForThePasswordPrompt() {
        val written = mutableListOf<String>()
        val runner = runner(ActionCommand("sudo -i", ActionCommandMode.Text), ActionCommand("s3cret", ActionCommandMode.Password), written = written)
        runner.filter("user@host:~$ ")
        assertEquals(1, written.size)
        // The sudo line echoes back with its newline, but no password prompt yet: the password must not be sent.
        runner.filter("sudo -i; __kaiterm_rc=\$?\r\n")
        assertEquals(1, written.size)
        runner.filter("[sudo] password for user: ")
        assertEquals("s3cret\r", written.last())
        assertEquals(2, written.size)
    }

    @Test
    fun passwordStepFailsWhenNoPasswordPromptAppears() {
        val written = mutableListOf<String>()
        val finished = java.util.concurrent.atomic.AtomicReference<Pair<Int, String>?>(null)
        val runner = ActionRunner(
            listOf(StartupActionSpec("Action", "remote", listOf(ActionCommand("read -s v", ActionCommandMode.Text), ActionCommand("s3cret", ActionCommandMode.Password)), false)),
            emptyList(), emptyList(), emptyList(), emptyMap(), { synchronized(written) { written += it } }, 0, 150
        )
        runner.onActionsFinished = { code, reason -> finished.set(code to reason) }
        runner.filter("host$ ")
        runner.filter("read -s v; __kaiterm_rc=\$?\r\n")
        Thread.sleep(500)
        assertEquals(1, synchronized(written) { written.size })
        assertEquals(1 to "Password input was not sent because no password or passphrase prompt is waiting.", finished.get())
    }

    @Test
    fun staggerDelaysTheNextCommandButNotTheFirst() {
        val written = mutableListOf<String>()
        val runner = runner(ActionCommand("first", ActionCommandMode.Password), ActionCommand("second", ActionCommandMode.Password), stagger = 150, written = written)
        runner.filter("host$ ")
        assertEquals(listOf("first\r"), written.toList())
        runner.filter("password: ")
        assertEquals(1, written.size)
        Thread.sleep(400)
        synchronized(written) { assertEquals(listOf("first\r", "second\r"), written.toList()) }
    }

    @Test
    fun carriesOnInsideAShellThatOutlivesItsCommand() {
        val written = mutableListOf<String>()
        val runner = runner(
            ActionCommand("su - ; exit", ActionCommandMode.Text), ActionCommand("s3cret", ActionCommandMode.Password),
            ActionCommand("date", ActionCommandMode.Text), written = written
        )
        runner.filter("user@host:~$ ")
        runner.filter("su - ; exit; __kaiterm_rc=\$?\r\n")
        runner.filter("Password: ")
        assertEquals("s3cret\r", written.last())
        // su never returns to the first line while the root shell is open, so its status never arrives; the root prompt does.
        runner.filter("\r\nroot@host:~# ")
        assertTrue(written.last().contains("; date; __kaiterm_rc="), "the next command should run in the root shell, wrote $written")
    }

    @Test
    fun carriesOnThroughConsecutiveNestedShellActions() {
        val written = mutableListOf<String>()
        val runner = ActionRunner(
            listOf(
                StartupActionSpec("Root", "remote", listOf(ActionCommand("sudo bash", ActionCommandMode.Text), ActionCommand("sudo-secret", ActionCommandMode.Password))),
                StartupActionSpec("Docker", "remote", listOf(ActionCommand("docker exec -it container bash; exit $?", ActionCommandMode.Text))),
                StartupActionSpec("Kerberos", "remote", listOf(ActionCommand("kinit", ActionCommandMode.Text), ActionCommand("kerberos-secret", ActionCommandMode.Password)))
            ),
            emptyList(), emptyList(), emptyList(), emptyMap(), { written += it }
        )
        runner.filter("user@host:~$ ")
        runner.filter("sudo bash\r\n")
        runner.filter("[sudo] password for user: ")
        runner.filter("\r\nroot@host:~# ")
        assertTrue(written.last().contains("; docker exec -it container bash; exit $?; __kaiterm_rc="))
        runner.filter("docker exec -it container bash; exit $?\r\n")
        runner.filter("[root@container /]# ")
        assertTrue(written.last().contains("; kinit; __kaiterm_rc="))
        runner.filter("kinit\r\n")
        runner.filter("Password for user@REALM: ")
        assertEquals("kerberos-secret\r", written.last())
    }

    @Test
    fun aSuppressedCommandAfterANestedShellLeavesASinglePrompt() {
        val written = mutableListOf<String>()
        val runner = ActionRunner(
            listOf(
                StartupActionSpec("Root", "remote", listOf(ActionCommand("su - ; exit", ActionCommandMode.Text), ActionCommand("s3cret", ActionCommandMode.Password))),
                StartupActionSpec("Setup", "remote", listOf(ActionCommand("setup", ActionCommandMode.Hidden)), suppressOutput = true)
            ),
            emptyList(), emptyList(), emptyList(), emptyMap(), { written += it }
        )
        val shown = StringBuilder()
        shown.append(runner.filter("user@host:~$ "))
        shown.append(runner.filter("su - ; exit; __kaiterm_rc=\$?\r\n"))
        shown.append(runner.filter("Password: "))
        shown.append(runner.filter("\r\nroot@host:~# "))
        val setup = written.last()
        val id = Regex("KaiTermStatus=([0-9a-f]+):").find(setup)!!.groupValues[1]
        shown.append(runner.filter("$setup\n\u001B]1337;KaiTermStatus=$id:0\u0007root@host:~# "))
        assertTrue(shown.endsWith("Password: \r\nroot@host:~# \r\u001B[2Kroot@host:~# "), "the second prompt should replace the first, got: $shown")
    }

    @Test
    fun aHiddenCommandShowsItsActionNameInPlaceOfItsEcho() {
        val written = mutableListOf<String>()
        val runner = runner(ActionCommand("echo hi", ActionCommandMode.Hidden), written = written)
        val shown = StringBuilder()
        shown.append(runner.filter("host$ "))
        val wrapper = written.last().trimEnd('\r')
        val id = Regex("KaiTermStatus=([0-9a-f]+):").find(wrapper)!!.groupValues[1]
        shown.append(runner.filter("host$ $wrapper\r\nhi\r\n\u001B]1337;KaiTermStatus=$id:0\u0007host$ ".substringAfter("host$ ")))
        assertEquals("host$ Executing Action\r\nhi\r\nhost$ ", shown.toString())
    }

    @Test
    fun whatReachesTheScreenDoesNotDependOnHowTheOutputIsChunked() {
        val prompt = "\u001B[?2004h\u001B]0;root@h: ~\u0007\u001B[01;32mroot@h\u001B[00m:~$ "
        fun session(split: (String) -> List<String>): String {
            val written = mutableListOf<String>()
            val runner = ActionRunner(
                listOf(StartupActionSpec("Setup", "remote", listOf(ActionCommand("setup", ActionCommandMode.Hidden)), suppressOutput = true)),
                emptyList(), emptyList(), emptyList(), emptyMap(), { written += it }
            )
            val shown = StringBuilder()
            split("Welcome\r\n$prompt").forEach { shown.append(runner.filter(it)) }
            val wrapper = written.last().trimEnd('\r')
            val id = Regex("KaiTermStatus=([0-9a-f]+):").find(wrapper)!!.groupValues[1]
            split("$wrapper\r\n\u001B[?2004l\r\u001B]1337;KaiTermStatus=$id:0\u0007$prompt").forEach { shown.append(runner.filter(it)) }
            return shown.toString()
        }
        val whole = session { listOf(it) }
        assertEquals("Welcome\r\n$prompt\r\u001B[2K$prompt", whole)
        // A prompt is recognised at its "$", so a read ending there can lose the trailing space of the line that is erased next.
        fun String.withoutSpaceBeforeErase() = replace(" \r\u001B[2K", "\r\u001B[2K")
        for (size in listOf(1, 2, 3, 5, 8)) assertEquals(whole.withoutSpaceBeforeErase(), session { it.chunked(size) }.withoutSpaceBeforeErase(), "chunks of $size")
    }
}
