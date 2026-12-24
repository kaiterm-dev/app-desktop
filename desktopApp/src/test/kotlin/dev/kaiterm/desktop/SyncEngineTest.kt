package dev.kaiterm.desktop

import com.sun.net.httpserver.HttpServer
import dev.kaiterm.shared.sync.AccountApi
import dev.kaiterm.shared.sync.AccountTransport
import dev.kaiterm.shared.sync.BackupCodec
import dev.kaiterm.shared.sync.PortableSecrets
import dev.kaiterm.shared.sync.SyncConflictException
import dev.kaiterm.shared.sync.SyncCrypto
import dev.kaiterm.shared.sync.SyncDocumentCodec
import dev.kaiterm.shared.sync.SyncEngine
import dev.kaiterm.shared.sync.SyncOutcome
import dev.kaiterm.shared.sync.SyncSession
import dev.kaiterm.shared.sync.legacySyncDocumentHash
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The sync engine with an in-memory session and a codec that stores secrets the way a phone does (wrapped, never plain). */
class SyncEngineTest {
    private class MemorySession : SyncSession {
        val values = mutableMapOf<String, JsonElement>()
        override fun load() = JsonObject(values.toMap())
        override fun update(values: Map<String, JsonElement?>) = values.forEach { (k, v) -> if (v == null || v is JsonNull) this.values.remove(k) else this.values[k] = v }
        override fun clear() = values.clear()
        override fun protect(value: String, field: String): JsonElement = JsonPrimitive(value)
        override fun unprotect(value: JsonElement?, field: String) = (value as? JsonPrimitive)?.content.orEmpty()
        override suspend fun <T> withRefreshLock(failedAccessToken: String, block: suspend () -> T) = block()
    }

    /** Local form: {"local": "<reversed text>"}; logical form: plain text. */
    private object WrappedCodec : SyncDocumentCodec {
        override fun logical(document: JsonObject) = PortableSecrets.transform(document) { v -> if (v is JsonObject && "local" in v) JsonPrimitive(v.getValue("local").jsonPrimitive.content.reversed()) else v }
        override fun toLocal(document: JsonObject) = PortableSecrets.transform(document) { v -> if (v is JsonPrimitive && v.content.isNotEmpty()) buildJsonObject { put("local", v.content.reversed()) } else v }
    }

    private class Server : AutoCloseable {
        val revision = AtomicInteger(0)
        @Volatile var blob: JsonObject? = null
        private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url get() = "http://127.0.0.1:${http.address.port}"
        init {
            http.createContext("/") { exchange ->
                exchange.use {
                    val request = exchange.requestBody.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                    val action = request.getValue("action").jsonPrimitive.content
                    val conflict = action == "blob_put" && request["expected_revision"]?.jsonPrimitive?.intOrNull.let { it != (if (revision.get() == 0) null else revision.get()) }
                    if (action == "blob_put" && !conflict) { blob = request.getValue("blob").jsonObject; revision.incrementAndGet() }
                    val response = buildJsonObject {
                        put("ok", !conflict)
                        if (conflict) put("error", "Cloud settings changed.")
                        if (revision.get() > 0) put("revision", revision.get())
                        put("kdf_salt", Base64.getEncoder().encodeToString(ByteArray(16) { 3 }))
                        putJsonObject("user") {}
                        blob?.let { put("blob", it) }
                    }.toString().toByteArray()
                    exchange.sendResponseHeaders(if (conflict) 409 else 200, response.size.toLong())
                    exchange.responseBody.use { it.write(response) }
                }
            }
            http.start()
        }
        override fun close() = http.stop(0)
    }

    private fun engine(session: MemorySession, server: Server, codec: SyncDocumentCodec = WrappedCodec) = SyncEngine(session, codec, AccountApi(server.url), SyncCrypto.cipher, System::currentTimeMillis)

    private fun signedIn(session: MemorySession) {
        session.values["access_token"] = JsonPrimitive("a"); session.values["refresh_token"] = JsonPrimitive("r")
        session.values["encrypted_passphrase"] = JsonPrimitive("test sync passphrase")
    }

    private fun document(password: String?) = buildJsonObject {
        putJsonObject("config") {
            putJsonArray("ssh_actions") { add(buildJsonObject { put("uuid", "a"); put("name", "x") }) }
            putJsonArray("encrypted_entities") {}
        }
        putJsonArray("connections") {
            add(buildJsonObject { put("uuid", "c"); if (password != null) putJsonObject("auth_password") { put("local", password.reversed()) } else put("auth_password", JsonNull) })
        }
    }

