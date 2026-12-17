package com.weiboreopen.app.media

import com.weiboreopen.core.Playback
import com.weiboreopen.core.VideoTracks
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
            listOf(720, 2160, 1080, 720, 480, 180, 360, 4320, 1440, 1080, 720).mapIndexed { i, height ->
                Playback("https://example.invalid/$i", "${height}P", null, height)
            }
        val active = variants.last()
        val choices = videoQualityChoices(variants, active)
        assertEquals(listOf(4320, 2160, 1440, 1080, 720, 480, 360, 180), choices.map { it.height })
        assertEquals(active, choices.single { it.height == 720 })
        val labels = listOf("4320P", "2160P", "1440P", "1080P", "720P", "480P", "360P", "180P")
        assertEquals(labels, choices.map { it.videoQualityLabel() })
    }

    @Test
    fun platformOptionsSurviveTimeoutAndKeepDistinctNames() =
        kotlinx.coroutines.runBlocking {
            val labels = listOf("360P", "高清", "1080P", "1080P60", "4K")
            val variants = labels.map { Playback(it, it, null, null, it) }
            val catalog = VideoQualities(variants)
            catalog.probe(variants) { null }
            catalog.playing(variants.first().copy(width = 480, height = 270), true)
            assertEquals(labels.toSet(), catalog.choices(variants.first()).map { it.videoQualityLabel() }.toSet())
        }

    @Test
    fun probeRequiresAudibleTracksAndMeasuredDimensions() =
        kotlinx.coroutines.runBlocking {
            val variants = listOf(720, 1080, 1440, 360).map { Playback("url$it", "${it}P", null, it) }
            val catalog = VideoQualities()
            catalog.playing(variants.first(), true)
            val inspected = mutableListOf<String>()
            repeat(2) {
                catalog.probe(variants) {
                    inspected.add(it.url)
                    if (it.height == 1080) null else VideoTracks(it.copy(width = 480, height = 270), true)
                }
            }
            assertEquals(listOf("url1080", "url1440", "url360"), inspected)
            assertEquals(listOf("720P", "270P"), catalog.choices(variants.first()).map { it.videoQualityLabel() })
            catalog.playing(variants[1], false)
            assertEquals(variants.first(), catalog.lastAudible)
            assertEquals("url720", catalog.audioFor(variants[1]))
            assertEquals(null, catalog.audioFor(variants.first()))
        }
}
