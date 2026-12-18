package com.weiboreopen.core

import android.content.Context
import android.media.MediaCodecList
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

@Immutable
data class PlaybackEvidence(
    val clip: Int = -1,
    val firstFrameMs: Long? = null,
    val decoder: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val failed: Boolean = false,
    val hardwareAccelerated: Boolean? = null,
    val recovering: Boolean = false,
    val videoOutputReady: Boolean = false,
) {
    val rendered: Boolean get() = firstFrameMs != null && decoder != null && minOf(width, height) > 0
}

@OptIn(UnstableApi::class)
class SingleExoPlayerManager(
    context: Context,
    loopbackOrigin: String?,
    userAgent: () -> String,
) {
    private val mutableEvidence = MutableStateFlow(PlaybackEvidence())
    private var startedMs = 0L
    private var playlist = emptyList<String>()
    private val codecTypes by lazy {
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.associate { it.name to it.isHardwareAccelerated }
    }
    private var generation = 0L
    private var refreshUrls: (suspend () -> List<String>)? = null
    private var recovery = VideoUrlRecovery()
    private var refreshJob: Job? = null
    private var videoOutput: Surface? = null
    private val window =
        androidx.media3.common.Timeline
            .Window()

    val evidence = mutableEvidence.asStateFlow()
    var playbackSessionId = 0L
        private set
    private val mediaSource by lazy {
        val http =
            OkHttpClient
                .Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(SinaRefererInterceptor(userAgent, loopbackOrigin, followMediaRedirects = true))
                .build()
        val dataSource = OkHttpDataSource.Factory(http).setDefaultRequestProperties(mapOf("Referer" to WEIBO_HOME))
        DefaultMediaSourceFactory(dataSource).setLoadErrorHandlingPolicy(MediaLoadErrorPolicy)
    }
    val probe by lazy { VideoTrackProbe(context.applicationContext, mediaSource) }
    private val playerInstance =
        lazy {
            ExoPlayer
                .Builder(context)
                .setMediaSourceFactory(mediaSource)
                .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .apply {
                    addAnalyticsListener(PlayerEvidenceListener())
                    addListener(PlaybackFailureListener())
                }
        }
    val player: Player get() = playerInstance.value

    fun attachVideoOutput(surface: Surface) {
        videoOutput = surface
        mutableEvidence.value = mutableEvidence.value.copy(videoOutputReady = false)
        player.setVideoSurface(surface)
    }

    fun detachVideoOutput(surface: Surface) {
        if (videoOutput !== surface) return
        videoOutput = null
        mutableEvidence.value = mutableEvidence.value.copy(videoOutputReady = false)
        player.clearVideoSurface(surface)
    }

    fun play(
        urls: List<String>,
        clip: Int = 0,
    ) = play(urls, clip, null)

    fun play(
        urls: List<String>,
        clip: Int,
        refreshUrls: (suspend () -> List<String>)?,
    ) {
        playbackSessionId++
        playlist = urls.toList()
        this.refreshUrls = refreshUrls
        select(clip)
    }

    fun select(clip: Int) {
        refreshJob?.cancel()
        recovery = VideoUrlRecovery()
        startClip(clip)
    }

    fun playWithAudio(
        video: String,
        audio: String,
    ) {
        playbackSessionId++
        refreshJob?.cancel()
        refreshUrls = null
        playlist = listOf(video)
        recovery = VideoUrlRecovery()
        startClip(0, audio = audio)
    }

    private fun startClip(
        clip: Int,
        position: Long = 0,
        playWhenReady: Boolean = true,
        audio: String? = null,
    ) {
        val url = playlist.getOrNull(clip) ?: return
        generation++
        startedMs = SystemClock.elapsedRealtime()
        mutableEvidence.value = PlaybackEvidence(clip = clip)
        player.stop()
        val item =
            MediaItem
                .Builder()
                .setUri(url)
                .setMediaId(generation.toString())
                .build()
        if (audio == null) {
            player.setMediaItem(item, position)
        } else {
            val picture = FilteringMediaSource(mediaSource.createMediaSource(item), C.TRACK_TYPE_VIDEO)
            val track = mediaSource.createMediaSource(MediaItem.fromUri(audio))
            val sound = FilteringMediaSource(track, C.TRACK_TYPE_AUDIO)
            playerInstance.value.setMediaSource(MergingMediaSource(true, picture, sound), position)
        }
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    val hasActiveMedia: Boolean get() = playlist.isNotEmpty() || refreshUrls != null

    fun pause() {
        if (playerInstance.isInitialized()) player.pause()
    }

    fun stop() {
        clearSessionBindings()
        if (playerInstance.isInitialized()) {
            player.stop()
            player.clearMediaItems()
        }
    }

    fun release() {
        clearSessionBindings()
        if (playerInstance.isInitialized()) {
            videoOutput?.let(::detachVideoOutput)
            player.stop()
            player.clearMediaItems()
            player.release()
        }
    }

    private fun clearSessionBindings() {
        generation++
        refreshJob?.cancel()
        refreshJob = null
        playlist = emptyList()
        refreshUrls = null
        recovery = VideoUrlRecovery()
        mutableEvidence.value = PlaybackEvidence()
    }

    private fun recoverVideo(error: PlaybackException) {
        val refresh = refreshUrls
        val clip = mutableEvidence.value.clip
        val expiredUrl = playlist.getOrNull(clip)
        val allowSameUrl = parseLivePhotoWrapper(expiredUrl) != null && error.isSignedRedirectMediaFailure()
        if (refresh == null || !recovery.start(error.mediaHttpStatus(), error.isSignedMediaFailure(), allowSameUrl)) {
            reportFailure()
            return
        }
        val failedGeneration = generation
        val position = player.currentPosition
        mutableEvidence.value = mutableEvidence.value.copy(recovering = true, videoOutputReady = false)
        refreshJob =
            CoroutineScope(Dispatchers.Main).launch {
                val fresh = runCatching { refresh() }.getOrDefault(emptyList())
                currentCoroutineContext().ensureActive()
                if (generation != failedGeneration ||
                    player.currentMediaItem?.mediaId != failedGeneration.toString()
                ) {
                    return@launch
                }
                if (recovery.replacement(fresh, clip, expiredUrl) == null) {
                    reportFailure()
                } else {
                    playlist = fresh.toList()
                    startClip(clip, position, player.playWhenReady)
                }
            }
    }

    private fun reportFailure() {
        mutableEvidence.value = mutableEvidence.value.copy(failed = true, recovering = false, videoOutputReady = false)
    }

    private inner class PlaybackFailureListener : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (player.currentMediaItem?.mediaId == generation.toString() && player.playerError === error) {
                recoverVideo(error)
            }
        }
    }

    private fun active(event: AnalyticsListener.EventTime): Boolean =
        !event.timeline.isEmpty &&
            event.timeline
                .getWindow(event.windowIndex, window)
                .mediaItem.mediaId == generation.toString()

    private inner class PlayerEvidenceListener : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            if (active(eventTime)) {
                mutableEvidence.value =
                    mutableEvidence.value.copy(
                        decoder = decoderName,
                        hardwareAccelerated = codecTypes[decoderName],
                    )
            }
        }

        override fun onVideoSizeChanged(
            eventTime: AnalyticsListener.EventTime,
            videoSize: VideoSize,
        ) {
            if (active(eventTime)) {
                mutableEvidence.value = mutableEvidence.value.copy(width = videoSize.width, height = videoSize.height)
            }
        }

        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            val prior = mutableEvidence.value
            if (!active(eventTime) || renderTimeMs < startedMs) return
            if (prior.recovering || prior.failed) return
            mutableEvidence.value =
                prior.copy(
                    firstFrameMs = prior.firstFrameMs ?: renderTimeMs - startedMs,
                    videoOutputReady = prior.videoOutputReady || output === videoOutput,
                )
        }
    }
}
