package com.weiboreopen.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ComposeTestWaitsTest {
    @Test
    fun retriesOnlyMissingTargetAndRecordsCause() {
        val missing = AssertionError("No node found that matches text")
        var recorded: AssertionError? = null
        assertFalse(scrollAttempt({ recorded = it }) { throw missing })
        assertSame(missing, recorded)
    }

    @Test
    fun preservesTreeFailures() {
        val failure = IllegalStateException("broken tree")
        assertSame(failure, assertThrows(IllegalStateException::class.java) { scrollAttempt { throw failure } })
    }

    @Test
    fun preservesAmbiguousContainers() {
        val failure = AssertionError("Expected exactly one node but found 2")
        assertSame(failure, assertThrows(AssertionError::class.java) { scrollAttempt { throw failure } })
    }
}
