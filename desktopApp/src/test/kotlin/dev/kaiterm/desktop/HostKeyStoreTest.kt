package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.HostKeyChecking
import dev.kaiterm.shared.ssh.HostKeyDecision
import dev.kaiterm.shared.ssh.HostKeyPrompt
import dev.kaiterm.shared.ssh.decideHostKey
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HostKeyStoreTest {
    private class Recorder(var answer: Boolean) : HostKeyPrompt {
        val asked = mutableListOf<String>()
        override suspend fun trustNew(host: String, port: Int, fingerprint: String): Boolean { asked += "new $host:$port $fingerprint"; return answer }
        override suspend fun trustChanged(host: String, port: Int, saved: String, presented: String): Boolean { asked += "changed $host:$port $saved -> $presented"; return answer }
    }

    private val file = Files.createTempDirectory("kt-hostkeys").resolve("known_hosts.json")

    @Test
    fun asksOnFirstUseThenRemembersAcrossRestarts() {
        val prompt = Recorder(true)
        assertTrue(runBlocking { HostKeyStore(file, prompt).verify("db.example.com", 22, "SHA256:aaa") })
        assertEquals(1, prompt.asked.size)
        val restarted = Recorder(false)
        assertTrue(runBlocking { HostKeyStore(file, restarted).verify("db.example.com", 22, "SHA256:aaa") }, "a saved identical key connects silently")
        assertTrue(restarted.asked.isEmpty())
    }

    @Test
    fun aDeclinedKeyIsNotSavedAndIsAskedAgain() {
        val prompt = Recorder(false)
        val store = HostKeyStore(file, prompt)
        assertFalse(runBlocking { store.verify("h", 22, "SHA256:aaa") })
        assertFalse(runBlocking { store.verify("h", 22, "SHA256:aaa") })
        assertEquals(2, prompt.asked.size)
    }

    @Test
    fun aChangedKeyIsRefusedUnlessTheUserReplacesIt() {
        val prompt = Recorder(true)
        val store = HostKeyStore(file, prompt)
        runBlocking { store.verify("h", 22, "SHA256:old") }
        prompt.answer = false
        assertFalse(runBlocking { store.verify("h", 22, "SHA256:new") })
        assertTrue(prompt.asked.last().startsWith("changed h:22 SHA256:old -> SHA256:new"))
        assertTrue(runBlocking { store.verify("h", 22, "SHA256:old") }, "the saved key survives a refused change")
        prompt.answer = true
        assertTrue(runBlocking { store.verify("h", 22, "SHA256:new") })
        assertTrue(runBlocking { HostKeyStore(file, Recorder(false)).verify("h", 22, "SHA256:new") }, "the replacement is saved")
    }

    @Test
    fun keysArePerHostAndPort() {
        val prompt = Recorder(true)
        val store = HostKeyStore(file, prompt)
        runBlocking { store.verify("h", 22, "SHA256:a") }
        runBlocking { store.verify("h", 2222, "SHA256:b") }
        runBlocking { store.verify("other", 22, "SHA256:c") }
        assertEquals(3, prompt.asked.size)
        assertTrue(prompt.asked.all { it.startsWith("new ") })
    }

    @Test
    fun offAcceptsAnythingAndSavesNothing() {
        val prompt = Recorder(false)
        val store = HostKeyStore(file, prompt)
        assertTrue(runBlocking { store.verify("h", 22, "SHA256:a", "off") })
        assertTrue(runBlocking { store.verify("h", 22, "SHA256:b", "off") })
        assertTrue(prompt.asked.isEmpty())
        assertFalse(runBlocking { store.verify("h", 22, "SHA256:a") }, "nothing was remembered, so ask mode prompts (and is declined)")
    }

    @Test
    fun acceptNewTrustsUnknownHostsSilentlyButRefusesChangedKeys() {
        val prompt = Recorder(true)
        val store = HostKeyStore(file, prompt)
        assertTrue(runBlocking { store.verify("h", 22, "SHA256:a", "accept-new") })
        assertFalse(runBlocking { store.verify("h", 22, "SHA256:b", "accept-new") })
        assertTrue(prompt.asked.isEmpty())
        assertTrue(runBlocking { HostKeyStore(file, Recorder(false)).verify("h", 22, "SHA256:a") }, "the accepted key was saved")
    }

    @Test
    fun strictRefusesUnknownHostsWithoutAskingAndHostNamesIgnoreCase() {
        val prompt = Recorder(true)
        val store = HostKeyStore(file, prompt)
        assertFalse(runBlocking { store.verify("Host.Example.com", 22, "SHA256:a", "strict") })
        assertTrue(prompt.asked.isEmpty())
        assertTrue(runBlocking { store.verify("Host.Example.com", 22, "SHA256:a") })
        assertTrue(runBlocking { store.verify("host.example.com", 22, "SHA256:a", "strict") }, "the same host in another case is the same host")
        assertFalse(runBlocking { store.verify("host.example.com", 22, "SHA256:b", "strict") }, "strict also refuses a changed key")
    }

    @Test
    fun aKnownHostsEntryDoesNotOverrideADifferentSavedKey() {
        assertEquals(HostKeyDecision.Ask, decideHostKey("SHA256:old", "SHA256:new", HostKeyChecking.Ask, trustedElsewhere = true))
        assertEquals(HostKeyDecision.Refuse, decideHostKey("SHA256:old", "SHA256:new", HostKeyChecking.Strict, trustedElsewhere = true))
    }
}
