package dev.kaiterm.desktop

import dev.kaiterm.shared.sync.SyncConflictException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopSettingsSyncTest {
    @Test
    fun signedInAccountCanSaveSyncPassphrase() = runBlocking {
        SyncServer().use { server ->
            server.service.saveSyncPassphrase("replacement passphrase")
            assertTrue(server.state.load()["encrypted_passphrase"] != null)
        }
    }

    @Test
    fun successiveSettingsChangesUploadWithoutConflict() = runBlocking {
        SyncServer().use { server ->
            for (theme in listOf("light", "dark")) {
                val document = settings(theme)
                server.service.markLocalChange(document)
                assertNull(server.service.sync(document))
                assertEquals(server.service.hashSyncDocument(document), server.savedHash())
            }
            assertEquals(3, server.revision.get())
            assertNull(server.service.syncErrorMessage)
        }
    }

    @Test
    fun cancellingAnAcceptedUploadKeepsItsRevisionForTheNextSettingsChange() = runBlocking {
        SyncServer().use { server ->
            val accepted = CompletableDeferred<Unit>()
            val respond = CountDownLatch(1)
            server.beforeResponse = { action ->
                if (action == "blob_put") {
                    accepted.complete(Unit)
                    check(respond.await(10, TimeUnit.SECONDS))
                }
            }
            val upload = launch { server.service.sync(settings("light")) }
            try {
                withTimeout(10_000) { accepted.await() }
                upload.cancel()
            } finally {
                respond.countDown()
            }
            upload.join()

            assertEquals(2, server.state.load()["last_revision"]?.jsonPrimitive?.int)
            assertNull(server.service.syncErrorMessage)
            val latest = settings("dark")
            server.service.markLocalChange(latest)
            assertNull(server.service.sync(latest))
            assertEquals(3, server.revision.get())
            assertEquals(server.service.hashSyncDocument(latest), server.savedHash())
            assertEquals(latest, server.service.decryptSyncBlob(checkNotNull(server.blob), PASSPHRASE))
        }
    }

    @Test
    fun cancellingARevisionCheckDoesNotReportASyncError() = runBlocking {
        SyncServer().use { server ->
            val requested = CompletableDeferred<Unit>()
            val respond = CountDownLatch(1)
            server.beforeResponse = {
                requested.complete(Unit)
                check(respond.await(10, TimeUnit.SECONDS))
            }
            val sync = launch { server.service.sync(settings("light")) }
            try {
                withTimeout(10_000) { requested.await() }
                sync.cancel()
            } finally {
                respond.countDown()
            }
            sync.join()

            assertNull(server.service.syncErrorMessage)
            assertEquals(1, server.revision.get())
        }
    }

    @Test
    fun concurrentCloudAndLocalChangesStillRequireConflictResolution() = runBlocking {
        SyncServer().use { server ->
            server.revision.incrementAndGet()
            val document = settings("light")
            server.service.markLocalChange(document)

            assertFailsWith<SyncConflictException> { server.service.sync(document) }

            assertEquals(2, server.revision.get())
            assertNull(server.blob)
            assertTrue(server.service.syncErrorMessage.orEmpty().contains("another device"))
        }
    }

    @Test
    fun uploadLocalResolvesAConflictAndAllowsFurtherSettingsChanges() = runBlocking {
        SyncServer().use { server ->
            server.revision.incrementAndGet()
            server.service.upload(settings("light"), "", force = true)

            assertEquals(3, server.state.load()["last_revision"]?.jsonPrimitive?.int)
            assertNull(server.service.sync(settings("dark")))
            assertEquals(4, server.revision.get())
            assertNull(server.service.syncErrorMessage)
        }
    }

    private class SyncServer : AutoCloseable {
        private val directory = Files.createTempDirectory("kaiterm-settings-sync-test")
        val state = DesktopSyncState(directory, LocalSettingsSecrets { ByteArray(32) { 7 } })
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val service = DesktopDataService(state, "http://127.0.0.1:${server.address.port}")
        val revision = AtomicInteger(1)
        @Volatile var blob: JsonObject? = null
        @Volatile var beforeResponse: (String) -> Unit = {}

        init {
            val hash = service.hashSyncDocument(settings("system"))
            state.update(mapOf(
                "access_token" to state.encrypt("test-access", "sync sign-in"),
                "refresh_token" to state.encrypt("test-refresh", "sync sign-in"),
                "encrypted_passphrase" to state.encrypt(PASSPHRASE, "sync passphrase"),
                "last_revision" to JsonPrimitive(1),
                "last_synced_revision" to JsonPrimitive(1),
                "last_synced_hash" to JsonPrimitive(hash),
                "sync_baseline" to state.encrypt(settings("system").toString(), "sync baseline"),
                "last_saved_hash" to JsonPrimitive(hash)
            ))
            server.createContext("/") { exchange ->
                exchange.use {
                    val request = exchange.requestBody.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                    val action = request.getValue("action").jsonPrimitive.content
                    val conflict = action == "blob_put" && request["expected_revision"]?.jsonPrimitive?.intOrNull != revision.get()
                    if (action == "blob_put" && !conflict) {
                        blob = request.getValue("blob").jsonObject
                        revision.incrementAndGet()
                    }
                    val response = buildJsonObject {
                        put("ok", !conflict)
                        if (conflict) put("error", "Cloud settings changed.")
                        put("revision", revision.get())
                        put("kdf_salt", Base64.getEncoder().encodeToString(ByteArray(16) { 3 }))
                        putJsonObject("user") {}
                        blob?.let { put("blob", it) }
                    }.toString().toByteArray()
                    beforeResponse(action)
                    exchange.sendResponseHeaders(if (conflict) 409 else 200, response.size.toLong())
                    exchange.responseBody.use { it.write(response) }
                }
            }
            server.start()
        }

        fun savedHash() = state.load()["last_synced_hash"]?.jsonPrimitive?.content

        override fun close() {
            server.stop(0)
            directory.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val PASSPHRASE = "test sync passphrase"

        fun settings(theme: String) = buildJsonObject {
            putJsonObject("config") {
                put("color_mode", theme)
                putJsonArray("encrypted_entities") {}
                putJsonArray("ai_configurations") {}
                putJsonArray("ssh_actions") {
                    add(buildJsonObject {
                        put("uuid", "test-action")
                        put("name", "Ready")
                        putJsonArray("commands") { add("echo ready") }
                    })
                }
            }
            putJsonArray("connections") {}
        }
    }
}
