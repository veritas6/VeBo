package com.weiboreopen.core.engine

import com.weiboreopen.core.parseLivePhotoWrapper
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.MessageDigest

internal data class SavedMedia<T>(
    val uri: T,
    val displayName: String,
    val alreadyExisted: Boolean = false,
)

private const val HASH_STEM_LENGTH = 8
private const val SHORT_PATH_HASH_CHARS = 8

internal fun deterministicMediaStem(normalizedUrl: String): String {
    val identityUrl = parseLivePhotoWrapper(normalizedUrl)?.mediaUrl ?: normalizedUrl
    val parsed = identityUrl.toHttpUrl()
    val canonicalKey = "${parsed.host.lowercase()}${parsed.encodedPath}"
    val digest = MessageDigest.getInstance("SHA-256").digest(canonicalKey.toByteArray(Charsets.UTF_8))
    val pathHash = digest.take(HASH_STEM_LENGTH).joinToString("") { "%02x".format(it) }
    val pathName = parsed.pathSegments.last()
    val rawStem =
        pathName
            .substringBeforeLast('.')
            .replace(unsafeFilename, "_")
            .trim('.')
            .take((MAX_FILE_STEM_LENGTH - SHORT_PATH_HASH_CHARS - 1).coerceAtLeast(1))
    return if (rawStem.isNotBlank() && rawStem.any { it.isLetterOrDigit() }) {
        "${rawStem}_${pathHash.take(SHORT_PATH_HASH_CHARS)}"
    } else {
        "VeBo_$pathHash"
    }
}

// A named source (even VeBo.jpg) has an eight-character suffix, never the full fallback hash.
private val fallbackStem = Regex("VeBo_[0-9a-f]{16}")

internal fun mediaNames(
    stem: String,
    kind: MediaKind,
): List<String> {
    val type = kind.defaultMimeType.substringBefore('/') + "/"
    val extensions = extensionMimeTypes.filterValues { it.startsWith(type) }.keys
    val names = extensions.map { "$stem.$it" }
    if (!fallbackStem.matches(stem)) return names
    val legacy = "weibo_${stem.substringAfter('_')}"
    return names + extensions.map { "$legacy.$it" }
}
