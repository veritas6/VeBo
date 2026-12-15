package com.weiboreopen.app

import com.weiboreopen.core.ReadingNeighborTrial

/** Used only during a forced, isolated Debug fixture launch. */
internal data class FixtureReadOptions(
    val dmUnavailable: Boolean = false,
    val readFailure: String? = null,
    val messageReadId: String? = null,
    val dmReadStage: String? = null,
    val muteComparison: Boolean = false,
    val storageId: String? = null,
    val readingBc: Boolean = false,
    val readingBCalibrated: Boolean = false,
    val profileRelations: Boolean = false,
    val detailPages: Boolean = false,
    val readingTimeOrder: Boolean = false,
    val accountTrial: Boolean = false,
    val startupTrial: Boolean = false,
) {
    val holdsReadingNeighbor: Boolean
        get() = readingBc && !readingTimeOrder && readFailure == "reading-neighbor-held"

    val readingNeighborTrial: ReadingNeighborTrial?
        get() = if (holdsReadingNeighbor) ReadingNeighborTrial.fromStorageId(storageId) else null

    fun storageScope(isolated: Boolean): String? =
        persistentFixtureScope(isolated, storageId)?.let { if (startupTrial) "loopback-startup-$storageId" else it }
}

internal fun persistentFixtureScope(
    isolated: Boolean,
    trialId: String?,
): String? =
    trialId
        ?.takeIf { BuildConfig.DEBUG && isolated && fixtureStorageIdPattern.matches(it) }
        ?.let { "loopback-isolated-$it" }

private val fixtureStorageIdPattern = Regex("[0-9a-f]{32}")
