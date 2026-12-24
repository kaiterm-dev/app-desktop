package dev.kaiterm.desktop

import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenSshKnownHostsTest {
    private val blob = ByteArray(40) { it.toByte() }
    private val other = ByteArray(40) { (it + 1).toByte() }
    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02x".format(it) }
    private fun file(vararg lines: String) = Files.createTempFile("kh", "").also { Files.writeString(it, lines.joinToString("\n")) }.toString()

    @Test
    fun matchesPlainBracketedWildcardAndHashedEntries() {
        val salt = ByteArray(20) { 7 }
        val hashed = "|1|${b64(salt)}|" + b64(Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(salt, "HmacSHA1")) }.doFinal("secret.example.com".toByteArray()))
        val f = file(
            "# comment", "plain.example.com ssh-ed25519 ${b64(blob)} me", "[alt.example.com]:2222 ssh-rsa ${b64(blob)}",
            "*.corp.example.com,!bad.corp.example.com ssh-ed25519 ${b64(blob)}", "$hashed ssh-ed25519 ${b64(blob)}"
        )
        val fp = fingerprint(blob)
        assertTrue(OpenSshKnownHosts.trusts(f, "plain.example.com", 22, fp))
        assertTrue(OpenSshKnownHosts.trusts(f, "alt.example.com", 2222, fp))
        assertFalse(OpenSshKnownHosts.trusts(f, "alt.example.com", 22, fp))
        assertTrue(OpenSshKnownHosts.trusts(f, "a.corp.example.com", 22, fp))
        assertFalse(OpenSshKnownHosts.trusts(f, "bad.corp.example.com", 22, fp))
        assertTrue(OpenSshKnownHosts.trusts(f, "secret.example.com", 22, fp))
    }

    @Test
    fun aDifferentKeyMissingFileOrRevokedMarkerIsNotTrusted() {
        val f = file("h ssh-ed25519 ${b64(blob)}", "@revoked r ssh-ed25519 ${b64(blob)}")
        assertFalse(OpenSshKnownHosts.trusts(f, "h", 22, fingerprint(other)))
        assertFalse(OpenSshKnownHosts.trusts(f, "r", 22, fingerprint(blob)))
        assertFalse(OpenSshKnownHosts.trusts("/nonexistent/known_hosts", "h", 22, fingerprint(blob)))
    }
}