    @Test
    fun secretsLeaveADeviceEncryptedAndComeBackInTheOtherDevicesFormat() = runBlocking {
        Server().use { server ->
            val phone = MemorySession().also(::signedIn)
            val outcome = engine(phone, server).upload(document("hunter2"), force = true)
            assertEquals(SyncOutcome.Uploaded(1), outcome)
            val stored = SyncCrypto.decrypt(checkNotNull(server.blob), "test sync passphrase".toCharArray())
            val secret = stored["connections"]!!.jsonArray[0].jsonObject["auth_password"]!!.jsonObject
            assertTrue(secret["__kaiterm_secret"]!!.jsonPrimitive.boolean, "the cloud copy holds the portable encrypted form, never plain text")
            assertFalse(server.blob.toString().contains("hunter2"))

            val desktop = MemorySession().also(::signedIn)
            val downloaded = engine(desktop, server, dev.kaiterm.shared.sync.PlainDocumentCodec).download("", null)
            assertEquals("hunter2", downloaded["connections"]!!.jsonArray[0].jsonObject["auth_password"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun aSecondDeviceWithUnsentChangesGetsAConflictWithTheRightReason() = runBlocking {
        Server().use { server ->
            val first = MemorySession().also(::signedIn)
            val firstEngine = engine(first, server)
            firstEngine.upload(document("one"), force = true)
            // Another device moves the cloud on.
            val other = MemorySession().also(::signedIn)
            engine(other, server).upload(document("two"), force = true)
            // This device edits locally, so it can neither upload nor take the cloud copy silently.
            val edited = document("three")
            firstEngine.markLocalChange(edited)
            val error = assertFailsWith<SyncConflictException> { firstEngine.sync(edited) }
            assertEquals("remote_changed", error.reason)
            assertTrue(firstEngine.syncErrorMessage.orEmpty().contains("another device"))
        }
    }

    @Test
    fun anUntouchedDevicePicksUpCloudChangesAndAFreshOneReportsUnrelatedHistory() = runBlocking {
        Server().use { server ->
            val a = MemorySession().also(::signedIn)
            val engineA = engine(a, server)
            engineA.upload(document("one"), force = true)
            val b = MemorySession().also(::signedIn)
            val engineB = engine(b, server)
            val downloaded = engineB.download("", null)
            engine(a, server).upload(document("two"), force = true)
            val outcome = engineB.sync(downloaded)
            assertTrue(outcome is SyncOutcome.Downloaded)
            val fresh = MemorySession().also(::signedIn)
            val error = assertFailsWith<SyncConflictException> { engine(fresh, server).sync(document("x")) }
            assertEquals("unrelated_history", error.reason)
        }
    }

    @Test
    fun aDownloadThatCannotBeStoredDoesNotAdvanceTheSyncState() = runBlocking {
        Server().use { server ->
            engine(MemorySession().also(::signedIn), server).upload(document("one"), force = true)
            val session = MemorySession().also(::signedIn)
            val engine = engine(session, server)
            val local = engine.download("", null)
            engine(MemorySession().also(::signedIn), server).upload(document("two"), force = true)

            assertFailsWith<java.io.IOException> { engine.sync(local) { throw java.io.IOException("disk full") } }
            assertEquals(1, session.values["last_revision"]!!.jsonPrimitive.int, "the device still knows it only holds the first revision")
            // The older local copy is not uploaded over the newer cloud copy: the next sync fetches it again.
            var stored: JsonObject? = null
            assertTrue(engine.sync(local) { stored = it } is SyncOutcome.Downloaded)
            assertEquals(2, server.revision.get())
            assertEquals("owt", stored!!["connections"]!!.jsonArray[0].jsonObject["auth_password"]!!.jsonObject["local"]!!.jsonPrimitive.content)
        }
    }

    @Test
    fun legacyDeviceOnlyConnectionStateDoesNotCauseAConflict() = runBlocking {
        Server().use { server ->
            val session = MemorySession().also(::signedIn)
            val engine = engine(session, server)
            val base = document("one")
            val connection = base["connections"]!!.jsonArray.single().jsonObject
            val local = JsonObject(base + ("connections" to JsonArray(listOf(
                JsonObject(connection + ("ack_ssh_options_warning_checksum" to JsonPrimitive("warning")))
            ))))
            engine.upload(local, force = true)
            session.values["last_synced_hash"] = JsonPrimitive(legacySyncDocumentHash(WrappedCodec.logical(local), SyncCrypto.cipher))
            session.values["dirty_since_revision"] = JsonPrimitive(1)
            val other = MemorySession().also(::signedIn)
            engine(other, server).upload(document("two"), force = true)

            assertTrue(engine.sync(local) is SyncOutcome.Downloaded)
            assertEquals(null, session.values["dirty_since_revision"])
        }
    }

    @Test
    fun backupsRoundTripWithTheBackupPasswordAndRefuseAWrongOne() {
        val plain = buildJsonObject {
            putJsonObject("config") { putJsonArray("encrypted_entities") {}; put("shell_program", "zsh") }
            putJsonArray("connections") { add(buildJsonObject { put("uuid", "c"); put("auth_password", "hunter2") }) }
        }
        val text = BackupCodec(SyncCrypto.cipher).encode(plain, "backup password")
        assertFalse(text.contains("hunter2"))
        assertFalse(text.contains("shell_program"), "device-only settings stay out of backups")
        val restored = BackupCodec(SyncCrypto.cipher).decode(text, "backup password")
        assertEquals("hunter2", restored["connections"]!!.jsonArray[0].jsonObject["auth_password"]!!.jsonPrimitive.content)
        assertFailsWith<Exception> { BackupCodec(SyncCrypto.cipher).decode(text, "wrong password!") }
    }

    @Test
    fun aPasskeySignInOnlyFinishesWithTheCodeShownInTheBrowser() = runBlocking {
        val polls = mutableListOf<JsonObject>()
        lateinit var engine: SyncEngine
        val transport = object : AccountTransport {
            override suspend fun request(action: String, body: JsonObject, token: String?): JsonObject {
                polls += body
                // The user reads the code off the browser while the app is already waiting.
                if (polls.size == 1) engine.enterPasskeyCode("123 456")
                return buildJsonObject {
                    if (body["confirmation_code"] == null) put("pending", true) else { put("access_token", "a"); put("refresh_token", "r") }
                }
            }
        }
        val session = MemorySession()
        engine = SyncEngine(session, WrappedCodec, transport, SyncCrypto.cipher, System::currentTimeMillis)
        engine.enterPasskeyCode("999999")
        engine.pollPasskey("flow", "token", saveLogin = true)
        assertEquals(listOf(null, "123456"), polls.map { it["confirmation_code"]?.jsonPrimitive?.content }, "a code left from an earlier attempt is never sent")
        assertTrue(engine.signedIn)
    }
}
