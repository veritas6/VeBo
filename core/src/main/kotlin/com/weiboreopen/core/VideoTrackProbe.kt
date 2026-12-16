package com.weiboreopen.core

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MetadataRetriever
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private const val PROBE_SECONDS = 4L

data class VideoTracks(
    val source: Playback,
    val hasAudio: Boolean,
)

/** Read only the container's tracks through the same restricted transport as playback. */
@OptIn(UnstableApi::class)
class VideoTrackProbe internal constructor(
    private val context: Context,
    private val factory: MediaSource.Factory,
) {
    suspend fun inspect(source: Playback): VideoTracks? =
        runInterruptible(Dispatchers.IO) {
            val builder = MetadataRetriever.Builder(context, MediaItem.fromUri(source.url))
            builder.setMediaSourceFactory(factory).build().use { reader ->
                try {
                    reader.retrieveTrackGroups().get(PROBE_SECONDS, TimeUnit.SECONDS).videoTracks(source)
                } catch (error: ExecutionException) {
                    if (error.isMediaPlaybackDenied()) throw error
                    null
                } catch (_: TimeoutException) {
                    null
                }
            }
        }

    private fun TrackGroupArray.videoTracks(source: Playback): VideoTracks? {
        val groups = (0 until length).map { get(it) }
        val group = groups.singleOrNull { it.type == C.TRACK_TYPE_VIDEO }
        if (group == null || group.length != 1) return null
        val video = group.getFormat(0)
        val measured = source.copy(width = video.width, height = video.height)
        return VideoTracks(measured, groups.any { it.type == C.TRACK_TYPE_AUDIO })
            .takeIf { minOf(video.width, video.height) > 0 }
    }
}
