package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.NativeSshClient
import dev.kaiterm.shared.ssh.RemoteSshTunnel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class SshRemoteTunnelTest {
    @Test
    fun closesTheRemoteListener() = runBlocking {
        val client = FakeClient()
        RemoteSshTunnel(client, 1, "127.0.0.1" to 1).close()
        assertEquals(1, client.closedListeners)
    }

    private class FakeClient : NativeSshClient() {
        var closedListeners = 0

        override fun acceptRemoteChannel(listenerPtr: Long): Long = 0

        override fun closeRemoteListener(listenerPtr: Long) {
            closedListeners++
        }
    }
}
