package dev.kaiterm.desktop

import java.nio.file.Files
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopWorkspaceStoreTest {
    @Test
    fun detectsForeignEncryptedSecretsWithoutDecrypting() {
        val directory = Files.createTempDirectory("kaiterm-foreign-config-test")
        try {
            Files.writeString(directory.resolve("settings.json"), """
                {
                  "config": {},
                  "connections": [
                    {
                      "uuid": "c1",
                      "auth_password": {
                        "__kaiterm_local_secret": true,
                        "version": 1,
                        "backend": "other-safe-storage",
                        "data": "not-decryptable-here"
                      }
                    }
                  ]
                }
            """.trimIndent())
            val store = DesktopWorkspaceStore(arrayOf("--config-dir", directory.toString()))
            assertEquals("other-safe-storage", store.foreignSecretBackend())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun reportsNoForeignBackendForFreshOrOwnConfig() {
        val directory = Files.createTempDirectory("kaiterm-foreign-config-test")
        try {
            val store = DesktopWorkspaceStore(arrayOf("--config-dir", directory.toString()))
            // No settings.json on disk yet.
            assertNull(store.foreignSecretBackend())

            val withPlaintextSecret = JsonObject(
                store.loadSettings() + mapOf(
                    "connections" to JsonArray(listOf(
                        JsonObject(mapOf("uuid" to JsonPrimitive("c1"), "auth_password" to JsonPrimitive("hunter2")))
                    ))
                )
            )
            store.saveSettings(withPlaintextSecret)
            // Round-tripped through this build's own encryption -- must not flag itself as foreign.
            assertNull(store.foreignSecretBackend())
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
