package com.weiboreopen.app

import java.io.File

/** The debug launcher never takes its scope or fixture stage from an external intent. */
class StartupTrialActivity : MainActivity() {
    override val isStartupTrialEntry: Boolean = true

    override fun readStartupTrialOptions(): FixtureReadOptions? =
        runCatching { File(noBackupFilesDir, "startup-trial-launch").readLines() }
            .getOrNull()
            ?.let(::startupTrialOptions)
}

internal fun startupTrialOptions(lines: List<String>): FixtureReadOptions? {
    val id = lines.getOrNull(0)
    val stage = lines.getOrNull(1)
    val valid =
        lines.size == 2 &&
            persistentFixtureScope(true, id) != null &&
            stage in setOf("start-refresh-seed", "start-refresh-new", "start-refresh-reject")
    return if (valid) FixtureReadOptions(readFailure = stage, storageId = id, startupTrial = true) else null
}
