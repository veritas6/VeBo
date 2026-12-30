package com.weiboreopen.app.media

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.Playback
import com.weiboreopen.core.VideoTracks
import com.weiboreopen.core.isMediaPlaybackDenied
import java.util.concurrent.ExecutionException

private fun Playback.shortEdge(): Int? = listOfNotNull(width, height).minOrNull()?.takeIf { it > 0 }

private const val UHD_HEIGHT = 2160
private const val QHD_HEIGHT = 1440
private val pixelLabel = Regex("""(\d+)p(\d*)""", RegexOption.IGNORE_CASE)

internal fun Playback.videoQualityLabel(): String {
    val label = platformLabel ?: shortEdge()?.let { "${it}P" }.orEmpty()
    return pixelLabel.matchEntire(label)?.value?.uppercase() ?: label
}

private fun Playback.rank(): Int {
    val label = videoQualityLabel()
    val match = pixelLabel.matchEntire(label)
    return when (label.uppercase()) {
        "4K" -> UHD_HEIGHT
        "2K" -> QHD_HEIGHT
        else -> match?.groupValues?.get(1)?.toIntOrNull() ?: shortEdge() ?: 0
    }
}

internal fun videoQualityChoices(
    variants: List<Playback>,
    current: Playback,
): List<Playback> =
    (listOf(current) + variants)
        .filter { it.videoQualityLabel().isNotBlank() }
        .distinctBy { it.videoQualityLabel().lowercase() }
        .sortedByDescending { it.rank() }

/** Per clip. Only use audio from another measured rendition of this same clip. */
internal class VideoQualities(
    private val offered: List<Playback> = emptyList(),
) {
    private var rejected by mutableStateOf(emptySet<String>())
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
        rejected = rejected + source.url
        verified = verified.filterNot { it.url == source.url }
    }

    fun audioFor(source: Playback): String? = audioTrack(source)?.url

    fun audioTrack(source: Playback): Playback? =
        if (source.url in silent) {
            lastAudible ?: verified.firstOrNull { it.url !in silent }
        } else {
            null
        }

    fun measured(current: Playback): Playback? = verified.find { it.url == current.url }

    fun choices(current: Playback): List<Playback> {
        val available = (verified + offered).distinctBy { it.url }.filterNot { it.url in rejected }
        val active = available.find { it.url == current.url } ?: available.firstOrNull() ?: return emptyList()
        return videoQualityChoices(available, active)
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
