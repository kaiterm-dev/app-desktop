package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.NativeSshClient
import dev.kaiterm.shared.ssh.SshForward
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SshForwardTest {
    /** Every channel echoes what is written to it, tagged with its own id so connections cannot be mixed up. */
    private class EchoClient : NativeSshClient() {
        private val queues = ConcurrentHashMap<Long, LinkedBlockingQueue<ByteArray>>()
        val closed: MutableSet<Long> = ConcurrentHashMap.newKeySet()
        val opened = AtomicLong(0)
        private val next = AtomicLong(100)

        override fun openDirectChannel(sessionPtr: Long, host: String, port: Int): Long {
            opened.incrementAndGet()
            return next.incrementAndGet().also { queues[it] = LinkedBlockingQueue() }
        }
        override fun writeChannel(channelPtr: Long, buffer: ByteArray): Int {
            queues.getValue(channelPtr).put("ch$channelPtr:".toByteArray() + buffer)
            return buffer.size
        }
        override fun readChannel(channelPtr: Long, buffer: ByteArray): Int {
            val chunk = queues[channelPtr]?.poll() ?: return 0
            chunk.copyInto(buffer)
            return chunk.size
        }
        override fun closeChannel(channelPtr: Long) { closed += channelPtr }
    }

    private fun exchange(port: Int, message: String): String =
        Socket(InetAddress.getByName("127.0.0.1"), port).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write(message.toByteArray())
            val buffer = ByteArray(64)
            String(buffer, 0, socket.getInputStream().read(buffer))
        }

    @Test
    fun servesSeveralConnectionsEachOnItsOwnChannelAndClosesThemAll() {
        val client = EchoClient()
        val first = client.openDirectChannel(0, "db", 3306)
        val forward = SshForward(client, first) { client.openDirectChannel(0, "db", 3306) }
        val a = exchange(forward.port, "one")
        val b = exchange(forward.port, "two")
        val c = exchange(forward.port, "three")
        assertEquals("ch$first:one", a, "the first connection reuses the channel opened up front")
        assertTrue(b.startsWith("ch") && b.endsWith(":two") && b != "ch$first:two", b)
        assertTrue(c.endsWith(":three"), c)
        assertEquals(3, client.opened.get(), "one channel per connection")
        runBlocking { forward.close() }
        assertEquals(3, client.closed.size, "every channel is closed with the forward: ${client.closed}")
    }

    @Test
    fun connectionsMayOverlap() {
        val client = EchoClient()
        val forward = SshForward(client, client.openDirectChannel(0, "db", 3306)) { client.openDirectChannel(0, "db", 3306) }
        Socket(InetAddress.getByName("127.0.0.1"), forward.port).use { slow ->
            slow.soTimeout = 5000
            // While one connection stays open, another is served on a different channel.
            assertTrue(exchange(forward.port, "x").endsWith(":x"))
            slow.getOutputStream().write("late".toByteArray())
            val buffer = ByteArray(64)
            assertTrue(String(buffer, 0, slow.getInputStream().read(buffer)).endsWith(":late"))
        }
        runBlocking { forward.close() }
    }
}
