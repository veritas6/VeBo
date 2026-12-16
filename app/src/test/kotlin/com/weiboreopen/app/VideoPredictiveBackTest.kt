package com.weiboreopen.app

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.weiboreopen.app.design.LocalReducedMotion
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoPredictiveBackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun progressFollowsSystemCancellationRestoresAndCommitClosesOnce() {
        val progress = Animatable(0f)
        var closes = 0
        compose.setContent {
            CompositionLocalProvider(LocalReducedMotion provides false) {
                VideoPredictiveBack(progress) { closes++ }
            }
        }
        val dispatcher = compose.activity.onBackPressedDispatcher
        val start = BackEventCompat(0f, 100f, 0f, BackEventCompat.EDGE_LEFT)
        val halfway = BackEventCompat(60f, 100f, 0.5f, BackEventCompat.EDGE_LEFT)
        compose.runOnIdle {
            dispatcher.dispatchOnBackStarted(start)
            dispatcher.dispatchOnBackProgressed(halfway)
        }
        compose.runOnIdle {
            assertEquals(0.5f, progress.value, 0.001f)
            dispatcher.dispatchOnBackCancelled()
        }
        compose.runOnIdle {
            assertEquals(0f, progress.value, 0f)
            assertEquals(0, closes)
            dispatcher.dispatchOnBackStarted(start)
            dispatcher.dispatchOnBackProgressed(halfway)
            dispatcher.onBackPressed()
        }
        compose.runOnIdle { assertEquals(1, closes) }
    }
}
