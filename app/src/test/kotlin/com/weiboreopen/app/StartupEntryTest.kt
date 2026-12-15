package com.weiboreopen.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupEntryTest {
    @Test
    fun launcherEntryIsOncePerProcess() {
        val process = StartupEntry()
        assertTrue(process.claim(normalLauncher = true))
        assertFalse(process.claim(normalLauncher = true))
        assertTrue(StartupEntry().claim(normalLauncher = true))
    }

    @Test
    fun shareFirstCannotTurnIntoStartupRefresh() {
        val process = StartupEntry()
        assertFalse(process.claim(normalLauncher = false))
        assertFalse(process.claim(normalLauncher = true))
    }

    @Test
    fun disabledSourceCannotBeArmedAgain() {
        val initial = Any()
        val refresh = StartupRefresh<Any>()
        refresh.arm(initial, enabled = false)
        refresh.arm(initial, enabled = true)
        assertFalse(refresh.consume(initial))
    }

    @Test
    fun onlyInitialSourceMayConsumeOnce() {
        val initial = Any()
        val other = Any()
        val refresh = StartupRefresh<Any>()
        refresh.arm(initial, enabled = true)
        assertTrue(refresh.consume(initial))
        assertFalse(refresh.consume(initial))
        refresh.arm(other, enabled = true)
        assertFalse(refresh.consume(other))
    }

    @Test
    fun debugLauncherRequiresExactScopedStage() {
        val id = "a".repeat(32)
        assertNull(startupTrialOptions(emptyList()))
        assertNull(startupTrialOptions(listOf("../../ordinary", "start-refresh-new")))
        assertNull(startupTrialOptions(listOf(id, "unknown")))
        assertNull(startupTrialOptions(listOf(id, "start-refresh-seed", "extra")))
        val options = requireNotNull(startupTrialOptions(listOf(id, "start-refresh-new")))
        assertTrue(options.startupTrial)
        assertFalse(options.accountTrial)
    }

    @Test
    fun switchingAwayInvalidatesPendingTicket() {
        val initial = Any()
        val refresh = StartupRefresh<Any>()
        refresh.arm(initial, enabled = true)
        assertFalse(refresh.consume(Any()))
        assertFalse(refresh.consume(initial))
        val cancelled = StartupRefresh<Any>()
        cancelled.cancel()
        cancelled.arm(initial, enabled = true)
        assertFalse(cancelled.consume(initial))
    }
}
