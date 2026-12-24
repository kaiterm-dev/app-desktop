package dev.kaiterm.desktop

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive

// Shared by every settings/config JsonObject reader in the app (previously reimplemented per file).
internal fun JsonObject.jsonStringOrDefault(key: String, fallback: String = ""): String =
    this[key]?.jsonPrimitive?.contentOrNull ?: fallback

internal fun JsonObject.jsonBooleanOrDefault(key: String, fallback: Boolean = false): Boolean =
    this[key]?.jsonPrimitive?.booleanOrNull ?: fallback

// Tolerates a whole number serialized as a JSON double (e.g. 30.0) instead of requiring a literal integer,
// since some config values round-trip through code that always writes JSON numbers as doubles.
internal fun JsonObject.jsonIntOrDefault(key: String, fallback: Int = 0): Int =
    this[key]?.jsonPrimitive?.doubleOrNull?.takeIf { it == it.toInt().toDouble() }?.toInt() ?: fallback
