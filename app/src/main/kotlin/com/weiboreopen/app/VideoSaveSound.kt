package com.weiboreopen.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import android.util.Log

internal fun notificationSoundAllowed(context: Context): Boolean =
    runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        val notifications = context.getSystemService(NotificationManager::class.java) ?: return false
        audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) > 0 &&
            notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrDefault(false)

/** One short, notification-stream sound, owned by the current video Activity. Main thread only. */
internal class VideoSaveSound(
    private val enabled: () -> Boolean,
    private val systemAllows: () -> Boolean,
    private val ownsSession: () -> Boolean,
    private val play: () -> Unit,
    private val release: () -> Unit,
    private val diagnostic: (String) -> Unit = {},
) : AutoCloseable {
    private var ready = false
    private var closed = false
    private var pending = 0

    fun completed(outcome: MediaSaveOutcome) {
        diagnostic("terminal=${outcome.name.lowercase()}")
        if (outcome != MediaSaveOutcome.New) return
        if (!allowed()) return
        if (ready) playOnce() else pending++
    }

    fun loaded(success: Boolean) {
        if (closed) return
        ready = success
        val count = pending
        pending = 0
        if (success) repeat(count) { playOnce() }
    }

    private fun allowed(): Boolean =
        when {
            closed || !ownsSession() -> false
            !enabled() -> false.also { diagnostic("decision=disabled") }
            !systemAllows() -> false.also { diagnostic("decision=system_silent") }
            else -> true
        }

    private fun playOnce() {
        if (!allowed()) return
        runCatching { play() }.onSuccess { diagnostic("decision=play") }
    }

    override fun close() {
        if (closed) return
        closed = true
        pending = 0
        runCatching { release() }
    }
}

private const val MAX_SOUND_STREAMS = 4

internal fun videoSaveSound(
    context: Context,
    binding: VideoSession,
): VideoSaveSound? =
    runCatching {
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        val pool =
            SoundPool
                .Builder()
                .setMaxStreams(MAX_SOUND_STREAMS)
                .setAudioAttributes(attributes)
                .build()
        var sample = 0
        val sound =
            VideoSaveSound(
                enabled = { binding.model.readerPreferences.value.mediaReading.videoSaveSound },
                systemAllows = { notificationSoundAllowed(context) },
                ownsSession = { VideoSessions.owns(binding) },
                play = { check(pool.play(sample, 1f, 1f, 1, 0, 1f) != 0) },
                release = pool::release,
                diagnostic = { event ->
                    if (BuildConfig.DEBUG && binding.source.accountScope.startsWith("loopback-isolated")) {
                        Log.d("WeiboFixture", "save_sound $event ms=${SystemClock.elapsedRealtime()}")
                    }
                },
            )
        runCatching {
            pool.setOnLoadCompleteListener { _, id, status ->
                if (id == sample) sound.loaded(status == 0)
            }
            sample = pool.load(context, R.raw.video_saved, 1)
            check(sample != 0)
            sound
        }.onFailure { sound.close() }.getOrThrow()
    }.getOrNull()
