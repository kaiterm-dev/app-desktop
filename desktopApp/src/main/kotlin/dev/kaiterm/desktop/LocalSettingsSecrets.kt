package dev.kaiterm.desktop

import kotlinx.serialization.json.*
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class LocalSettingsSecrets(
    private val keyProvider: () -> ByteArray
) {
    constructor(configDirectory: Path) : this({ OsMasterKey.loadOrCreate(configDirectory) })

    private val key by lazy {
        keyProvider().also { require(it.size == KEY_BYTES) { "KaiTerm's local encryption key is invalid." } }
    }

    fun encrypt(document: JsonObject): JsonObject = transform(document, ::encryptValue)

    fun decrypt(document: JsonObject): JsonObject = transform(document, ::decryptValue)

    fun encryptString(value: String, context: String): JsonObject = encryptValue(JsonPrimitive(value), context).jsonObject

    fun decryptString(value: JsonElement?, context: String): String =
        value?.let { decryptValue(it, context).jsonPrimitive.content }.orEmpty()

    private fun transform(
        document: JsonObject,
        valueTransform: (JsonElement, String) -> JsonElement
    ): JsonObject {
        fun rows(value: JsonElement?, collection: String, fields: Set<String>) = JsonArray((value as? JsonArray).orEmpty().map { element ->
            val row = element as? JsonObject ?: return@map element
            val uuid = row["uuid"]?.jsonPrimitive?.contentOrNull.orEmpty()
            JsonObject(row.mapValues { (field, value) ->
                if (field in fields) valueTransform(value, "$collection:$uuid:$field") else value
            })
        })

        val config = document["config"]?.jsonObject ?: JsonObject(emptyMap())
        val encryptedConfig = JsonObject(config + mapOf(
            "encrypted_entities" to rows(config["encrypted_entities"], "encrypted_entities", ENTITY_SECRET_FIELDS),
            "ai_configurations" to rows(config["ai_configurations"], "ai_configurations", AI_SECRET_FIELDS)
        ))
        return JsonObject(document + mapOf(
            "config" to encryptedConfig,
            "connections" to rows(document["connections"], "connections", CONNECTION_SECRET_FIELDS)
        ))
    }

    private fun encryptValue(value: JsonElement, context: String): JsonElement {
        if (value is JsonNull || value is JsonPrimitive && value.content.isEmpty()) return value
        require(value is JsonPrimitive && value.isString) { "Unsupported local secret in $context. Re-enter it in the application." }
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(context.toByteArray(StandardCharsets.UTF_8))
        return buildJsonObject {
            put("__kaiterm_local_secret", true)
            put("version", 1)
            put("backend", BACKEND)
            put("iv", encoder.encodeToString(iv))
            put("data", encoder.encodeToString(cipher.doFinal(value.content.toByteArray(StandardCharsets.UTF_8))))
        }
    }

    private fun decryptValue(value: JsonElement, context: String): JsonElement {
        if (value is JsonNull || value is JsonPrimitive && value.content.isEmpty()) return value
        require(value is JsonObject && value["__kaiterm_local_secret"]?.jsonPrimitive?.booleanOrNull == true &&
            value["version"]?.jsonPrimitive?.intOrNull == 1 && value["backend"]?.jsonPrimitive?.contentOrNull == BACKEND
        ) { "Unencrypted or unsupported local secret in $context. Start with fresh settings." }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, decoder.decode(value.getValue("iv").jsonPrimitive.content))
            )
            cipher.updateAAD(context.toByteArray(StandardCharsets.UTF_8))
            JsonPrimitive(cipher.doFinal(decoder.decode(value.getValue("data").jsonPrimitive.content)).toString(StandardCharsets.UTF_8))
        } catch (error: Exception) {
            throw IllegalStateException("Could not decrypt local secret in $context.", error)
        }
    }

    internal companion object {
        const val BACKEND = "jvm-os-key"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val CONNECTION_SECRET_FIELDS = setOf("auth_password", "auth_key_passphrase", "auth_private_key")
        val ENTITY_SECRET_FIELDS = setOf("password", "key_passphrase", "private_key")
        val AI_SECRET_FIELDS = setOf("api_key")
        val random = SecureRandom()
        val encoder: Base64.Encoder = Base64.getEncoder()
        val decoder: Base64.Decoder = Base64.getDecoder()
    }
}

