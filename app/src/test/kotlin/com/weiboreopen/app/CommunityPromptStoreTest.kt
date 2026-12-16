package com.weiboreopen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CommunityPromptStoreTest {
    @Test
    fun coldStartsCountOnceAndInvitationStaysDismissed() {
        val context = RuntimeEnvironment.getApplication()
        val date = LocalDate.of(2026, 12, 1)
        val week = 7L * 86_400_000L
        CommunityPromptStore(context).record(date, week)
        val store = CommunityPromptStore(context)
        store.record(date, week)
        store.record(date.plusDays(1), week)
        assertFalse(store.available.value)
        store.record(date.plusDays(2), week)
        assertTrue(store.available.value)
        store.dismiss()
        assertFalse(store.available.value)
        val next = CommunityPromptStore(context)
        next.record(date.plusDays(3), week)
        assertFalse(next.available.value)
        assertEquals(
            setOf("last_day", "days", "dismissed"),
            context.getSharedPreferences("community_prompt", 0).all.keys,
        )
    }
}
