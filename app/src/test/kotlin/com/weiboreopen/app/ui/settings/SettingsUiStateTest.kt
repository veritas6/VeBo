package com.weiboreopen.app.ui.settings

import com.weiboreopen.core.engine.FeedSortOrder
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType.KEYWORD
import com.weiboreopen.core.engine.MuteRuleType.TOPIC
import com.weiboreopen.core.engine.MuteRuleType.USER_ID
import com.weiboreopen.core.engine.MuteRuleType.USER_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsUiStateTest {
    @Test
    fun defaultsFollowSystemAndEnableOldestFirstAndAdFiltering() {
        val state = SettingsUiState()

        assertEquals(ThemeMode.System, state.themeMode)
        assertEquals(FeedSortOrder.OldestFirst, state.defaultSortOrder)
        assertTrue(state.filterAds)
        assertFalse(state.showDebugProbeEntry)
    }

    @Test
    fun addingRulesNormalizesPatternsWithoutChangingTheOriginalSnapshot() {
        val empty = SettingsUiState()
        val state =
            empty
                .withAddedMuteRule(MuteRule("words", KEYWORD, "  Sponsored Post  "))
                .withAddedMuteRule(MuteRule("name", USER_NAME, " @示例用户 "))
                .withAddedMuteRule(MuteRule("id", USER_ID, " 12345 "))
                .withAddedMuteRule(MuteRule("topic", TOPIC, " # 城市散步 # "))

        assertTrue(empty.muteRules.isEmpty())
        assertEquals(listOf("Sponsored Post", "示例用户", "12345", "城市散步"), state.muteRules.map(MuteRule::pattern))
    }

    @Test
    fun detectsDuplicateRulesEvenWhenDisabledAndAllowsTheSamePatternUnderAnotherType() {
        val previous = MuteRule("old", TOPIC, " # Compose # ", enabled = false)
        val state = SettingsUiState(muteRules = listOf(previous))

        assertNotNull(state.muteRuleInputError(TOPIC, " compose "))
        assertSame(state, state.withAddedMuteRule(MuteRule("new", TOPIC, "#Compose#")))
        assertSame(state, state.withAddedMuteRule(MuteRule("old", KEYWORD, "other")))
        assertNull(state.muteRuleInputError(KEYWORD, "compose"))
        assertEquals(2, state.withAddedMuteRule(MuteRule("new", KEYWORD, "compose")).muteRules.size)
    }

    @Test
    fun rejectsBlankMultilineAndMalformedPatterns() {
        val state = SettingsUiState()
        val invalid =
            listOf(
                KEYWORD to "  ",
                KEYWORD to "第1行\n第2行",
                USER_NAME to "@",
                USER_ID to "12a",
                TOPIC to "#",
                TOPIC to "#话题",
            )

        for ((type, pattern) in invalid) {
            assertNotNull(state.muteRuleInputError(type, pattern))
            assertSame(state, state.withAddedMuteRule(MuteRule("candidate", type, pattern)))
        }
    }

    @Test
    fun affectsOnlyTheSelectedRuleAndCanRestoreItWithTheOriginalIdAndState() {
        val keep = MuteRule("keep", KEYWORD, "广告示例")
        val rule = MuteRule("change", TOPIC, "城市散步", createdAtMs = 123L)
        val initial = SettingsUiState(muteRules = listOf(keep, rule))
        val disabled = initial.withMuteRuleEnabled(rule.id, false)
        val removed = disabled.withoutMuteRule(rule.id)
        val restored = removed.withAddedMuteRule(disabled.muteRules.last())

        assertTrue(initial.muteRules.last().enabled)
        assertEquals(listOf(keep, rule.copy(enabled = false)), disabled.muteRules)
        assertEquals(listOf(keep), removed.muteRules)
        assertEquals(disabled, restored)
    }
}
