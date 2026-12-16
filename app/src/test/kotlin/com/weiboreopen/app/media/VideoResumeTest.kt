package com.weiboreopen.app.media

import com.weiboreopen.core.Playback
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoResumeTest {
    @Test
    fun resumeIsScopedAndCompletedClipsRestart() {
        val context = RuntimeEnvironment.getApplication()
        val clips = listOf("first", null, null)
        val original = VideoResume(context, "one:post", clips)
        original.save(0, 1234, 6000, ended = false, force = true)
        original.save(1, 3456, 6000, ended = false, force = true)
        val reopened = VideoResume(context, "one:post", clips)
        assertEquals(1234L, reopened.position(0))
        assertEquals(3456L, reopened.position(1))
        assertEquals(0L, reopened.position(2))
        assertEquals(0L, VideoResume(context, "two:post", clips).position(0))
        reopened.save(0, 5999, 6000, ended = true, force = false)
        assertEquals(0L, original.position(0))
        assertEquals(3456L, original.position(1))
    }

    @Test
    fun qualitiesAreUniqueSortedAndKeepTheActiveSource() {
        val variants =
            listOf(720, 2160, 1080, 720, 180, 1440, 1080, 720).mapIndexed { i, height ->
                Playback("https://example.invalid/$i", "${height}P", null, height)
            }
        val active = variants.last()
        val choices = videoQualityChoices(variants, active)
        assertEquals(listOf(2160, 1440, 1080, 720, 180), choices.map { it.height })
        assertEquals(active, choices.single { it.height == 720 })
    }
}
