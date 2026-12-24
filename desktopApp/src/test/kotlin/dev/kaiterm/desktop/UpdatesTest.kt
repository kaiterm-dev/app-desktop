package dev.kaiterm.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UpdatesTest {
    @Test
    fun comparesVersions() {
        assertTrue(compareVersions("v3.1.1", "3.1.0") > 0)
        assertTrue(compareVersions("3.2", "3.10") < 0)
        assertEquals(0, compareVersions("3.1", "3.1.0"))
    }

    @Test
    fun versionResourceIsLoaded() = assertTrue(appVersion.matches(Regex("""\d+\.\d+\.\d+""")) && appVersion != "0.0.0")
}
