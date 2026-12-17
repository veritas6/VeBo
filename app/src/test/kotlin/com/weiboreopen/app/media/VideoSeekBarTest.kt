package com.weiboreopen.app.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoSeekBarTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun portraitLocksOnDownAndCommitsOnceOutside() = verifyDrag(true)

    @Test
    fun landscapeLocksOnDownAndCommitsOnceOutside() = verifyDrag(false)

    private fun verifyDrag(compact: Boolean) {
        var preview = -1f
        val commits = mutableListOf<Float>()
        compose.setContent {
            VideoSeekBar(0.5f, { preview = it }, { if (it) commits.add(preview) }, true, compact = compact)
        }
        val bar = compose.onNodeWithContentDescription("播放进度")
        bar.assertHeightIsEqualTo(if (compact) 88.dp else 72.dp)
        bar.performTouchInput { down(Offset(1f, 1f)) }
        compose.runOnIdle {
            assertEquals(0f, preview)
            assertTrue(commits.isEmpty())
        }
        bar.performTouchInput { moveTo(Offset(width.toFloat(), -height.toFloat())) }
        compose.runOnIdle {
            assertEquals(1f, preview)
            assertTrue(commits.isEmpty())
        }
        bar.performTouchInput { up() }
        bar.performTouchInput {
            down(Offset(width - 1f, height - 1f))
            moveTo(Offset(0f, height * 2f))
            up()
        }
        bar.performTouchInput {
            down(center)
            cancel()
        }
        compose.runOnIdle { assertEquals(listOf(1f, 0f), commits) }
    }
}
