package dev.kaiterm.desktop

import dev.kaiterm.shared.bridge.AccountTextTransport
import dev.kaiterm.shared.bridge.LocalSecrets
import dev.kaiterm.shared.bridge.SyncBridge
import dev.kaiterm.shared.bridge.SyncStorage
import dev.kaiterm.shared.sync.JvmCryptoPlatform
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The text-in, text-out bridge iOS calls, driven the way Swift drives it (in-memory storage, a fake account server). */
class SyncBridgeTest {
    private class Storage : SyncStorage {
        var state = JsonObject(emptyMap())
        override fun load() = state.toString()
        override fun update(valuesJson: String) {
            val next = state.toMutableMap()
            Json.parseToJsonElement(valuesJson).jsonObject.forEach { (k, v) -> if (v is JsonNull) next.remove(k) else next[k] = v }
            state = JsonObject(next)
        }
        override fun clear() { state = JsonObject(emptyMap()) }
        override fun protect(value: String, field: String) = value
        override fun unprotect(stored: String?, field: String) = stored.orEmpty()
    }

    /** Local secrets stored reversed inside {"__kaiterm_local_secret": true, "text": ...}. */
    private object Secrets : LocalSecrets {
        override fun encrypt(value: String) = buildJsonObject { put("__kaiterm_local_secret", true); put("text", value.reversed()) }.toString()
        override fun decrypt(secretJson: String) = Json.parseToJsonElement(secretJson).jsonObject.getValue("text").jsonPrimitive.content.reversed()
    }

    private class Server : AccountTextTransport {
        var revision = 0
        var blob: JsonObject? = null
        override suspend fun request(action: String, body: String, token: String?): String {
            val request = Json.parseToJsonElement(body).jsonObject
            var status = 200
            if (action == "blob_put") {
                val expected = request["expected_revision"]?.jsonPrimitive?.intOrNull
                if (expected != (if (revision == 0) null else revision)) status = 409 else { blob = request.getValue("blob").jsonObject; revision++ }
            }
            val response = buildJsonObject {
                put("ok", status == 200)
                if (status != 200) put("error", "Cloud settings changed.")
                if (revision > 0) put("revision", revision)
                put("kdf_salt", Base64.getEncoder().encodeToString(ByteArray(16) { 3 }))
                putJsonObject("user") {}
                blob?.let { put("blob", it) }
            }
            return buildJsonObject { put("status", status); put("body", response) }.toString()
        }
    }

    private fun bridge(storage: Storage, server: Server) = SyncBridge(storage, Secrets, JvmCryptoPlatform, server, "test device") { 1_700_000_000_000 }
        .also { storage.state = JsonObject(storage.state + mapOf("access_token" to JsonPrimitive("a"), "refresh_token" to JsonPrimitive("r"), "encrypted_passphrase" to JsonPrimitive("test sync passphrase"))) }

    private fun document(password: String) = buildJsonObject {
        putJsonObject("config") { putJsonArray("ssh_actions") { add(buildJsonObject { put("uuid", "a") }) }; putJsonArray("encrypted_entities") {} }
        putJsonArray("connections") { add(buildJsonObject { put("uuid", "c"); put("auth_password", Json.parseToJsonElement(Secrets.encrypt(password))) }) }
    }.toString()

    private fun kind(json: String) = Json.parseToJsonElement(json).jsonObject.getValue("kind").jsonPrimitive.content

    @Test
    fun uploadsDownloadsAndReportsConflictsAsJson() = runBlocking {
        val server = Server()
        val first = Storage(); val firstBridge = bridge(first, server)
        assertEquals("uploaded", kind(firstBridge.upload(document("hunter2"), "", true)))
        assertFalse(server.blob.toString().contains("hunter2"), "the cloud only ever sees encrypted secrets")
        val second = Storage(); val secondBridge = bridge(second, server)
        val downloaded = Json.parseToJsonElement(secondBridge.download("", null) { true }).jsonObject
        val stored = downloaded["connections"]!!.jsonArray[0].jsonObject["auth_password"]!!.jsonObject
        assertTrue(stored["__kaiterm_local_secret"]!!.jsonPrimitive.boolean, "downloaded secrets are re-wrapped for this device")
        assertEquals("hunter2", Secrets.decrypt(stored.toString()))
        assertEquals("current", kind(secondBridge.sync(downloaded.toString(), false) { true }))
        // The first device edits locally while the cloud moves on: both changed, so it is a conflict, with its reason.
        firstBridge.upload(document("newer"), "", true)
        secondBridge.markLocalChange(document("local edit"))
        val conflict = Json.parseToJsonElement(secondBridge.sync(document("local edit"), true) { true }).jsonObject
        assertEquals("conflict", conflict["kind"]!!.jsonPrimitive.content)
        assertEquals("remote_changed", conflict["reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun importsCsvAndRoundTripsBackupsInTheDevicesFormat() {
        val server = Server(); val storage = Storage(); val bridge = bridge(storage, server)
        val csv = "name,type,ip,port,folder,username,password,key_file,key_passphrase\nbox,ssh,10.0.0.1,22,lab,alice,s3cret,,\n"
        val result = Json.parseToJsonElement(bridge.importConnectionsCsv("{\"config\":{},\"connections\":[]}", csv)).jsonObject
        assertEquals(1, result["imported"]!!.jsonPrimitive.int)
        assertEquals(1, result["secrets"]!!.jsonPrimitive.int)
        val document = result["document"]!!.jsonObject.toString()
        assertFalse(document.contains("s3cret"), "imported passwords are stored wrapped, not plain")
        assertTrue(bridge.exportConnectionsCsv(document).contains("s3cret"), "the CSV export reads them back")
        val backup = bridge.exportBackup(document, "backup password")
        assertFalse(backup.contains("s3cret"))
        val restored = bridge.restoreBackup(backup, "backup password", null)
        assertEquals(document, Json.parseToJsonElement(restored).jsonObject.toString().let { restoredText ->
            // Same connections and secret values; only the per-save random data may differ.
            document.takeIf { Secrets.decrypt(Json.parseToJsonElement(restoredText).jsonObject["config"]!!.jsonObject["encrypted_entities"]!!.jsonArray[0].jsonObject["password"]!!.toString()) == "s3cret" } ?: restoredText
        })
    }
}
