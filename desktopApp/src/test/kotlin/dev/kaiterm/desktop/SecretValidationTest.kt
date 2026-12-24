package dev.kaiterm.desktop

import dev.kaiterm.shared.secrets.isBlankSecret
import dev.kaiterm.shared.secrets.slugifySecret
import dev.kaiterm.shared.secrets.uniqueSecretSlug
import dev.kaiterm.shared.secrets.validateSecrets
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SecretValidationTest {
    private fun secret(vararg pairs: Pair<String, String>): JsonObject =
        JsonObject(pairs.associate { (key, value) -> key to JsonPrimitive(value) })

    @Test
    fun blankRowIsSkipped() {
        assertNull(validateSecrets(listOf(secret())))
    }

    @Test
    fun requiresLabelThenSlug() {
        assertEquals("\"Secret #1\" needs a label.", validateSecrets(listOf(secret("user" to "root"))))
        assertEquals("\"db\" needs a slug.", validateSecrets(listOf(secret("label" to "db"))))
    }

    @Test
    fun rejectsDuplicateSlugs() {
        val rows = listOf(
            secret("label" to "a", "slug" to "shared", "type" to "password", "password" to "x"),
            secret("label" to "b", "slug" to "shared", "type" to "password", "password" to "y")
        )
        assertEquals("Secret slugs need to be unique: \"shared\" is used more than once.", validateSecrets(rows))
    }

    @Test
    fun perTypeRequirements() {
        assertEquals("\"p\" needs a password.", validateSecrets(listOf(secret("label" to "p", "slug" to "p", "type" to "password"))))
        assertEquals("\"k\" needs key material.", validateSecrets(listOf(secret("label" to "k", "slug" to "k", "type" to "login_key"))))
        assertEquals(
            "\"cert\" needs a PEM certificate.",
            validateSecrets(listOf(secret("label" to "cert", "slug" to "cert", "type" to "tls_certificate", "public_key" to "not-a-cert")))
        )
        assertEquals(
            "\"agent\" needs a username, public key, or fingerprint.",
            validateSecrets(listOf(secret("label" to "agent", "slug" to "agent", "type" to "ssh_agent")))
        )
    }

    @Test
    fun identifiesBlankPlaceholderRows() {
        assertEquals(true, isBlankSecret(secret()))
        assertEquals(true, isBlankSecret(secret("type" to "password")))
        assertEquals(false, isBlankSecret(secret("label" to "x")))
    }

    @Test
    fun slugifyNormalizesToDashSeparatedLowercase() {
        assertEquals("prod-db-1", slugifySecret("Prod DB #1"))
        assertEquals("secret", slugifySecret("   "))
    }

    @Test
    fun uniqueSlugAvoidsExistingSlugs() {
        assertEquals("db", uniqueSecretSlug("db", emptySet()))
        assertEquals("db-2", uniqueSecretSlug("db", setOf("db")))
        assertEquals("db-3", uniqueSecretSlug("db", setOf("db", "db-2")))
    }

    @Test
    fun acceptsWellFormedSecrets() {
        val rows = listOf(
            secret("label" to "db", "slug" to "db", "type" to "password", "password" to "hunter2"),
            secret("label" to "ca", "slug" to "ca", "type" to "tls_certificate", "public_key" to "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----")
        )
        assertNull(validateSecrets(rows))
    }
}

class SecretSlugTest {
    private fun secret(label: String, slug: String) = kotlinx.serialization.json.buildJsonObject {
        put("label", kotlinx.serialization.json.JsonPrimitive(label)); put("slug", kotlinx.serialization.json.JsonPrimitive(slug))
    }
    private fun kotlinx.serialization.json.JsonObject.slug() = (this["slug"] as kotlinx.serialization.json.JsonPrimitive).content

    @Test
    fun slugFollowsTheLabelWhileItWasNeverEditedByHand() {
        var item = secret("", "")
        for (typed in listOf("P", "Pr", "Prod DB")) item = withAutoSlug(item, secret(typed, item.slug()), emptySet()).let { secret(typed, it.slug()) }
        kotlin.test.assertEquals("prod-db", item.slug())
        // clearing the label clears the slug again
        kotlin.test.assertEquals("", withAutoSlug(item, secret("", item.slug()), emptySet()).slug())
    }

    @Test
    fun aSlugEditedByHandIsLeftAlone() {
        kotlin.test.assertEquals("custom", withAutoSlug(secret("Prod", "custom"), secret("Production", "custom"), emptySet()).slug())
    }

    @Test
    fun theGeneratedSlugAvoidsOtherSecretsSlugs() {
        kotlin.test.assertEquals("prod-2", withAutoSlug(secret("", ""), secret("Prod", ""), setOf("prod")).slug())
    }
}
