package com.weiboreopen.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountDisplayProfileTest {
    @Test
    fun detectsPlaceholderNamesAccurately() {
        assertTrue(isPlaceholderAccountName(null))
        assertTrue(isPlaceholderAccountName(""))
        assertTrue(isPlaceholderAccountName(LEGACY_ACCOUNT_PLACEHOLDER))
        assertTrue(isPlaceholderAccountName(DEFAULT_ACCOUNT_FALLBACK))
        assertFalse(isPlaceholderAccountName("合成用户"))
    }

    @Test
    fun preferredDisplayNamePrioritizesResolvedThenExistingRealThenUid() {
        assertEquals("真实昵称", preferredAccountDisplayName("真实昵称", "当前账号", "123456"))
        assertEquals("旧昵称", preferredAccountDisplayName(null, "旧昵称", "123456"))
        assertEquals("微博 123456", preferredAccountDisplayName(null, "当前账号", "123456"))
        assertEquals(DEFAULT_ACCOUNT_FALLBACK, preferredAccountDisplayName(null, null, null))
    }
}
