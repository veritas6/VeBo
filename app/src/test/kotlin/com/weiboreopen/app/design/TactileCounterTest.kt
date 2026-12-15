package com.weiboreopen.app.design

import org.junit.Assert.assertEquals
import org.junit.Test

class TactileCounterTest {
    @Test
    fun keepsExactCountsBelowTenThousand() {
        assertEquals("0", formatTactileCount(0))
        assertEquals("9999", formatTactileCount(9_999))
        assertEquals("-9999", formatTactileCount(-9_999))
    }

    @Test
    fun roundsToTenthsAndDropsTrailingZero() {
        assertEquals("1万", formatTactileCount(10_000))
        assertEquals("1.2万", formatTactileCount(12_000))
        assertEquals("1.2万", formatTactileCount(12_499))
        assertEquals("1.3万", formatTactileCount(12_500))
        assertEquals("-1.3万", formatTactileCount(-12_500))
        assertEquals("2万", formatTactileCount(19_500))
    }

    @Test
    fun switchesToYiWithoutRoundingPastTheUnitBoundary() {
        assertEquals("9999.9万", formatTactileCount(99_999_499))
        assertEquals("1亿", formatTactileCount(99_999_500))
        assertEquals("1.5亿", formatTactileCount(150_000_000))
        assertEquals("-1亿", formatTactileCount(-100_000_000))
    }

    @Test
    fun formatsTheWholeLongRangeWithoutOverflow() {
        assertEquals("92233720368.5亿", formatTactileCount(Long.MAX_VALUE))
        assertEquals("-92233720368.5亿", formatTactileCount(Long.MIN_VALUE))
    }
}
