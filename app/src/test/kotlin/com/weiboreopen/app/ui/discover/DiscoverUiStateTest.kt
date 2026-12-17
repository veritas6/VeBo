package com.weiboreopen.app.ui.discover

import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.app.ui.components.contrastRatio
import com.weiboreopen.app.ui.components.searchOutlineColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverUiStateTest {
    @Test
    fun submittingARecentTermPromotesItAndRemovesCaseVariants() {
        val original = DiscoverUiState(recentSearches = listOf("城市散步", " Compose ", "compose", " "))
        val state = original.beginSearch("  COMPOSE  ")

        assertEquals("COMPOSE", state.query)
        assertEquals("COMPOSE", state.visibleSearchQuery)
        assertEquals(listOf("COMPOSE", "城市散步"), state.recentSearches)
        assertEquals(listOf("城市散步", " Compose ", "compose", " "), original.recentSearches)
    }

    @Test
    fun historyKeepsTheTenMostRecentDistinctTerms() {
        val state = (1..15).fold(DiscoverUiState()) { previous, number -> previous.beginSearch("词$number") }

        assertEquals((15 downTo 6).map { "词$it" }, state.recentSearches)
    }

    @Test
    fun retryOnUsersTabStartsOnlyUserSearch() {
        val previous = DiscoverUiState(searchTab = SearchResultTab.Users, searchNeedsVerification = true)
        val state = previous.beginSearch("测试")
        assertTrue(state.usersSearching)
        assertEquals(false, state.searching)
        assertEquals(false, state.searchNeedsVerification)
    }

    @Test
    fun blankSearchDoesNotChangeState() {
        val state = DiscoverUiState().beginSearch("相机")

        assertSame(state, state.beginSearch(" \t\n"))
    }

    @Test
    fun editingHidesResultsFromThePreviousQueryUntilSubmission() {
        val previous = DiscoverUiState().beginSearch("相机").copy(searching = false, searchError = "加载失败")
        val editing = previous.copy(query = "单反")
        val searching = editing.beginSearch(editing.query)

        assertNull(editing.visibleSearchQuery)
        assertNull(previous.copy(query = "").visibleSearchQuery)
        assertEquals("单反", searching.visibleSearchQuery)
        assertTrue(searching.searching)
        assertNull(searching.searchError)
        assertTrue(searching.searchResults.isEmpty())
    }

    @Test
    fun hotTopicHeatUsesTheSharedFormatterAndOmitsMissingOrNegativeValues() {
        assertEquals("9999", HotTopicRow.fromHeat(1, "城市散步", 9_999).heatText)
        assertEquals("1.2万", HotTopicRow.fromHeat(2, "海边", 12_345, "热").heatText)
        assertEquals("1亿", HotTopicRow.fromHeat(3, "跑步", 99_999_500).heatText)
        assertEquals("热", HotTopicRow.fromHeat(2, "海边", 12_345, "热").badgeText)
        assertNull(HotTopicRow.fromHeat(4, "晚霞", null).heatText)
        assertNull(HotTopicRow.fromHeat(5, "骑行", -1).heatText)
    }

    @Test
    fun searchFieldBordersMeetThreeToOneInBothPalettes() {
        for (colors in listOf(WeiboColors.Light, WeiboColors.Dark)) {
            assertTrue(contrastRatio(searchOutlineColor(colors), colors.surface) >= 3f)
            assertTrue(contrastRatio(searchOutlineColor(colors), colors.surfaceElevated) >= 3f)
            assertTrue(contrastRatio(colors.accent, colors.surface) >= 3f)
            assertTrue(contrastRatio(colors.accent, colors.surfaceElevated) >= 3f)
            val stronger = colors.copy(borderStrong = colors.textPrimary)
            assertEquals(stronger.borderStrong, searchOutlineColor(stronger))
        }
    }
}
