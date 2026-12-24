package dev.kaiterm.desktop

import kotlinx.serialization.json.*
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import kotlinx.coroutines.delay

internal class DesktopSyncState(
    private val configDirectory: Path,
    private val secrets: LocalSettingsSecrets = LocalSettingsSecrets(configDirectory)
) {
    private val path = configDirectory.resolve("sync-state.json")
    private val refreshLock = configDirectory.resolve("sync-refresh.lock")

    fun load(): JsonObject = try {
        if (Files.exists(path)) Json.parseToJsonElement(Files.readString(path)).jsonObject else JsonObject(emptyMap())
    } catch (error: Exception) {
        System.err.println("Could not load $path: ${error.message}")
        JsonObject(emptyMap())
    }

    @Synchronized
    fun update(values: Map<String, JsonElement?>): JsonObject {
        val next = load().toMutableMap()
        values.forEach { (key, value) -> if (value == null || value is JsonNull) next.remove(key) else next[key] = value }
        write(JsonObject(next))
        return JsonObject(next)
    }

    fun clear() {
        Files.deleteIfExists(path)
    }

    fun encrypt(value: String, field: String): JsonObject = secrets.encryptString(value, "sync-state:$field")

    fun decrypt(value: JsonElement?, field: String): String = try {
        secrets.decryptString(value, "sync-state:$field")
    } catch (error: Exception) {
        throw IllegalStateException("KaiTerm could not unlock the saved $field on this computer. Sign in again.", error)
    }

    // FileChannel.tryLock() is a real OS advisory lock (flock/fcntl under the hood): exclusive across
    // processes, and automatically released if the holding process dies or exits, no manual staleness
    // detection needed. Also protects against two coroutines in the *same* process racing (an
    // OverlappingFileLockException from a second channel on the same file, treated the same as a busy lock).
    suspend fun <T> withRefreshLock(failedAccessToken: String, block: suspend () -> T): T {
        Files.createDirectories(configDirectory)
        val startedAt = System.currentTimeMillis()
        FileChannel.open(refreshLock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            while (System.currentTimeMillis() - startedAt < 15_000) {
                val lock = try { channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (lock != null) {
                    try {
                        return block()
                    } finally {
                        lock.release()
                    }
                }
                val current = decrypt(load()["access_token"], "sync sign-in")
                if (current.isNotBlank() && current != failedAccessToken) return block()
                delay(100)
            }
        }
        error("Another KaiTerm window is refreshing the sync session. Try again shortly.")
    }

    fun now() = JsonPrimitive(Instant.now().toString())

    private fun write(value: JsonObject) =
        writeJsonAtomically(path, value, privateDirectoryPermissions, privateFilePermissions)
}
