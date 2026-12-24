package dev.kaiterm.desktop

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal fun replaceFolderPrefix(path: String, source: String, target: String): String {
    val normalized = path.trim('/')
    val from = source.trim('/')
    val to = target.trim('/')
    return when {
        normalized == from -> to
        normalized.startsWith("$from/") -> "$to/${normalized.removePrefix("$from/")}".trim('/')
        else -> normalized
    }
}

internal fun renameFolderInDocument(document: JsonObject, source: String, target: String): JsonObject {
    fun replace(path: String) = replaceFolderPrefix(path, source, target)
    val connections = (document["connections"] as? JsonArray).orEmpty().map { value ->
        val connection = value as? JsonObject ?: return@map value
        JsonObject(connection + ("folder" to JsonPrimitive(replace(connection["folder"]?.jsonPrimitive?.contentOrNull.orEmpty()))))
    }
    val clusters = (document["clusters"] as? JsonArray).orEmpty().map { value ->
        val cluster = value as? JsonObject ?: return@map value
        JsonObject(cluster + ("folder_paths" to JsonArray((cluster["folder_paths"] as? JsonArray).orEmpty().map { JsonPrimitive(replace(it.jsonPrimitive.contentOrNull.orEmpty())) })))
    }
    val config = document["config"] as? JsonObject ?: JsonObject(emptyMap())
    val runbooks = (config["runbooks"] as? JsonArray).orEmpty().map { value ->
        val runbook = value as? JsonObject ?: return@map value
        JsonObject(runbook + ("folder_paths" to JsonArray((runbook["folder_paths"] as? JsonArray).orEmpty().map { JsonPrimitive(replace(it.jsonPrimitive.contentOrNull.orEmpty())) })))
    }
    return JsonObject(document + mapOf(
        "connections" to JsonArray(connections),
        "clusters" to JsonArray(clusters),
        "config" to JsonObject(config + ("runbooks" to JsonArray(runbooks)))
    ))
}

internal fun moveConnectionsInDocument(document: JsonObject, uuids: Set<String>, folder: String): JsonObject = JsonObject(document + (
    "connections" to JsonArray((document["connections"] as? JsonArray).orEmpty().map { value ->
        val connection = value as? JsonObject ?: return@map value
        if (connection["uuid"]?.jsonPrimitive?.contentOrNull !in uuids) value else JsonObject(connection + ("folder" to JsonPrimitive(folder)))
    })
))
