package com.weiboreopen.app.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import kotlinx.coroutines.flow.first

internal const val PROJECT_INVITE_KEY = "project-invite"

@Composable
internal fun ObserveProjectInvite(
    project: ProjectUi,
    overview: Boolean,
    scroll: LazyListState,
    onAction: (SettingsAction) -> Unit,
) {
    // The overview stays composed below child pages, even when the row is in its viewport.
    val eligible by rememberUpdatedState(project.enabled && project.invite)
    val dispatch by rememberUpdatedState(onAction)
    if (eligible && project.active && overview) {
        val activity = LocalActivity.current
        var seen by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(scroll) {
            snapshotFlow { scroll.layoutInfo.visibleItemsInfo.any { it.key == PROJECT_INVITE_KEY } }.first { it }
            seen = true
        }
        DisposableEffect(activity) {
            onDispose {
                if (seen && eligible && activity?.isChangingConfigurations != true) {
                    dispatch(SettingsAction.Project(ProjectCommand.SeenInvite))
                }
            }
        }
    }
}

@Composable
internal fun ProjectInvite(
    onAction: (SettingsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val dismiss = { onAction(SettingsAction.Project(ProjectCommand.DismissInvite)) }
    Column(modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("喜欢 VeBo 吗？", Modifier.weight(1f), color = colors.textPrimary, style = WeiboTypography.titleMedium)
            SocialIconButton(SocialGlyph.Close, dismiss, label = "关闭邀请")
        }
        SettingsNote("如果它让你刷微博更舒服，欢迎去 GitHub 给项目点颗星。")
        Row(Modifier.fillMaxWidth().padding(vertical = WeiboSpacing.small)) {
            WeiboButton("不再提醒", dismiss, Modifier.weight(1f), WeiboButtonVariant.Ghost)
            WeiboButton(
                "去 GitHub ↗",
                { onAction(SettingsAction.Project(ProjectCommand.SupportInvite)) },
                Modifier.weight(1f),
                WeiboButtonVariant.Tonal,
            )
        }
    }
    WeiboHairlineDivider()
}
