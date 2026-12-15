package com.weiboreopen.core.engine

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
    val parsed = normalizedUrl.toHttpUrl()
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
        "weibo_$pathHash"
    }
}

internal fun mediaNames(
    stem: String,
    kind: MediaKind,
): List<String> =
    extensionMimeTypes
        .filterValues { it.startsWith(kind.defaultMimeType.substringBefore('/') + "/") }
        .keys
        .map { "$stem.$it" }
