package com.weiboreopen.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.weiboreopen.app.design.READ_CONTENT_ALPHA
import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.app.design.WeiboPalette
import com.weiboreopen.app.design.colors
import com.weiboreopen.app.ui.discover.DiscoverUiState
import com.weiboreopen.app.ui.discover.SearchResultTab
import com.weiboreopen.app.ui.settings.SettingsAction
import com.weiboreopen.app.ui.settings.ThemeMode
import com.weiboreopen.app.ui.settings.applyToReaderPreferences
import com.weiboreopen.core.ReaderPreferences
import com.weiboreopen.core.UserProfile
import com.weiboreopen.testing.Shrinkers
import com.weiboreopen.testing.forAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxAndAccountPropertyTest {
    @Test
    fun everySearchSurfaceKeepsTheLatestSpellingAndTenMostRecentDistinctTerms() {
        forAll(
            name = "BUG-073 search recency",
            seed = SEARCH_SEED,
            generate = { random ->
                List(SEARCH_COUNT) {
                    val index = random.nextInt(TERM_COUNT)
                    when {
                        index == 0 -> "  "
                        random.nextBoolean() -> "  词Ab$index "
                        else -> "\t词aB$index"
                    }
                }
            },
            shrink = { Shrinkers.shrinkList(it) },
        ) { inputs ->
            var hot = DiscoverUiState()
            var standalone = DiscoverUiState(hideSearchHotTopics = true, searchTab = SearchResultTab.Users)
            val latest = linkedMapOf<String, String>()
            for (input in inputs) {
                val term = input.trim()
                if (term.isNotEmpty()) {
                    latest.remove(term.lowercase())
                    latest[term.lowercase()] = term
                }
                hot = hot.beginSearch(input)
                standalone = standalone.beginSearch(input)
                val expected = latest.values.reversed().take(HISTORY_LIMIT)
                assertEquals(expected, hot.recentSearches)
                assertEquals(expected, standalone.recentSearches)
                assertEquals(latest.values.lastOrNull(), hot.visibleSearchQuery)
            }
        }
    }

    @Test
    fun historyMutationsStayWithTheirPeerAndAccount() {
        forAll(
            name = "BUG-064 independent account and peer revisions",
            seed = HISTORY_SEED,
            generate = { it.nextInt().toString() to it.nextLong().toString() },
        ) { (peer, id) ->
            val other = "other-$peer"
            val scope = messageReadScopeFor("account-$id", null)
            val alternate = messageReadScopeFor("account-$id-other", null)
            assertNotEquals(scope, alternate)
            val cache = MessageHistoryCache(Mutex())
            val before = cache.revision(peer)
            runBlocking { cache.commitMessageDeleted(peer, id) {} }
            assertEquals(setOf(id), cache.deletedMessages(peer))
            assertTrue(cache.deletedMessages(other).isEmpty())
            assertEquals(before, cache.revision(other))
            assertTrue(cache.revision(peer) > before)
            cache.recordSend(other)
            assertTrue(cache.hasSendSince(other, before))
            assertFalse(cache.hasSendSince(peer, before))
            runBlocking { cache.commitThreadDeleted(peer) {} }
            assertTrue(cache.hasThreadDeleteSince(peer, before))
            assertFalse(cache.hasThreadDeleteSince(other, before))
            assertTrue(cache.deletedMessages(peer).isEmpty())
        }
    }

    @Test
    fun unknownFollowDirectionNeverBecomesAnExplicitRelationship() {
        forAll(
            name = "BUG-077 profile direction",
            seed = RELATION_SEED,
            generate = { it.nextInt().toString() to it.nextBoolean() },
        ) { (id, blocked) ->
            val profile = UserProfile(id, "用户", followMe = true, blocked = blocked)
            val unknown = profile.toUi(isSelf = false)
            assertNull(unknown.isFollowing)
            assertNull(unknown.relationshipLabel)
            assertEquals(blocked, unknown.isBlocked)
            val mutual = profile.copy(following = true, specialFollow = true)
            assertEquals("互相关注", mutual.toUi(isSelf = false).relationshipLabel)
            assertEquals(true, mutual.toUi(isSelf = false).isSpecialFollow)
            assertNull(mutual.toUi(isSelf = true).relationshipLabel)
            val follower = profile.copy(following = false).toUi(isSelf = false)
            assertEquals("关注了你", follower.relationshipLabel)
        }
    }

    @Test
    fun composeVisibilityAndSideAreIndependentOfTabAndThemeSelection() {
        forAll(
            name = "BUG-128 compose button preferences",
            seed = COMPOSE_SEED,
            generate = { Triple(it.nextBoolean(), it.nextBoolean(), ThemeMode.entries.random(it)) },
        ) { (left, hideHot, theme) ->
            val original = ReaderPreferences(fabOnLeft = left, hideHotTab = hideHot)
            val hidden = SettingsAction.SetComposeButtonHidden(true).applyToReaderPreferences(original)
            assertEquals(original.copy(hideComposeButton = true), hidden)
            assertEquals(hidden, SettingsAction.ChangeTheme(theme).applyToReaderPreferences(hidden))
            assertEquals(theme, ThemeMode.valueOf(Appearance.valueOf(theme.name).name))
            val switched = SettingsAction.SetHotTabHidden(!hideHot).applyToReaderPreferences(hidden)
            assertTrue(switched.hideComposeButton)
            assertEquals(visiblePrimaryTabs(!hideHot), visiblePrimaryTabs(switched.hideHotTab))
            val restored = SettingsAction.SetFabOnLeft(!left).applyToReaderPreferences(switched)
            assertEquals(original.copy(fabOnLeft = !left, hideHotTab = !hideHot), restored)
        }
    }

    @Test
    fun paletteAndReadOpacityMaintainContrastOnEveryReadingSurface() {
        forAll(
            name = "BUG-128 theme contrast",
            seed = CONTRAST_SEED,
            generate = { WeiboPalette.entries.random(it) to it.nextBoolean() },
        ) { (palette, dark) ->
            val colors = WeiboPalette.fromStored(palette.name).colors(dark)
            assertEquals(if (dark) WeiboColors.Dark else WeiboColors.Light, colors)
            assertEquals(dark, colors.isDark)
            assertContrast(colors.textPrimary, colors.background, PRIMARY_MINIMUM)
            assertContrast(colors.textSecondary, colors.background, SECONDARY_MINIMUM)
            assertContrast(colors.onAccent, colors.accent, CONTROL_MINIMUM)
            assertContrast(colors.onDanger, colors.danger, CONTROL_MINIMUM)
            for (surface in listOf(colors.background, colors.surface, colors.surfaceElevated)) {
                val read = colors.textPrimary.copy(alpha = READ_CONTENT_ALPHA).compositeOver(surface)
                assertContrast(read, surface, READ_MINIMUM)
                assertContrast(colors.textSecondary, surface, CONTROL_MINIMUM)
                assertContrast(colors.textTertiary, surface, CONTROL_MINIMUM)
            }
        }
    }

    private fun assertContrast(
        foreground: Color,
        background: Color,
        minimum: Float,
    ) {
        val first = foreground.luminance() + LUMINANCE_OFFSET
        val second = background.luminance() + LUMINANCE_OFFSET
        val ratio = maxOf(first, second) / minOf(first, second)
        assertTrue("$foreground on $background has contrast $ratio below $minimum", ratio >= minimum)
    }

    private companion object {
        const val SEARCH_SEED = 7301L
        const val HISTORY_SEED = 6401L
        const val RELATION_SEED = 7701L
        const val COMPOSE_SEED = 12801L
        const val CONTRAST_SEED = 12802L
        const val SEARCH_COUNT = 32
        const val TERM_COUNT = 18
        const val HISTORY_LIMIT = 10
        const val LUMINANCE_OFFSET = 0.05f
        const val PRIMARY_MINIMUM = 12f
        const val SECONDARY_MINIMUM = 5.5f
        const val READ_MINIMUM = 7f
        const val CONTROL_MINIMUM = 4.5f
    }
}
