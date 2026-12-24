package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.FileTransferParams
import dev.kaiterm.shared.ssh.FileTransferProtocol
import dev.kaiterm.shared.ssh.FtpProtocolSettings
import dev.kaiterm.shared.ssh.NativeFileTransferBackend
import kotlinx.coroutines.runBlocking
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A tiny single-client FTP server: just enough of RFC 959 and RFC 4217 for the client's commands. */
private class FakeFtpServer(private val tlsContext: SSLContext?) : AutoCloseable {
    private val listener = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val port = listener.localPort
    val commands = CopyOnWriteArrayList<String>()
    private var protectedData = false

    init {
        Thread {
            runCatching {
                var control: Socket = listener.accept()
                var reader = BufferedReader(InputStreamReader(control.getInputStream()))
                var writer = control.getOutputStream().bufferedWriter()
                fun reply(text: String) { writer.write(text + "\r\n"); writer.flush() }
                reply("220 fake ftp")
                var passive: ServerSocket? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    commands += line
                    val verb = line.substringBefore(' ').uppercase()
                    when (verb) {
                        "AUTH" -> if (tlsContext == null) reply("502 not supported") else {
                            reply("234 go ahead")
                            val secure = tlsContext.socketFactory.createSocket(control, null, control.port, true) as SSLSocket
                            secure.useClientMode = false
                            secure.startHandshake()
                            control = secure
                            reader = BufferedReader(InputStreamReader(secure.getInputStream()))
                            writer = secure.getOutputStream().bufferedWriter()
                        }
                        "USER" -> reply("331 password please")
                        "PASS" -> reply("230 welcome")
                        "PBSZ" -> reply("200 ok")
                        "PROT" -> { protectedData = line.endsWith("P"); reply("200 ok") }
                        "TYPE" -> reply("200 binary")
                        "PWD" -> reply("257 \"/home/u\" is the current directory")
                        "RNFR" -> reply("350 ready")
                        "RNTO", "SITE", "MKD", "DELE", "RMD" -> reply("250 done")
                        "PASV" -> {
                            passive?.close()
                            passive = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                            val p = passive.localPort
                            reply("227 Entering Passive Mode (127,0,0,1,${p / 256},${p % 256})")
                        }
                        "LIST", "RETR" -> {
                            reply("150 opening data connection")
                            var data: Socket = passive!!.accept()
                            if (protectedData) {
                                val secure = tlsContext!!.socketFactory.createSocket(data, null, data.port, true) as SSLSocket
                                secure.useClientMode = false
                                secure.startHandshake()
                                data = secure
                            }
                            val body = if (verb == "LIST") "drwxr-xr-x 2 u g 4096 Jan 01 12:00 docs\r\n-rw-r--r-- 1 u g 5 Jan 01 12:00 readme.txt\r\n" else "hello"
                            data.getOutputStream().write(body.toByteArray())
                            data.getOutputStream().flush()
                            data.close()
                            reply("226 transfer complete")
                        }
                        "QUIT" -> { reply("221 bye"); break }
                        else -> reply("500 unknown")
                    }
                }
                control.close()
            }
        }.apply { isDaemon = true }.start()
    }

    override fun close() { runCatching { listener.close() } }

    companion object {
        /** A self-signed certificate made with the JDK's own keytool. */
        fun selfSignedContext(): SSLContext {
            val store = Files.createTempFile("kt-ftps", ".p12")
            Files.delete(store)
            val keytool = java.io.File(System.getProperty("java.home"), "bin/keytool").path
            val process = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "s", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", "changeit", "-keypass", "changeit"
            ).redirectErrorStream(true).start()
            check(process.waitFor() == 0) { process.inputStream.readBytes().decodeToString() }
            val keys = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(store).use { load(it, "changeit".toCharArray()) } }
            val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "changeit".toCharArray()) }
            return SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }
        }
    }
}

class FtpSessionTest {
    private fun params(port: Int, tls: String) = FileTransferParams(
        protocol = FileTransferProtocol.FTP, host = "127.0.0.1", port = port, username = "u", password = "p",
        ftpSettings = FtpProtocolSettings(passive = true, tls = tls)
    )

    private fun connect(server: FakeFtpServer, tls: String, onHostKey: suspend (String, String) -> Boolean = { _, _ -> true }) =
        runBlocking { NativeFileTransferBackend().connect(params(server.port, tls), onHostKey = onHostKey) }

    @Test
    fun encryptsControlAndDataWhenTheServerOffersTls() = FakeFtpServer(FakeFtpServer.selfSignedContext()).use { server ->
        val pinned = mutableListOf<Pair<String, String>>()
        val session = connect(server, "auto") { host, fingerprint -> pinned += host to fingerprint; true }.getOrThrow()
        assertTrue(session.encrypted)
        assertEquals(1, pinned.size, "the certificate is offered for pinning once, on the control connection")
        assertTrue(pinned[0].second.startsWith("SHA256:") && pinned[0].first.contains("FTPS certificate"), pinned.toString())
        runBlocking {
            assertEquals(listOf("docs", "readme.txt"), session.list(".").getOrThrow().map { it.name })
            var downloaded = ""
            session.download("readme.txt") { buffer, length -> downloaded += String(buffer, 0, length) }.getOrThrow()
            assertEquals("hello", downloaded)
            assertEquals("/home/u", session.absolutePath(".").getOrThrow())
            session.rename("a", "b").getOrThrow()
            session.setPermissions("b", 420).getOrThrow()   // 0644
            session.close()
        }
        assertTrue("PROT P" in server.commands && "RNFR a" in server.commands && "RNTO b" in server.commands && "SITE CHMOD 644 b" in server.commands, server.commands.toString())
    }

    @Test
    fun refusesAnUntrustedCertificate() = FakeFtpServer(FakeFtpServer.selfSignedContext()).use { server ->
        val result = connect(server, "auto") { _, _ -> false }
        assertTrue(result.isFailure, "declining the certificate must abort the connection, not fall back to plain FTP")
        assertFalse(server.commands.any { it.startsWith("USER") }, "no credentials may be sent after a rejected certificate")
    }

    @Test
    fun fallsBackToPlainFtpOnlyWhenTlsIsOptional() = FakeFtpServer(null).use { server ->
        val session = connect(server, "auto").getOrThrow()
        assertFalse(session.encrypted)
        runBlocking { assertEquals("/home/u", session.absolutePath(".").getOrThrow()); session.close() }
        FakeFtpServer(null).use { strict ->
            val failed = connect(strict, "required")
            assertTrue(failed.isFailure && failed.exceptionOrNull()!!.message!!.contains("does not support TLS"), failed.exceptionOrNull()?.message)
            assertFalse(strict.commands.any { it.startsWith("USER") })
        }
        FakeFtpServer(FakeFtpServer.selfSignedContext()).use { off ->
            val plain = connect(off, "off").getOrThrow()
            assertFalse(plain.encrypted)
            assertFalse(off.commands.any { it.startsWith("AUTH") }, "tls = off must never ask for TLS")
        }
    }
}
