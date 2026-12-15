package com.weiboreopen.app

import android.app.NotificationManager
import android.media.AudioManager
import com.weiboreopen.core.ReaderPreferencesStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VideoSaveSoundTest {
    @Test
    fun currentSystemSettingsDeterminePermission() {
        val app = RuntimeEnvironment.getApplication()
        val audio = requireNotNull(app.getSystemService(AudioManager::class.java))
        val notifications = requireNotNull(app.getSystemService(NotificationManager::class.java))
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 3, 0)
        assertTrue(notificationSoundAllowed(app))
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        assertFalse(notificationSoundAllowed(app))
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        assertFalse(notificationSoundAllowed(app))
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
        assertFalse(notificationSoundAllowed(app))
        audio.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 3, 0)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE)
        assertFalse(notificationSoundAllowed(app))
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        assertTrue(notificationSoundAllowed(app))
    }

    @Test
    fun disablingBeforeLoadDropsPendingAndDoesNotReplay() {
        var enabled = true
        var count = 0
        val sound = VideoSaveSound({ enabled }, { true }, { true }, { count++ }, {})
        sound.completed(MediaSaveOutcome.New)
        enabled = false
        sound.loaded(true)
        assertEquals(0, count)
        enabled = true
        sound.completed(MediaSaveOutcome.New)
        sound.completed(MediaSaveOutcome.Existing)
        sound.completed(MediaSaveOutcome.Failed)
        assertEquals(1, count)
        sound.completed(MediaSaveOutcome.New)
        assertEquals(2, count)
    }

    @Test
    fun closedOrReplacedSessionCannotPlayLateSound() {
        var owns = true
        var count = 0
        var releases = 0
        val sound = VideoSaveSound({ true }, { true }, { owns }, { count++ }, { releases++ })
        sound.completed(MediaSaveOutcome.New)
        owns = false
        sound.loaded(true)
        assertEquals(0, count)
        sound.close()
        sound.loaded(true)
        owns = true
        sound.completed(MediaSaveOutcome.New)
        sound.close()
        assertEquals(0, count)
        assertEquals(1, releases)
    }

    @Test
    fun preferenceSurvivesStoreReopenAndReadsAtCompletion() {
        val app = RuntimeEnvironment.getApplication()
        val store = ReaderPreferencesStore(app, "save_sound_test").awaitHydration()
        assertTrue(store.preferences.value.mediaReading.videoSaveSound)
        var count = 0
        val sound =
            VideoSaveSound({ store.preferences.value.mediaReading.videoSaveSound }, { true }, { true }, { count++ }, {})
        sound.loaded(true)
        store.update { it.copy(mediaReading = it.mediaReading.copy(videoSaveSound = false)) }
        assertFalse(
            ReaderPreferencesStore(app, "save_sound_test")
                .awaitHydration()
                .preferences.value.mediaReading.videoSaveSound,
        )
        sound.completed(MediaSaveOutcome.New)
        assertEquals(0, count)
        store.update { it.copy(mediaReading = it.mediaReading.copy(videoSaveSound = true)) }
        assertTrue(
            ReaderPreferencesStore(app, "save_sound_test")
                .awaitHydration()
                .preferences.value.mediaReading.videoSaveSound,
        )
        sound.completed(MediaSaveOutcome.New)
        assertEquals(1, count)
    }
}
