package com.weiboreopen.app

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.weiboreopen.app.ui.settings.ProjectCommand
import com.weiboreopen.app.ui.settings.ProjectUi
import com.weiboreopen.core.ProjectLinks

internal class ProjectModel(
    app: Application,
) : AndroidViewModel(app) {
    val communityPrompt = CommunityPromptStore(app)
    var downloads: ProjectDownloads = GitHubDownloads(app)
}

internal class ProjectSettings(
    val ui: ProjectUi,
    val dispatch: (ProjectCommand) -> Unit,
)

@Composable
internal fun rememberProjectSettings(
    app: AppWorkspace,
    state: M0State,
): ProjectSettings {
    val activity = LocalActivity.current as ComponentActivity
    val project = remember(activity) { ViewModelProvider(activity)[ProjectModel::class.java] }
    val model = app.model
    val enabled = ProjectLinks.enabled && !model.isFixtureAccountTrial && !model.startupTrial.active
    val active = LocalHomePageActive.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val exposed by rememberUpdatedState(active && enabled)
    val updates =
        remember(app, lifecycle) {
            ProjectUpdates(scope, project.downloads, ApkInstallLauncher(app.context), app::notice) {
                exposed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
        }
    DisposableEffect(updates, lifecycle) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) updates.permissionChanged()
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            updates.dismiss()
        }
    }
    val available by project.communityPrompt.available.collectAsState()
    val update by updates.ui.collectAsState()
    val ui = update.copy(enabled = enabled, active = active, invite = enabled && available && state.loggedIn)
    return ProjectSettings(ui) { command ->
        if (enabled) app.projectAction(command, updates, project.communityPrompt)
    }
}

private fun AppWorkspace.projectAction(
    command: ProjectCommand,
    updates: ProjectUpdates,
    prompt: CommunityPromptStore,
) {
    if (model.isFixtureAccountTrial || model.startupTrial.active || !ProjectLinks.enabled) return
    when (command) {
        ProjectCommand.DismissInvite, ProjectCommand.SeenInvite -> prompt.dismiss()
        ProjectCommand.SupportInvite -> {
            prompt.dismiss()
            openLink(ProjectLinks.REPO_URL, preferExternalApp = true)
        }
        ProjectCommand.Repository -> openLink(ProjectLinks.REPO_URL, preferExternalApp = true)
        ProjectCommand.Issues -> openLink(ProjectLinks.ISSUES_URL, preferExternalApp = true)
        ProjectCommand.Releases -> openLink(updates.page, preferExternalApp = true)
        ProjectCommand.Check -> updates.check()
        ProjectCommand.Download -> updates.download()
        ProjectCommand.Cancel, ProjectCommand.Dismiss -> updates.dismiss()
        ProjectCommand.Authorize -> updates.authorize()
        ProjectCommand.Install -> updates.install()
    }
}
