package dev.kaiterm.desktop

import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionTreeNavigationTest {
    @Test
    fun navigationUsesTheRenderedTreeOrder() {
        val connections = listOf(
            connection("third", "Alpha", "team"),
            connection("first", "Root A"),
            connection("fourth", "Beta", "team/child"),
            connection("second", "Root B")
        )

        assertEquals(listOf("first", "second", "third", "fourth"), visibleConnectionUuids(connections, emptyMap()))
        assertEquals(listOf("first", "second"), visibleConnectionUuids(connections, mapOf("team" to true)))
        assertEquals(listOf("first", "second", "third"), visibleConnectionUuids(connections, mapOf("team/child" to true)))
    }

    @Test
    fun filteredNavigationSkipsFolders() {
        val connections = listOf(
            connection("first", "First", "a/b"),
            connection("second", "Second", "c/d")
        )

        assertEquals(
            listOf("folder:a", "folder:a/b", "connection:first", "folder:c", "folder:c/d", "connection:second"),
            visibleTreeNavItems(connections, emptyMap())
        )
        assertEquals(listOf("connection:first", "connection:second"), visibleTreeNavItems(connections, emptyMap(), true))
    }

    private fun connection(uuid: String, name: String, folder: String = "") =
        DesktopConnection(uuid, name, "", folder, "ssh", buildJsonObject {})
}
