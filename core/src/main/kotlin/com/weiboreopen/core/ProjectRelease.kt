package com.weiboreopen.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.math.BigInteger

object ProjectLinks {
    val enabled: Boolean get() = true
    const val REPO_URL = "https://github.com/veritas6/VeBo"
    const val RELEASES_URL = "$REPO_URL/releases"
    const val RELEASES_API_URL = "https://api.github.com/repos/veritas6/VeBo/releases/latest"
    const val ISSUES_URL = "$REPO_URL/issues"
}

@Serializable
data class ReleaseApk(
    val name: String,
    @SerialName("browser_download_url") val url: String,
    val size: Long? = null,
    val digest: String? = null,
)

data class ProjectRelease(
    val version: String,
    val name: String,
    val notes: String,
    val pageUrl: String,
    val apk: ReleaseApk?,
)

@Serializable
private data class ReleasePayload(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url") val page: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<ReleaseApk> = emptyList(),
)

private val releaseJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class RepositoryInfo(
    @SerialName("full_name") val name: String,
)

internal fun validateRepository(json: String) {
    val info =
        try {
            releaseJson.decodeFromString<RepositoryInfo>(json)
        } catch (error: SerializationException) {
            throw IOException("Invalid repository metadata", error)
        }
    if (!ProjectLinks.REPO_URL.endsWith("/${info.name}", ignoreCase = true) || info.name.count { it == '/' } != 1) {
        throw IOException("Unexpected repository")
    }
}

internal fun parseRelease(
    json: String,
    currentVersion: String,
    supportedAbis: List<String>,
): ProjectRelease? {
    val payload =
        try {
            releaseJson.decodeFromString<ReleasePayload>(json)
        } catch (error: SerializationException) {
            throw IOException("Invalid GitHub release", error)
        }
    val latest = payload.upgradeFrom(currentVersion) ?: return null
    return ProjectRelease(
        version = latest.number,
        name = payload.name?.takeIf(String::isNotBlank) ?: payload.tag,
        notes = payload.body.orEmpty(),
        pageUrl = payload.page?.takeIf(::isReleasePage) ?: ProjectLinks.RELEASES_URL,
        apk = selectApk(payload.assets, supportedAbis),
    )
}

private fun ReleasePayload.upgradeFrom(currentVersion: String): ReleaseVersion? {
    if (draft || prerelease) return null
    return ReleaseVersion(tag).takeIf { it.isUpgradeFrom(ReleaseVersion(currentVersion)) }
}

private const val MAX_TAG_LENGTH = 256
private const val NUMBER = "(?:0|[1-9][0-9]*)"
private const val IDENTIFIERS = "[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*"
private val versionPattern = Regex("[vV]?($NUMBER\\.$NUMBER\\.$NUMBER)(?:-($IDENTIFIERS))?(?:\\+$IDENTIFIERS)?")

private class ReleaseVersion(
    tag: String,
) {
    private val match =
        tag.takeIf { it.length <= MAX_TAG_LENGTH }?.let(versionPattern::matchEntire)
            ?: throw IOException("Invalid release version")
    val number = match.groupValues[1]
    private val components = number.split('.').map(::BigInteger)
    private val preview = match.groupValues[2].isNotEmpty()

    fun isUpgradeFrom(installed: ReleaseVersion): Boolean {
        if (preview) return false
        val difference = components.indices.firstOrNull { components[it] != installed.components[it] }
        return if (difference == null) installed.preview else components[difference] > installed.components[difference]
    }
}

private val abiNames =
    mapOf(
        "arm64-v8a" to listOf("arm64-v8a", "arm64", "aarch64"),
        "armeabi-v7a" to listOf("armeabi-v7a", "armv7a", "armv7", "arm32"),
        "armeabi" to listOf("armeabi"),
        "x86_64" to listOf("x86_64", "x86-64", "x64", "amd64"),
        "x86" to listOf("x86"),
        "riscv64" to listOf("riscv64"),
        "mips64" to listOf("mips64"),
        "mips" to listOf("mips"),
    )
private val abiPattern = Regex("(?<![a-z0-9])(${abiNames.values.flatten().joinToString("|")})(?![a-z0-9])")
private val universalPattern = Regex("(?<![a-z0-9])(?:universal|all|noarch)(?![a-z0-9])")

internal fun ReleaseApk.isCandidate(): Boolean =
    name.endsWith(".apk", ignoreCase = true) &&
        !name.contains("unsigned", ignoreCase = true) &&
        name.none { it == '/' || it == '\\' || it.isISOControl() } &&
        isReleaseDownload(url)

private fun selectApk(
    assets: List<ReleaseApk>,
    supportedAbis: List<String>,
): ReleaseApk? {
    val candidates = assets.filter(ReleaseApk::isCandidate)
    val variants = candidates.associateWith { abiPattern.find(it.name.lowercase())?.value }
    for (abi in supportedAbis) {
        val aliases = abiNames[abi].orEmpty()
        variants.entries.firstOrNull { it.value in aliases }?.let { return it.key }
    }
    val generic = candidates.filter { variants[it] == null }
    return generic.firstOrNull { universalPattern.containsMatchIn(it.name.lowercase()) } ?: generic.singleOrNull()
}
