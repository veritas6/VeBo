package com.weiboreopen.app

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.media3.common.Player
import com.weiboreopen.core.SingleExoPlayerManager

internal val LocalPipPlaybackLifecycle = staticCompositionLocalOf<PipPlaybackLifecycle?> { null }

/** Visibility is not dismissal: a pinned Activity also stops when the display sleeps. */
internal class PipPlaybackLifecycle {
    var inPipMode by mutableStateOf(false)
        private set
    private var dismissed = false
    private var resumeSession: Long? = null
    var onDismiss: (() -> Unit)? = null
    private var stopped = false
    private var resumed = false
    private var awaitingExpansion = false

    /** A system exit from PiP after onStop is dismissal, not the screen-sleep path. */
    fun modeChanged(inPip: Boolean): Boolean {
        val leaving = inPipMode && !inPip
        inPipMode = inPip
        awaitingExpansion = leaving && !resumed
        return !dismissed && awaitingExpansion && stopped
    }

    fun resumed() {
        resumed = true
        awaitingExpansion = false
    }

    fun paused() {
        resumed = false
    }

    fun stopped(
        changingConfigurations: Boolean,
        manager: SingleExoPlayerManager,
    ): Boolean {
        if (changingConfigurations || dismissed) return false
        if (!stopped) {
            stopped = true
            resumeSession = null
            if (!awaitingExpansion && manager.hasActiveMedia) pauseForStop(manager)
        }
        return awaitingExpansion
    }

    private fun pauseForStop(manager: SingleExoPlayerManager) {
        val player = manager.player
        if (inPipMode && player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
            resumeSession = manager.playbackSessionId
        }
        manager.pause()
    }

    fun started(manager: SingleExoPlayerManager) {
        val session = resumeSession.takeIf { stopped }
        resumeSession = null
        stopped = false
        if (dismissed || session != manager.playbackSessionId || !manager.hasActiveMedia) return
        if (manager.player.playbackState != Player.STATE_ENDED && !manager.evidence.value.failed) manager.player.play()
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        resumeSession = null
        onDismiss?.invoke()
        onDismiss = null
    }
}

internal fun WeiboAppViewModel.reportPipPlayback(
    phase: String,
    includeIdle: Boolean = false,
): Boolean {
    val manager = initializedPlayer
    val isolated = BuildConfig.DEBUG && source.value?.accountScope == "loopback-isolated"
    if (!isolated || manager == null) return false
    return if (includeIdle || manager.hasActiveMedia) {
        val playback = manager.player
        Log.d(
            "WeiboPip",
            "phase=$phase ms=${SystemClock.elapsedRealtime()} active=${manager.hasActiveMedia} " +
                "playing=${playback.isPlaying} position_ms=${playback.currentPosition} state=${playback.playbackState}",
        )
        true
    } else {
        false
    }
}
