package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.FileTransferProtocol
import dev.kaiterm.shared.ssh.SshAuthentication
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FileTransferResolveTest {
    private fun connection(type: String, port: Int) = buildJsonObject {
        put("uuid", "c1"); put("name", "box"); put("type", type); put("host", "files.example.com"); put("port", port)
        put("auth_user", "alice"); put("auth_password", "s3cret")
        put("override_globals", true); put("sftp_compression", true); put("ftp_passive", true)
    }

    private fun resolver(vararg connections: JsonObject) = SshConnectionResolver(
        buildJsonObject { put("config", JsonObject(emptyMap())); put("connections", buildJsonArray { connections.forEach(::add) }) },
        Files.createTempDirectory("kt-resolve")
    )

    @Test
    fun sftpUsesTheBuiltInClient() {
        val spec = resolver(connection("sftp", 2222)).resolve(connection("sftp", 2222))
        val params = assertNotNull(spec.fileTransfer)
        assertEquals(FileTransferProtocol.SFTP, params.protocol)
        assertEquals("files.example.com", params.host)
        assertEquals(2222, params.port)
        assertEquals("alice", params.username)
        assertEquals(SshAuthentication.Password("s3cret"), params.authentication)
        assertTrue(params.sshProtocolSettings.compression)
        assertEquals("sftp", spec.protocol)
        assertTrue(spec.command.isEmpty(), "no external sftp program should be launched")
    }

    @Test
    fun ftpUsesTheBuiltInClient() {
        val spec = resolver(connection("ftp", 21)).resolve(connection("ftp", 21))
        val params = assertNotNull(spec.fileTransfer)
        assertEquals(FileTransferProtocol.FTP, params.protocol)
        assertEquals("alice", params.username)
        assertEquals("s3cret", params.password)
        assertTrue(params.ftpSettings.passive)
        assertTrue(spec.command.isEmpty(), "no external ftp program should be launched")
    }

    @Test
    fun ftpWithoutCredentialsLogsInAnonymously() {
        val anonymous = JsonObject(connection("ftp", 21) + mapOf("auth_user" to JsonPrimitive(""), "auth_password" to JsonPrimitive("")))
        val params = assertNotNull(resolver(anonymous).resolve(anonymous).fileTransfer)
        assertEquals("anonymous", params.username)
        assertEquals("kaiterm@", params.password)
    }

    @Test
    fun mysqlOverSshUsesTheBuiltInSshClient() {
        val jump = buildJsonObject {
            put("uuid", "jump"); put("name", "jump"); put("type", "ssh"); put("host", "bastion.example.com"); put("port", 22)
            put("auth_user", "bob"); put("auth_password", "pw")
        }
        val database = buildJsonObject {
            put("uuid", "db"); put("name", "db"); put("type", "mysql"); put("host", "db.internal"); put("port", 3306)
            put("auth_user", "root"); put("auth_password", "dbpw"); put("database_route", "ssh"); put("database_ssh_profile", "jump")
        }
        val builtIn = assertNotNull(resolver(jump, database).resolve(database).databaseSsh)
        val sshParams = assertNotNull(builtIn.sshParams, "the forward should be opened by libssh2, not by an external ssh process")
        assertEquals("bastion.example.com", sshParams.host)
    }
}
