package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.NativeSshClient
import dev.kaiterm.shared.ssh.SshTunnel
import kotlinx.coroutines.runBlocking
import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals

class SshTunnelTest {
    private class EchoClient : NativeSshClient() {
        private val queues = ConcurrentHashMap<Long, LinkedBlockingQueue<ByteArray>>()
        val targets = ConcurrentHashMap.newKeySet<String>()
        private val next = AtomicLong(100)
        fun open(host: String, port: Int): Long { targets += "$host:$port"; return next.incrementAndGet().also { queues[it] = LinkedBlockingQueue() } }
        override fun writeChannel(channelPtr: Long, buffer: ByteArray): Int { queues.getValue(channelPtr).put(buffer); return buffer.size }
        override fun readChannel(channelPtr: Long, buffer: ByteArray): Int {
            val chunk = queues[channelPtr]?.poll() ?: return 0
            chunk.copyInto(buffer)
            return chunk.size
        }
        override fun closeChannel(channelPtr: Long) {}
    }

    @Test
    fun localTunnelCarriesConnectionsToItsTarget() {
        val client = EchoClient()
        val tunnel = SshTunnel(client, "127.0.0.1", 0, "db" to 3306) { host, port -> client.open(host, port) }
        Socket(InetAddress.getByName("127.0.0.1"), tunnel.port).use {
            it.soTimeout = 5000
            it.getOutputStream().write("hi".toByteArray())
            assertEquals("hi", String(ByteArray(2).also { buffer -> DataInputStream(it.getInputStream()).readFully(buffer) }))
        }
        assertEquals(setOf("db:3306"), client.targets)
        runBlocking { tunnel.close() }
    }

    @Test
    fun socksTunnelOpensTheDestinationTheClientNames() {
        val client = EchoClient()
        val tunnel = SshTunnel(client, "127.0.0.1", 0, null) { host, port -> client.open(host, port) }
        Socket(InetAddress.getByName("127.0.0.1"), tunnel.port).use {
            it.soTimeout = 5000
            val out = it.getOutputStream()
            val input = DataInputStream(it.getInputStream())
            out.write(byteArrayOf(5, 1, 0))
            assertEquals(listOf<Byte>(5, 0), ByteArray(2).also(input::readFully).toList())
            val name = "example.test".toByteArray()
            out.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf(0x01, 0xBB.toByte()))
            val reply = ByteArray(10).also(input::readFully)
            assertEquals(0, reply[1].toInt(), "succeeded")
            out.write("ok".toByteArray())
            assertEquals("ok", String(ByteArray(2).also(input::readFully)))
        }
        assertEquals(setOf("example.test:443"), client.targets)
        runBlocking { tunnel.close() }
    }
}
