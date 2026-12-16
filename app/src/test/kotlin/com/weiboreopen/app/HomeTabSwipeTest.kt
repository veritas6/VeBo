package com.weiboreopen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeTabSwipeTest {
    @Test
    fun movesOneVisibleTabAtATimeWithoutWrapping() {
        val tabs = visiblePrimaryTabs(hideHotTab = false)
        assertNull(adjacentTab(tabs, HomeTab.Feed, 100f))
        assertEquals(HomeTab.Messages, adjacentTab(tabs, HomeTab.Feed, -100f))
        assertEquals(HomeTab.Feed, adjacentTab(tabs, HomeTab.Messages, 100f))
        assertEquals(HomeTab.Discover, adjacentTab(tabs, HomeTab.Messages, -100f))
        assertEquals(HomeTab.Messages, adjacentTab(tabs, HomeTab.Discover, 100f))
        assertNull(adjacentTab(tabs, HomeTab.Discover, -100f))
    }

    @Test
    fun hiddenAndSecondaryTabsNeverBecomeSwipeDestinationsOrOrigins() {
        val tabs = visiblePrimaryTabs(hideHotTab = true)
        assertNull(adjacentTab(tabs, HomeTab.Messages, -100f))
        assertEquals(HomeTab.Feed, adjacentTab(tabs, HomeTab.Messages, 100f))
        for (tab in listOf(HomeTab.Discover, HomeTab.Profile, HomeTab.Settings)) {
            assertNull(adjacentTab(tabs, tab, -100f))
            assertNull(adjacentTab(tabs, tab, 100f))
        }
    }

    @Test
    fun slowDragsNeedDistanceAndFastReversalsCancel() {
        assertFalse(commitTabSwipe(0.1f, 0f))
        assertTrue(commitTabSwipe(0.35f, 0f))
        assertTrue(commitTabSwipe(0.15f, 1400f))
        assertFalse(commitTabSwipe(0.01f, 1400f))
        assertFalse(commitTabSwipe(0.4f, -1400f))
    }
}
