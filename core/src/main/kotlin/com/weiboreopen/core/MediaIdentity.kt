package com.weiboreopen.core

private fun String.mediaKey(): String =
    substringBefore('?').substringBefore('#').removePrefix("https://").removePrefix("http://")

internal fun List<String>.resolveRefresh(
    clip: Int,
    fresh: List<String>,
): String? {
    val key = getOrNull(clip)?.mediaKey()?.takeIf(String::isNotBlank) ?: return null
    return if (size == 1) fresh.singleOrNull() else fresh.singleOrNull { it.mediaKey() == key }
}

/** Only a unique match within the same post can replace the selected medium. */
fun PostMedia.Video.refreshedIn(videos: List<PostMedia.Video>): PostMedia.Video? {
    val id = objectId?.takeIf(String::isNotBlank)
    val image = cover?.mediaKey()?.takeIf(String::isNotBlank)
    val paths = variants.map { it.url.mediaKey() }.filter(String::isNotBlank).toSet()
    return videos.singleOrNull { candidate ->
        when {
            id != null -> candidate.objectId == id
            image != null -> candidate.cover?.mediaKey() == image
            else -> candidate.variants.any { it.url.mediaKey() in paths }
        }
    }
}

internal fun PostMedia.Picture.refreshedIn(pictures: List<PostMedia.Picture>): PostMedia.Picture? =
    pictures.singleOrNull { url.isNotBlank() && it.url.mediaKey() == url.mediaKey() }

fun PostMedia.Video.rendition(prior: Playback): Playback? =
    variants.singleOrNull { it.url.mediaKey() == prior.url.mediaKey() }
        ?: variants.singleOrNull {
            it.quality == prior.quality && it.height == prior.height && (prior.quality != null || prior.height != null)
        }
