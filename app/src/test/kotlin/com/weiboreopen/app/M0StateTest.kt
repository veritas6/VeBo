package com.weiboreopen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M0StateTest {
    @Test
    fun `local build starts offline and defers to system appearance`() {
        val state = M0State(online = false, hasFixtures = true)
        assertFalse(state.online)
        assertTrue(state.hasFixtures)
        assertEquals(Appearance.System, state.appearance)
        assertTrue(state.posts.isEmpty())
    }

    @Test
    fun `appearance offers three defined modes`() {
        assertEquals(listOf("跟随系统", "浅色", "深色"), Appearance.entries.map { it.title })
    }
}
