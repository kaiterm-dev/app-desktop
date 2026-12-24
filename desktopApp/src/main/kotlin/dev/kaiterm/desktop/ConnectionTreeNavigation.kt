package dev.kaiterm.desktop

internal fun visibleTreeNavItems(connections: List<DesktopConnection>, closedFolders: Map<String, Boolean>, skipFolders: Boolean = false): List<String> {
    fun children(parent: String): List<String> = connections.mapNotNull { connection ->
        val folder = connection.folder.trim('/').takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (parent.isBlank()) folder.substringBefore('/')
        else if (folder.startsWith("$parent/")) folder.removePrefix("$parent/").substringBefore('/').let { "$parent/$it" }
        else null
    }.distinct().sortedBy { it.lowercase() }

    fun entries(folder: String) = connections.filter { it.folder.trim('/') == folder }.sortedBy { it.name.lowercase() }
    fun visit(folder: String): List<String> {
        val header = listOf("folder:$folder")
        if (closedFolders[folder] == true) return header
        return header + entries(folder).map { "connection:${it.uuid}" } + children(folder).flatMap(::visit)
    }

    val items = entries("").map { "connection:${it.uuid}" } + children("").flatMap(::visit)
    return if (skipFolders) items.filterNot { it.startsWith("folder:") } else items
}

internal fun visibleConnectionUuids(connections: List<DesktopConnection>, closedFolders: Map<String, Boolean>): List<String> =
    visibleTreeNavItems(connections, closedFolders, skipFolders = true).map { it.removePrefix("connection:") }

