package com.weiboreopen.app

import androidx.core.view.WindowCompat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivitySystemBarsTest {
    @Test
    fun appliesBothBarAppearancesAndRestoresThemOnFocus() {
        Robolectric.buildActivity(MainActivity::class.java).use { lifecycle ->
            val activity = lifecycle.get()
            val window = activity.window
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            activity.applySystemBars(dark = false)
            assertTrue(controller.isAppearanceLightStatusBars)
            assertTrue(controller.isAppearanceLightNavigationBars)
            assertFalse(window.isNavigationBarContrastEnforced)

            activity.setSystemBarsOverlay(dark = true)
            activity.onWindowFocusChanged(true)
            assertFalse(controller.isAppearanceLightStatusBars)
            assertFalse(controller.isAppearanceLightNavigationBars)
            activity.setSystemBarsOverlay(null)
            assertTrue(controller.isAppearanceLightStatusBars)
            assertTrue(controller.isAppearanceLightNavigationBars)

            activity.applySystemBars(dark = true)
            assertFalse(controller.isAppearanceLightStatusBars)
            assertFalse(controller.isAppearanceLightNavigationBars)

            activity.applySystemBars(dark = false)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            window.isNavigationBarContrastEnforced = true
            activity.onWindowFocusChanged(true)
            assertTrue(controller.isAppearanceLightStatusBars)
            assertTrue(controller.isAppearanceLightNavigationBars)
            assertFalse(window.isNavigationBarContrastEnforced)
        }
    }
}
