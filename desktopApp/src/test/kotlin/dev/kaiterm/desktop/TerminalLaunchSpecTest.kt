package dev.kaiterm.desktop

import dev.kaiterm.shared.actions.ActionCommand
import dev.kaiterm.shared.actions.ActionCommandMode
import dev.kaiterm.shared.actions.StartupActionSpec
import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalLaunchSpecTest {
    @Test
    fun localShellProgramAcceptsLeadingEnvironmentAssignmentsAndExplicitArguments() {
        val shell = parseLocalShellProgram("HISTCONTROL=ignoreboth bash -l")

        assertEquals("bash", shell.program)
        assertEquals(listOf("-l"), shell.arguments)
        assertEquals(mapOf("HISTCONTROL" to "ignoreboth"), shell.environment)
        assertEquals(listOf("bash", "-l"), localShellCommand("HISTCONTROL=ignoreboth bash -l"))
    }

    @Test
    fun localShellProgramDoesNotAddArguments() {
        assertEquals(listOf("bash"), localShellCommand("bash"))
    }

    @Test
    fun splitLaunchAddsAQuotedDirectoryChangeAfterExistingStartupActions() {
        val original = TerminalLaunchSpec(
            "Remote",
            listOf("sh"),
            protocol = "ssh",
            startupActions = listOf(StartupActionSpec("Set up shell", "remote", listOf(ActionCommand("source ~/.profile"))))
        )

        val split = original.duplicateForSplit("/tmp/it's here")

        assertEquals(listOf("Set up shell", "Open in current directory"), split.startupActions.map(StartupActionSpec::name))
        assertEquals("cd -- '/tmp/it'\"'\"'s here'", split.startupActions.last().commands.single().command)
        assertEquals(ActionCommandMode.Hidden, split.startupActions.last().commands.single().mode)
        assertEquals(true, split.startupActions.last().suppressOutput)
    }

    @Test
    fun nestedSplitKeepsOnlyItsLatestDirectoryChange() {
        val split = TerminalLaunchSpec("Remote", listOf("sh"), protocol = "ssh")
            .duplicateForSplit("/tmp")
            .duplicateForSplit("/var")

        assertEquals(listOf("Open in current directory"), split.startupActions.map(StartupActionSpec::name))
        assertEquals("cd -- '/var'", split.startupActions.single().commands.single().command)
    }

    @Test
    fun localShellSplitStartsInTheDirectoryInsteadOfRunningACommand() {
        val split = TerminalLaunchSpec("Local", listOf("sh")).duplicateForSplit("/tmp")

        assertEquals("/tmp", split.directory)
        assertEquals(emptyList(), split.startupActions)
    }
}
