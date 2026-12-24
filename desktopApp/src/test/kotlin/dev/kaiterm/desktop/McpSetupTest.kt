package dev.kaiterm.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpSetupTest {
    private val header = """http_headers = { Authorization = "Bearer t0k" }"""

    private fun appended(initial: String?): String {
        val file = File.createTempFile("config", ".toml")
        try {
            if (initial == null) file.delete() else file.writeText(initial)
            appendCodexHeader(file, "t0k")
            return file.readText()
        } finally {
            file.delete()
        }
    }

    @Test
    fun headerIsWrittenToMissingOrEmptyFile() {
        assertEquals("$header\n", appended(null))
        assertEquals("$header\n", appended(""))
    }

    @Test
    fun headerGoesOnItsOwnLine() {
        assertEquals("[mcp_servers.kaiterm]\nurl = \"u\"\n$header\n", appended("[mcp_servers.kaiterm]\nurl = \"u\"\n"))
        assertEquals("[mcp_servers.kaiterm]\nurl = \"u\"\n$header\n", appended("[mcp_servers.kaiterm]\nurl = \"u\""))
    }

    @Test
    fun existingTablesAreKept() {
        val before = "model = \"x\"\n[mcp_servers.other]\nurl = \"o\"\n[mcp_servers.kaiterm]\nurl = \"u\"\n"
        assertEquals("$before$header\n", appended(before))
    }

    @Test
    fun tokenIsMaskedInTranscript() {
        val shown = displayCommand(claudeAddArgs("http://127.0.0.1:1/mcp", "t0k"))
        assertTrue("t0k" in shown)
        val masked = maskToken(shown, "t0k")
        assertFalse("t0k" in masked)
        assertTrue("Authorization: Bearer $MCP_TOKEN_MASK" in masked)
    }

    @Test
    fun commandLines() {
        assertEquals(
            listOf("claude", "mcp", "add", "--scope", "user", "--transport", "http", "kaiterm", "http://h/mcp", "--header", "Authorization: Bearer t0k"),
            claudeAddArgs("http://h/mcp", "t0k")
        )
        assertEquals(listOf("claude", "mcp", "remove", "kaiterm"), claudeRemoveArgs())
        assertEquals(listOf("codex", "mcp", "add", "kaiterm", "--url", "http://h/mcp"), codexAddArgs("http://h/mcp"))
        assertEquals(listOf("codex", "mcp", "remove", "kaiterm"), codexRemoveArgs())
    }

    @Test
    fun shellCommandRunsThroughLoginShellWithQuoting() {
        if (System.getProperty("os.name").startsWith("Windows")) return
        assertEquals(
            listOf("/bin/zsh", "-l", "-c", "'claude' 'mcp' 'add' 'Authorization: Bearer a'\\''b'"),
            shellCommand(listOf("claude", "mcp", "add", "Authorization: Bearer a'b"), "/bin/zsh")
        )
    }

    @Test
    fun anUnknownClientIsRejectedInsteadOfRunningCodex() {
        assertFailsWith<IllegalArgumentException> { runMcpSetup("Claude Code", "http://127.0.0.1:47600/mcp", "token") }
    }
}
