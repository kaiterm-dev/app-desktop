package dev.kaiterm.desktop

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowChromeLayoutTest {
    @Test
    fun sidebarAndControlsFollowAllFourLayouts() {
        assertEquals(WindowChromeLayout(0.dp, 104.dp, 6.dp), windowChromeLayout(sidebarOnRight = true, controlsOnLeft = true))
        assertEquals(WindowChromeLayout(42.dp, 104.dp, 6.dp), windowChromeLayout(sidebarOnRight = false, controlsOnLeft = true))
        assertEquals(WindowChromeLayout(0.dp, 6.dp, 104.dp), windowChromeLayout(sidebarOnRight = false, controlsOnLeft = false))
        assertEquals(WindowChromeLayout(42.dp, 6.dp, 104.dp), windowChromeLayout(sidebarOnRight = true, controlsOnLeft = false))
    }

    @Test
    fun tabsLeaveAWindowDragStripEvenWhenTheyOverflow() {
        val oneTab = tabStripSizing(400.dp, 1)
        assertEquals(TabStripSizing(132.dp, false), oneTab)

        val manyTabs = tabStripSizing(400.dp, 5)
        assertEquals(TabStripSizing(320.dp, true), manyTabs)
        assertTrue(400.dp - manyTabs.tabViewportWidth - 56.dp >= 24.dp)
    }

    @Test
    fun activeVisibleTabDoesNotNeedToScroll() {
        assertTrue(!activeTabNeedsScroll(1, listOf(0, 1, 2)))
        assertTrue(activeTabNeedsScroll(3, listOf(0, 1, 2)))
    }
}
