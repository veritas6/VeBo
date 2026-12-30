package com.weiboreopen.core

import com.weiboreopen.testing.Shrinkers
import com.weiboreopen.testing.forAll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PropertyTestHarnessTest {
    @Test
    fun shrinkStaysAtOriginalAssertion() {
        val failure =
            counterexample { value ->
                assertTrue(value > 0)
                assertTrue(value < 2)
            }
        assertTrue(failure.message, failure.message!!.endsWith("Shrunk input: 2"))
    }

    @Test
    fun shrinkAllowsChangingAssertionMessages() {
        val failure = counterexample { value -> assertEquals(0, value) }
        assertTrue(failure.message, failure.message!!.endsWith("Shrunk input: 1"))
    }

    private fun counterexample(property: (Int) -> Unit): AssertionError =
        assertThrows(AssertionError::class.java) {
            forAll("sites", 1L, generate = { 8 }, shrink = Shrinkers::shrinkInt, property = property)
        }
}
