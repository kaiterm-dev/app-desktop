package dev.kaiterm.desktop

import dev.kaiterm.shared.ssh.HostKeyChecking
import dev.kaiterm.shared.ssh.HostKeyPrompt
import dev.kaiterm.shared.ssh.HostKeyStorage
import dev.kaiterm.shared.ssh.KnownHostsTrust
import dev.kaiterm.shared.ssh.HostKeyVerifier
import dev.kaiterm.shared.ssh.hostKeyId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

/** Trusted fingerprints in a JSON file (`host:port` to fingerprint), written through a temporary file so a crash can't truncate it. */
internal class JsonFileHostKeyStorage(private val file: Path) : HostKeyStorage {
    private val lock = Any()
    private val keys: MutableMap<String, String> = load()

    override fun fingerprint(host: String, port: Int): String? = synchronized(lock) { keys[hostKeyId(host, port)] }

    override fun save(host: String, port: Int, fingerprint: String): Unit = synchronized(lock) {
        keys[hostKeyId(host, port)] = fingerprint
        Files.createDirectories(file.parent)
        val temporary = file.resolveSibling(file.fileName.toString() + ".tmp")
        Files.writeString(temporary, JsonObject(keys.mapValues { JsonPrimitive(it.value) }).toString())
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
    }

    // Keys saved by older versions kept the host's case; fold them to the shared identity.
    private fun load(): MutableMap<String, String> = runCatching {
        Json.parseToJsonElement(Files.readString(file)).jsonObject
            .mapNotNull { (id, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { id.lowercase() to it } }
            .toMap(LinkedHashMap())
    }.getOrElse { LinkedHashMap() }
}

/** The shared host key decision over a JSON file on disk; [prompt] is the dialog. */
internal class HostKeyStore(file: Path, prompt: HostKeyPrompt) {
    private val verifier = HostKeyVerifier(JsonFileHostKeyStorage(file), prompt)
    suspend fun verify(host: String, port: Int, fingerprint: String, mode: String = "ask"): Boolean =
        verifier.verify(host, port, fingerprint, HostKeyChecking.parse(mode))
}

/** Plain Swing dialogs, so they follow the app's light/dark look-and-feel like the other prompts. */
internal object SwingHostKeyPrompt : HostKeyPrompt {
    override suspend fun trustNew(host: String, port: Int, fingerprint: String): Boolean = onEventThread {
        JOptionPane.showConfirmDialog(
            null,
            "The authenticity of \"$host\" (port $port) can't be established.\n\nFingerprint: $fingerprint\n\nTrust it and continue connecting?",
            "Unknown host", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE
        ) == JOptionPane.YES_OPTION
    }

    override suspend fun trustChanged(host: String, port: Int, saved: String, presented: String): Boolean = onEventThread {
        val options = arrayOf("Cancel", "Replace and connect")
        JOptionPane.showOptionDialog(
            null,
            "WARNING: THE KEY FOR \"$host\" (port $port) HAS CHANGED.\n\nSomeone may be intercepting your connection, or the server was reinstalled.\n\n" +
                "Saved:      $saved\nPresented: $presented\n\nReplace the saved key and connect anyway?",
            "Host key changed", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]
        ) == 1
    }

    private fun onEventThread(show: () -> Boolean): Boolean {
        if (SwingUtilities.isEventDispatchThread()) return show()
        var result = false
        SwingUtilities.invokeAndWait { result = show() }
        return result
    }
}

/** The app-wide verifier, opened on the config directory at startup. */
internal object HostKeys {
    @Volatile private var verifier: HostKeyVerifier? = null

    fun init(configDirectory: Path) {
        verifier = HostKeyVerifier(JsonFileHostKeyStorage(configDirectory.resolve("known_hosts.json")), SwingHostKeyPrompt)
    }

    fun verifier(): HostKeyVerifier = checkNotNull(verifier) { "Host key storage is not initialised." }

    /** An OpenSSH known_hosts file whose matching keys are trusted without asking (a blank path trusts nothing). */
    val knownHosts: KnownHostsTrust = { file, host, port, fingerprint -> file.isNotBlank() && OpenSshKnownHosts.trusts(file, host, port, fingerprint) }
}