private object OsMasterKey {
    private const val KEY_BYTES = 32
    private const val SERVICE = "dev.kaiterm.jvm"
    private const val ACCOUNT = "local-settings"
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    fun loadOrCreate(configDirectory: Path): ByteArray = when {
        isMac -> MacWindowControls.loadOrCreateSecretKey()
        System.getProperty("os.name").startsWith("Windows", true) -> loadOrCreateWindows(configDirectory)
        else -> loadOrCreateLinux()
    }.also { require(it.size == KEY_BYTES) { "KaiTerm's OS-protected encryption key is invalid." } }

    private fun loadOrCreateWindows(configDirectory: Path): ByteArray {
        Files.createDirectories(configDirectory)
        val keyFile = configDirectory.resolve("local-key.dpapi")
        if (Files.exists(keyFile)) return decoder.decode(runPowerShell(WINDOWS_UNPROTECT, Files.readString(keyFile).trim()))

        val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        val protected = runPowerShell(WINDOWS_PROTECT, encoder.encodeToString(key))
        val temporary = keyFile.resolveSibling("${keyFile.fileName}.tmp")
        Files.writeString(temporary, protected + "\n")
        runCatching { Files.move(temporary, keyFile, StandardCopyOption.ATOMIC_MOVE) }
            .getOrElse { Files.move(temporary, keyFile) }
        return key
    }

    private fun runPowerShell(script: String, input: String): String {
        val encodedScript = Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
        val systemRoot = System.getenv("SystemRoot") ?: "C:\\Windows"
        val powershell = Path.of(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe").toString()
        return run(listOf(powershell, "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encodedScript), input)
    }

    private fun loadOrCreateLinux(): ByteArray {
        val secretTool = listOf(Path.of("/usr/bin/secret-tool"), Path.of("/bin/secret-tool"))
            .firstOrNull(Files::isExecutable)?.toString()
            ?: error("Secure OS credential storage requires Secret Service and secret-tool.")
        // secret-tool exits 1 without output when no key is stored yet. Any other failure (locked keyring, no Secret Service)
        // is reported instead of storing a new key over the one the saved secrets were encrypted with.
        val stored = run(listOf(secretTool, "lookup", "service", SERVICE, "account", ACCOUNT), "", allowEmpty = true, allowSilentFailure = true)
        if (stored.isNotEmpty()) return decoder.decode(stored)

        val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        run(listOf(secretTool, "store", "--label=KaiTerm", "service", SERVICE, "account", ACCOUNT), encoder.encodeToString(key), allowEmpty = true)
        return key
    }

    private fun run(command: List<String>, input: String, allowEmpty: Boolean = false, allowSilentFailure: Boolean = false): String {
        val process = try {
            ProcessBuilder(command).start()
        } catch (error: Exception) {
            throw IllegalStateException("Secure OS credential storage is unavailable.", error)
        }
        process.outputStream.use { output -> output.write(input.toByteArray(StandardCharsets.UTF_8)) }
        val stdout = process.inputStream.readBytes().toString(StandardCharsets.UTF_8).trim()
        val stderr = process.errorStream.readBytes().toString(StandardCharsets.UTF_8).trim()
        val exitCode = process.waitFor()
        if (exitCode != 0 && allowSilentFailure && stderr.isEmpty()) return ""
        check(exitCode == 0) { stderr.ifBlank { "Secure OS credential storage failed." } }
        check(allowEmpty || stdout.isNotEmpty()) { "Secure OS credential storage returned no key." }
        return stdout
    }

    // Windows PowerShell 5.1 does not load System.Security (ProtectedData) by default.
    private const val WINDOWS_PROTECT = """
        Add-Type -AssemblyName System.Security
        ${'$'}raw = [Convert]::FromBase64String([Console]::In.ReadToEnd().Trim())
        ${'$'}entropy = [Text.Encoding]::UTF8.GetBytes('dev.kaiterm.jvm.local-settings.v1')
        ${'$'}value = [Security.Cryptography.ProtectedData]::Protect(${'$'}raw, ${'$'}entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        [Console]::Out.Write([Convert]::ToBase64String(${'$'}value))
    """
    private const val WINDOWS_UNPROTECT = """
        Add-Type -AssemblyName System.Security
        ${'$'}raw = [Convert]::FromBase64String([Console]::In.ReadToEnd().Trim())
        ${'$'}entropy = [Text.Encoding]::UTF8.GetBytes('dev.kaiterm.jvm.local-settings.v1')
        ${'$'}value = [Security.Cryptography.ProtectedData]::Unprotect(${'$'}raw, ${'$'}entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        [Console]::Out.Write([Convert]::ToBase64String(${'$'}value))
    """
}
