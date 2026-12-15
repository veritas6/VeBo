package com.weiboreopen.app.ui.settings

import com.weiboreopen.core.FontScale
import com.weiboreopen.core.LineSpacing
import com.weiboreopen.core.ReaderPreferences
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleBackup
import com.weiboreopen.core.engine.MuteRuleType.BLOCKED_USER
import com.weiboreopen.core.engine.MuteRuleType.KEYWORD
import com.weiboreopen.core.engine.MuteRuleType.SOURCE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPreferencesTest {
    @Test
    fun sourceAndBlacklistHaveDistinctValidatedCategories() {
        val empty = SettingsUiState()
        val state =
            empty
                .withAddedMuteRule(MuteRule("source", SOURCE, "  网页客户端  "))
                .withAddedMuteRule(MuteRule("blocked", BLOCKED_USER, " 12345 "))

        assertEquals(listOf("网页客户端", "12345"), state.muteRules.map { it.pattern })
        assertEquals(listOf(SOURCE), RuleCategory.Source.types)
        assertEquals(listOf(BLOCKED_USER), RuleCategory.BlockedUser.types)
        assertNotNull(state.muteRuleInputError(SOURCE, "网页客户端"))
        assertNotNull(state.muteRuleInputError(SOURCE, "客户端\n第二行"))
        assertNotNull(state.muteRuleInputError(BLOCKED_USER, "1a2"))
        assertNotNull(state.muteRuleInputError(BLOCKED_USER, "１２３"))
        assertNotNull(state.muteRuleInputError(BLOCKED_USER, "12345"))
        assertNull(state.muteRuleInputError(KEYWORD, "12345"))
    }

    @Test
    fun backupRoundTripPreservesRuleIdentityAndEnabledState() {
        val state =
            SettingsUiState(
                muteRules =
                    listOf(
                        MuteRule("source", SOURCE, "客户端", enabled = false, createdAtMs = 123L),
                        MuteRule("blocked", BLOCKED_USER, "12345", createdAtMs = 456L),
                    ),
            )
        val json = MuteRuleBackup.exportJson(state.muteRules)
        val imported = validateMuteRuleBackup(json).getOrThrow()
        assertEquals(state.muteRules, imported)
        assertEquals(imported, SettingsUiState().copy(muteRules = imported).muteRules)
        assertEquals(json, SettingsAction.ImportMuteRules(json).json)
    }

    @Test
    fun backupRejectsMalformedJsonInvalidPatternsAndConflictingIds() {
        assertTrue(validateMuteRuleBackup("not json").isFailure)
        val invalid = listOf(MuteRule("bad", BLOCKED_USER, "nickname"))
        assertTrue(validateMuteRuleBackup(MuteRuleBackup.exportJson(invalid)).isFailure)
        val conflicting = listOf(MuteRule("same", KEYWORD, "one"), MuteRule("same", SOURCE, "two"))
        assertTrue(validateMuteRuleBackup(MuteRuleBackup.exportJson(conflicting)).isFailure)
        val mixed = listOf(MuteRule("existing", KEYWORD, "replacement"), MuteRule("bad", SOURCE, "  "))
        assertTrue(validateMuteRuleBackup(MuteRuleBackup.exportJson(mixed)).isFailure)
    }

    @Test
    fun composeButtonCanBeHiddenAndRestoredWithoutChangingOtherPreferences() {
        val initial = ReaderPreferences(fabOnLeft = true, hideSubscriptionMessages = true)
        val hidden = SettingsAction.SetComposeButtonHidden(true).applyToReaderPreferences(initial)
        assertEquals(initial.copy(hideComposeButton = true), hidden)
        assertEquals(initial, SettingsAction.SetFabOnLeft(true).applyToReaderPreferences(hidden))
    }

    @Test
    fun readerActionsUpdateOnlyTheirOwnPreference() {
        val initial = SettingsUiState().readerPreferences.copy(hideSubscriptionMessages = true)
        val actions =
            listOf(
                SettingsAction.ChangeFontScale(FontScale.ExtraLarge),
                SettingsAction.ChangeLineSpacing(LineSpacing.Relaxed),
                SettingsAction.SetFabOnLeft(true),
                SettingsAction.SetLongPressToLike(true),
            )
        val updated = actions.fold(initial) { prefs, action -> action.applyToReaderPreferences(prefs) }
        assertEquals(ReaderPreferences(FontScale.ExtraLarge, LineSpacing.Relaxed, true, true, true), updated)
        assertSame(updated, SettingsAction.OpenAccountManager.applyToReaderPreferences(updated))
        assertEquals(ReaderPreferences(), SettingsUiState().readerPreferences)
        assertTrue(SettingsUiState().accounts.isEmpty())
        assertNull(SettingsUiState().activeAccountName)
    }
}
