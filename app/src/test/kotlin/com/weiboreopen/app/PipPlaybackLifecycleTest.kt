package com.weiboreopen.app

import android.content.Intent
import com.weiboreopen.app.media.OverlayPlayback
import com.weiboreopen.core.SingleExoPlayerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class PipPlaybackLifecycleTest {
    @Test
    fun screenSleepKeepsMediaAndWakeResumesSameSession() {
        val lifecycle = PipPlaybackLifecycle()
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1:1") { "test" }
        try {
            manager.play(listOf("http://127.0.0.1:1/media/test.mp4"))
            manager.player.seekTo(8_000L)
            val position = manager.player.currentPosition
            val media = manager.player.currentMediaItem
            val session = manager.playbackSessionId
            lifecycle.resumed()
            lifecycle.paused()
            assertFalse(lifecycle.modeChanged(true))
            assertFalse(lifecycle.stopped(false, manager))
            assertFalse(lifecycle.stopped(false, manager))
            assertTrue(manager.hasActiveMedia)
            assertEquals(media, manager.player.currentMediaItem)
            assertEquals(position, manager.player.currentPosition)
            assertFalse(manager.player.playWhenReady)
            lifecycle.started(manager)
            assertEquals(session, manager.playbackSessionId)
            assertEquals(media, manager.player.currentMediaItem)
            assertEquals(position, manager.player.currentPosition)
            assertTrue(manager.player.playWhenReady)
            manager.pause()
            lifecycle.started(manager)
            assertFalse(manager.player.playWhenReady)
            lifecycle.resumed()
            lifecycle.paused()
            assertFalse(lifecycle.modeChanged(false))
            lifecycle.resumed()
            assertTrue(manager.hasActiveMedia)
            assertFalse(lifecycle.stopped(false, manager))
            assertTrue(manager.hasActiveMedia)
        } finally {
            manager.release()
        }
    }

    @Test
    fun systemRemovalAfterStopRequestsDismissalWithoutCloseActionDelivery() {
        val lifecycle = PipPlaybackLifecycle()
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1:1") { "test" }
        try {
            manager.play(listOf("http://127.0.0.1:1/media/test.mp4"))
            lifecycle.resumed()
            lifecycle.paused()
            assertFalse(lifecycle.modeChanged(true))
            assertFalse(lifecycle.stopped(false, manager))
            assertTrue(manager.hasActiveMedia)
            assertTrue(lifecycle.modeChanged(false))
        } finally {
            manager.release()
        }
    }

    @Test
    fun systemRemovalBeforeStopRequestsDismissalButExpansionDoesNot() {
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1:1") { "test" }
        try {
            manager.play(listOf("http://127.0.0.1:1/media/test.mp4"))
            val removed = PipPlaybackLifecycle()
            removed.modeChanged(true)
            assertFalse(removed.modeChanged(false))
            assertTrue(removed.stopped(false, manager))

            val expanded = PipPlaybackLifecycle()
            expanded.modeChanged(true)
            assertFalse(expanded.modeChanged(false))
            expanded.resumed()
            assertTrue(manager.player.playWhenReady)
            expanded.paused()
            assertFalse(expanded.stopped(false, manager))
            assertTrue(manager.hasActiveMedia)

            val resumedFirst = PipPlaybackLifecycle()
            resumedFirst.modeChanged(true)
            resumedFirst.resumed()
            assertFalse(resumedFirst.modeChanged(false))
            resumedFirst.paused()
            assertFalse(resumedFirst.stopped(false, manager))
            assertTrue(manager.hasActiveMedia)
        } finally {
            manager.release()
        }
    }

    @Test
    fun explicitDismissalClearsMediaEvenWithoutStopAndCannotStopNextSession() {
        val lifecycle = PipPlaybackLifecycle()
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1:1") { "test" }
        val playback = OverlayPlayback(manager)
        try {
            playback.play("http://127.0.0.1:1/media/first.mp4")
            lifecycle.onDismiss = playback::close
            lifecycle.modeChanged(true)
            lifecycle.dismiss()
            assertFalse(manager.hasActiveMedia)
            assertNull(manager.player.currentMediaItem)
            manager.play(listOf("http://127.0.0.1:1/media/second.mp4"))
            val second = manager.player.currentMediaItem
            lifecycle.stopped(false, manager)
            lifecycle.dismiss()
            lifecycle.started(manager)
            assertEquals(second, manager.player.currentMediaItem)
            assertTrue(manager.player.playWhenReady)
        } finally {
            manager.release()
        }
    }

    @Test
    fun pausedVideoAndReplacedMediaAreNotResumedByWake() {
        val lifecycle = PipPlaybackLifecycle()
        val manager = SingleExoPlayerManager(RuntimeEnvironment.getApplication(), "http://127.0.0.1:1") { "test" }
        try {
            manager.play(listOf("http://127.0.0.1:1/media/first.mp4"))
            lifecycle.modeChanged(true)
            manager.pause()
            lifecycle.stopped(false, manager)
            lifecycle.started(manager)
            assertFalse(manager.player.playWhenReady)
            manager.player.play()
            lifecycle.stopped(false, manager)
            manager.play(listOf("http://127.0.0.1:1/media/second.mp4"))
            manager.pause()
            lifecycle.started(manager)
            assertFalse(manager.player.playWhenReady)
        } finally {
            manager.release()
        }
    }

    @Test
    fun orphanedActivityFinishesWithoutCreatingAnotherPlayerOrModel() {
        val application = RuntimeEnvironment.getApplication()
        val intent = Intent(application, VideoActivity::class.java).putExtra("video_ticket", "expired-process-ticket")
        val controller = Robolectric.buildActivity(VideoActivity::class.java, intent).create()
        try {
            assertTrue(controller.get().isFinishing)
        } finally {
            controller.destroy()
        }
    }
}
