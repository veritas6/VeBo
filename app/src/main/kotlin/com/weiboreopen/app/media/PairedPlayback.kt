package com.weiboreopen.app.media

import com.weiboreopen.core.Playback
import com.weiboreopen.core.PlaybackUrls
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SingleExoPlayerManager
import com.weiboreopen.core.rendition

internal fun SingleExoPlayerManager.startPaired(
    source: Playback,
    audio: Playback,
    refresh: suspend () -> PostMedia.Video?,
) {
    playWithAudio(source.url, audio.url) {
        val clip = refresh() ?: return@playWithAudio null
        val video = clip.rendition(source) ?: return@playWithAudio null
        val sound = clip.rendition(audio) ?: return@playWithAudio null
        PlaybackUrls(video.url, sound.url).takeUnless { video.url == sound.url }
    }
}
