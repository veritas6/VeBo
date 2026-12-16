package com.weiboreopen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CommunityPromptPolicyTest {
    private val start = LocalDate.of(2026, 12, 1)
    private val week = 7L * 86_400_000L

    @Test
    fun daysOnlyAdvanceWhenLocalDateMovesForward() {
        val first = CommunityPromptPolicy().foreground(start)
        assertEquals(1, first.activeDays)
        assertEquals(first, first.foreground(start))
        assertEquals(first, first.foreground(start.minusDays(1)))
        val second = first.foreground(start.plusDays(5))
        assertEquals(2, second.activeDays)
        assertEquals(start.plusDays(5), second.lastActive)
    }

    @Test
    fun installationAgeLoginAndDismissalAreIndependentRequirements() {
        val two = CommunityPromptPolicy(2, start)
        val three = two.foreground(start.plusDays(2))
        assertFalse(two.eligible(true, week))
        assertFalse(three.eligible(true, week - 1))
        assertFalse(three.eligible(false, week))
        assertTrue(three.eligible(true, week))
        assertFalse(three.copy(dismissed = true).foreground(start.plusDays(3)).eligible(true, week))
    }
}
