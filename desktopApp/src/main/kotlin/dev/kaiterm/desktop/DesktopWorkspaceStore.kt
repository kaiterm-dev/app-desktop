package dev.kaiterm.desktop

import dev.kaiterm.shared.sync.DefaultSettings
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

class DesktopWorkspaceStore(args: Array<String>) {
    val configDirectory: Path = resolveConfigDirectory(args)
    val autoSyncDisabled: Boolean = args.contains("--disable-auto-sync")
    val windowSizeOverride: Pair<Int, Int>? = parseWindowSizeOverride(args)
    private val settingsPath = configDirectory.resolve("settings.json")
    private val cachePath = configDirectory.resolve("cache.json")
    private val localSecrets = LocalSettingsSecrets(configDirectory)

    fun loadSettings(): JsonObject = readObject(settingsPath)?.let(localSecrets::decrypt)?.let(::mergeDefaultConfig) ?: DefaultSettings.document.also { keepUnreadableSettings() }

    // A settings file that exists but cannot be parsed is copied beside itself, because the next save replaces it with the defaults.
    private fun keepUnreadableSettings() {
        if (Files.exists(settingsPath)) runCatching { Files.copy(settingsPath, settingsPath.resolveSibling("settings.json.unreadable"), StandardCopyOption.REPLACE_EXISTING) }
    }

    // Checked before loadSettings() ever runs: a settings.json written by a different KaiTerm build
    // encrypts its local secrets with that build's own OS-backed key, tagged
    // by a "backend" field foreign to this one (LocalSettingsSecrets.BACKEND). Decrypting those here
    // would just throw -- this reads the raw file without touching localSecrets, so main() can catch
    // the mismatch and exit cleanly before writing anything. Returns the foreign backend name, or
    // null if the file is missing, unreadable, or every local secret already matches this build.
    fun foreignSecretBackend(): String? = readObject(settingsPath)?.let(::findForeignSecretBackend)

    private fun findForeignSecretBackend(element: JsonElement): String? = when (element) {
        is JsonObject -> {
            val backend = element["backend"]?.jsonPrimitive?.contentOrNull
            if (element["__kaiterm_local_secret"]?.jsonPrimitive?.booleanOrNull == true && backend != null && backend != LocalSettingsSecrets.BACKEND) {
                backend
            } else {
                element.values.firstNotNullOfOrNull(::findForeignSecretBackend)
            }
        }
        is JsonArray -> element.firstNotNullOfOrNull(::findForeignSecretBackend)
        else -> null
    }

    fun saveSettings(document: JsonObject) {
        require(document["config"] is JsonObject && document["connections"] is JsonArray) {
            "Settings must contain config and connections."
        }
        writePrivateJson(settingsPath, localSecrets.encrypt(document))
    }

    fun loadCache(): JsonObject = readObject(cachePath) ?: JsonObject(emptyMap())

    @Synchronized
    fun updateCache(values: Map<String, JsonElement>) {
        val updated = JsonObject(loadCache() + values)
        writeJson(cachePath, updated, privateFile = false)
    }

    private fun readObject(path: Path): JsonObject? = try {
        if (!Files.exists(path)) null else Json.parseToJsonElement(Files.readString(path)).jsonObject
    } catch (error: Exception) {
        System.err.println("Could not load $path: ${error.message}")
        null
    }

    private fun writePrivateJson(path: Path, value: JsonObject) = writeJson(path, value, privateFile = true)

    private fun writeJson(path: Path, value: JsonObject, privateFile: Boolean) =
        writeJsonAtomically(path, value, privateDirectoryPermissions, if (privateFile) privateFilePermissions else null)

    private fun resolveConfigDirectory(args: Array<String>): Path {
        val configured = args.indices.firstNotNullOfOrNull { index ->
            val argument = args[index]
            when {
                argument == "--config-dir" -> args.getOrNull(index + 1)?.takeUnless { it.startsWith("--") }
                argument.startsWith("--config-dir=") -> argument.substringAfter('=')
                else -> null
            }
        }
        if (!configured.isNullOrBlank()) return expandHome(configured).toAbsolutePath().normalize()
        val home = Path.of(System.getProperty("user.home"))
        return when {
            isMac -> home.resolve("Library/Application Support/KaiTerm")
            System.getProperty("os.name").startsWith("Windows", ignoreCase = true) ->
                Path.of(System.getenv("APPDATA") ?: home.resolve("AppData/Roaming").toString()).resolve("KaiTerm")
            else -> Path.of(System.getenv("XDG_CONFIG_HOME") ?: home.resolve(".config").toString()).resolve("kaiterm")
        }
    }

    private fun expandHome(value: String): Path = when {
        value == "~" -> Path.of(System.getProperty("user.home"))
        value.startsWith("~/") || value.startsWith("~\\") -> Path.of(System.getProperty("user.home")).resolve(value.drop(2))
        else -> Path.of(value)
    }
}

internal fun parseWindowSizeOverride(args: Array<String>): Pair<Int, Int>? {
    val raw = args.indices.firstNotNullOfOrNull { index ->
        val argument = args[index]
        when {
            argument == "--size" -> args.getOrNull(index + 1)?.takeUnless { it.startsWith("--") }
            argument.startsWith("--size=") -> argument.substringAfter('=')
            else -> null
        }
    } ?: return null
    val match = Regex("^(\\d+)x(\\d+)$", RegexOption.IGNORE_CASE).matchEntire(raw)
    if (match == null) {
        System.err.println("Ignoring invalid --size \"$raw\": expected WIDTHxHEIGHT, e.g. 900x600.")
        return null
    }
    return match.groupValues[1].toInt() to match.groupValues[2].toInt()
}

internal fun mergeDefaultConfig(document: JsonObject): JsonObject {
    val defaults = DefaultSettings.document.getValue("config").jsonObject
    val config = document["config"]?.jsonObject ?: JsonObject(emptyMap())
    return JsonObject(document + ("config" to JsonObject(defaults + config)))
}
