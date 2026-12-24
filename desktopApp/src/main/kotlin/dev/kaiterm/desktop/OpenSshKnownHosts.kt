package dev.kaiterm.desktop

import java.io.File
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Reads an OpenSSH known_hosts file (plain, wildcard and hashed host entries) to recognise keys the user already
 * trusts there. It only ever adds trust: a host missing from the file, or listed with a different key type, falls
 * back to KaiTerm's own host key store, because libssh2 can't ask the server for the key type the file holds.
 */
internal object OpenSshKnownHosts {
    /** True when [file] lists [host] (as `host` on port 22 or `[host]:port`) with a key whose SHA-256 fingerprint is [fingerprint] (hex pairs separated by colons). */
    fun trusts(file: String, host: String, port: Int, fingerprint: String): Boolean {
        val path = file.trim().let { if (it == "~" || it.startsWith("~/")) System.getProperty("user.home") + it.drop(1) else it }
        val lines = runCatching { File(path).readLines() }.getOrNull() ?: return false
        val names = if (port == 22) listOf(host, "[$host]:22") else listOf("[$host]:$port")
        var trusted = false
        for (raw in lines) {
            val fields = raw.trim().split(Regex("\\s+"))
            if (raw.isBlank() || raw.trimStart().startsWith("#") || fields.size < 3) continue
            val marker = fields[0].takeIf { it.startsWith("@") }
            if (marker == "@cert-authority") continue
            val offset = if (marker != null) 1 else 0
            if (fields.size < offset + 3 || !matches(fields[offset], names)) continue
            val blob = runCatching { Base64.getDecoder().decode(fields[offset + 2]) }.getOrNull() ?: continue
            if (fingerprintOf(blob) == fingerprint) {
                if (marker == "@revoked") return false
                trusted = true
            }
        }
        return trusted
    }

    private fun fingerprintOf(blob: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(blob).joinToString(":") { "%02x".format(it) }

    private fun matches(hostField: String, names: List<String>): Boolean {
        if (hostField.startsWith("|1|")) {
            val parts = hostField.split('|')
            if (parts.size != 4) return false
            val salt = runCatching { Base64.getDecoder().decode(parts[2]) }.getOrNull() ?: return false
            return names.any { name ->
                val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(salt, "HmacSHA1")) }
                Base64.getEncoder().encodeToString(mac.doFinal(name.toByteArray())) == parts[3]
            }
        }
        var matched = false
        for (pattern in hostField.split(',')) {
            val negated = pattern.startsWith("!")
            val glob = Regex(pattern.removePrefix("!").map { when (it) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(it.toString()) } }.joinToString(""), RegexOption.IGNORE_CASE)
            if (names.any(glob::matches)) { if (negated) return false else matched = true }
        }
        return matched
    }
}
