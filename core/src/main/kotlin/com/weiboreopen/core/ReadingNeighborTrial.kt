package com.weiboreopen.core

/** Exact URL query and release query for one isolated Debug neighbor-preview trial. */
class ReadingNeighborTrial private constructor(
    val id: String?,
) {
    val previewQuery: String = if (id == null) "reading=8103" else "reading=8103&trial=$id"
    val releaseQuery: String = if (id == null) "" else "trial=$id"

    companion object {
        private val idPattern = Regex("[0-9a-f]{32}")

        fun fromStorageId(id: String?): ReadingNeighborTrial? =
            if (id == null || idPattern.matches(id)) ReadingNeighborTrial(id) else null
    }
}
