package com.weiboreopen.app.design

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.SpringSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeiboMotionTest {
    @Test
    fun normalMotionUsesTheDesignSprings() {
        assertEquals(SpringSpec<Float>(dampingRatio = 0.85f, stiffness = 700f), motionSpec(Motion.Snappy))
        assertEquals(SpringSpec<Float>(dampingRatio = 0.88f, stiffness = 420f), motionSpec(Motion.Standard))
        assertEquals(SpringSpec<Float>(dampingRatio = 0.82f, stiffness = 320f), motionSpec(Motion.Expressive))
        assertEquals(SpringSpec<Float>(dampingRatio = 0.90f, stiffness = 520f), motionSpec(Motion.Counter))
    }

    @Test
    fun reducedMotionSnapsSpatialTransformsAndShortensFades() {
        for (spring in listOf(Motion.Snappy, Motion.Standard, Motion.Expressive, Motion.Counter)) {
            assertEquals(SnapSpec<Float>(delay = 0), Motion.springOrSnap<Float>(spring, reducedMotion = true))
        }
        assertEquals(150, Motion.fadeOrReduced(reducedMotion = false).durationMillis)
        assertEquals(80, Motion.fadeOrReduced(reducedMotion = true).durationMillis)
    }

    @Test
    fun zeroAnimatorScaleEnablesReducedMotion() {
        assertTrue(isMotionReduced(0f))
        assertFalse(isMotionReduced(0.5f))
        assertFalse(isMotionReduced(1f))
    }

    private fun motionSpec(spring: WeiboSpring) = Motion.springOrSnap<Float>(spring, reducedMotion = false)
}
