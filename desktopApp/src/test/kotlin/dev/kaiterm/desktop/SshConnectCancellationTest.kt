package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.ConnectionParams
import dev.kaiterm.shared.ssh.NativeSshBackend
import dev.kaiterm.shared.ssh.NativeSshClient
import dev.kaiterm.shared.ssh.ProxyHostKeyCheck
import dev.kaiterm.shared.ssh.SshAuthentication
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

class SshConnectCancellationTest {
    /** A server that accepts everything, so the connection is always established. */
    private class AcceptingClient : NativeSshClient() {
        val freed = CopyOnWriteArrayList<Long>()
        override fun createSession() = 7L
        override fun connect(
            sessionPtr: Long, host: String, port: Int, user: String, timeoutSeconds: Int, compression: Boolean,
            forceSelectedAuthentication: Boolean, publicKeyAuthentication: Boolean, optionNames: Array<String>, optionValues: Array<String>,
            proxyHost: String, proxyPort: Int, proxyUser: String, proxyPassword: String?, proxyPrivateKey: String?, proxyPassphrase: String?,
            proxyAgentAuthentication: Boolean, proxyTimeoutSeconds: Int, proxyCompression: Boolean, proxyForceSelectedAuthentication: Boolean,
            proxyOptionNames: Array<String>, proxyOptionValues: Array<String>, proxyHostKeyCheck: ProxyHostKeyCheck?
        ) = 0
        override fun getFingerprint(sessionPtr: Long): String? = "SHA256:test"
        override fun authenticatePassword(sessionPtr: Long, user: String, pass: String) = 0
        override fun freeSession(sessionPtr: Long) { freed += sessionPtr }
    }

    @Test
    fun aConnectionEstablishedAfterItsCallerWasCancelledIsClosed() = runBlocking {
        val client = AcceptingClient()
        val params = ConnectionParams(host = "127.0.0.1", username = "user", authentication = SshAuthentication.Password("secret"))
        lateinit var caller: Job
        caller = launch {
            NativeSshBackend(client).connect(params, null) { _, _ ->
                // The tab is closed while the connection is still being set up.
                caller.cancel()
                true
            }
        }
        caller.join()
        assertEquals(listOf(7L), client.freed.toList(), "nobody received the connection, so it must have been closed")
    }
}
