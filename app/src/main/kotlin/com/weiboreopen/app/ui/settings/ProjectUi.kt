package com.weiboreopen.app.ui.settings

import androidx.compose.runtime.Immutable

enum class ProjectCommand {
    Repository,
    Issues,
    Check,
    Releases,
    Download,
    Cancel,
    Dismiss,
    Authorize,
    Install,
    DismissInvite,
    SupportInvite,
    SeenInvite,
}

enum class UpdatePhase { Idle, Checking, Current, Failed, Available, Downloading, DownloadFailed, Permission, Ready }

@Immutable
data class ProjectUi(
    val enabled: Boolean = true,
    val invite: Boolean = false,
    val active: Boolean = true,
    val phase: UpdatePhase = UpdatePhase.Idle,
    val version: String = "",
    val notes: String = "",
    val hasApk: Boolean = false,
    val downloaded: Long = 0,
    val total: Long? = null,
    val reason: String = "",
)
