package com.weiboreopen.app.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.Playback
import com.weiboreopen.core.VideoTracks
import com.weiboreopen.core.isMediaPlaybackDenied
import java.util.concurrent.ExecutionException

private fun Playback.shortEdge(): Int? = listOfNotNull(width, height).minOrNull()?.takeIf { it > 0 }

internal fun Playback.videoQualityLabel(): String = shortEdge()?.let { "${it}P" }.orEmpty()

internal fun videoQualityChoices(
    variants: List<Playback>,
    current: Playback,
): List<Playback> =
    (listOf(current) + variants)
        .filter { it.shortEdge() != null }
        .distinctBy { it.shortEdge() }
        .sortedByDescending { it.shortEdge() }

/** Per clip. Only use audio from another measured rendition of this same clip. */
internal class VideoQualities {
    private val inspected = mutableSetOf<String>()
    private var verified by mutableStateOf(emptyList<Playback>())
    private val silent = mutableSetOf<String>()
    private var denied = false
    var lastAudible: Playback? = null
        private set

    fun playing(
        source: Playback,
        audible: Boolean,
    ) {
        inspected += source.url
        if (!audible) silent += source.url
        if (audible && source.url !in silent) lastAudible = source
        verified = verified.filterNot { it.url == source.url } + source
    }

    fun reject(source: Playback) {
        inspected += source.url
        verified = verified.filterNot { it.url == source.url }
    }

    fun audioFor(source: Playback): String? =
        if (source.url in silent) {
            lastAudible?.url ?: verified.firstOrNull { it.url !in silent }?.url
        } else {
            null
        }

    fun measured(current: Playback): Playback? = verified.find { it.url == current.url }

    fun choices(current: Playback): List<Playback> {
        val active = verified.firstOrNull { it.url == current.url } ?: verified.firstOrNull() ?: return emptyList()
        return videoQualityChoices(verified, active)
    }

    suspend fun probe(
        variants: List<Playback>,
        inspect: suspend (Playback) -> VideoTracks?,
    ) {
        for (source in variants.distinctBy { it.url }.filterNot { it.url in inspected }) {
            if (denied) break
            val result =
                try {
                    inspect(source)
                } catch (error: ExecutionException) {
                    denied = error.isMediaPlaybackDenied()
                    null
                }
            if (inspected.add(source.url) && result != null) {
                if (!result.hasAudio) silent += source.url
                verified = verified + result.source
            }
        }
    }
}
