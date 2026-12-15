package com.weiboreopen.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginWebCleanupTest {
    @Test
    fun `successful login clears WebView data after verified save once`() =
        runBlocking {
            val steps = mutableListOf<String>()
            val cleanup = LoginWebCleanup { steps += "cleared" }
            val saved =
                cleanup.afterVerifiedSave {
                    steps += "verified"
                    true
                }
            assertTrue(saved)
            cleanup.clear()
            assertEquals(listOf("verified", "cleared"), steps)
        }

    @Test
    fun `failed save keeps the login page available until the user cancels`() =
        runBlocking {
            var cleared = 0
            val cleanup = LoginWebCleanup { cleared++ }
            assertFalse(cleanup.afterVerifiedSave { false })
            assertEquals(0, cleared)
            cleanup.clear()
            cleanup.clear()
            assertEquals(1, cleared)
        }

    @Test
    fun `release clears WebView data even before a session is available`() {
        var cleared = false
        LoginWebCleanup { cleared = true }.clear()
        assertTrue(cleared)
    }

    @Test
    fun `cold start cleans WebView when upgraded or when a prior login was interrupted`() {
        assertTrue(shouldCleanWebLoginData(cleanedOnce = false, loginDirty = false, hasWebViewDir = true))
        assertFalse(shouldCleanWebLoginData(cleanedOnce = false, loginDirty = false, hasWebViewDir = false))
        assertFalse(shouldCleanWebLoginData(cleanedOnce = true, loginDirty = false, hasWebViewDir = true))
        assertTrue(shouldCleanWebLoginData(cleanedOnce = true, loginDirty = true, hasWebViewDir = true))
        assertTrue(shouldCleanWebLoginData(cleanedOnce = true, loginDirty = true, hasWebViewDir = false))
    }

    @Test
    fun `login page loads only after dirty marker commit succeeds`() {
        var loaded = 0
        assertFalse(openLoginPageIfMarked(markDirty = { false }, load = { loaded++ }))
        assertEquals(0, loaded)
        assertTrue(openLoginPageIfMarked(markDirty = { true }, load = { loaded++ }))
        assertEquals(1, loaded)
    }
}
