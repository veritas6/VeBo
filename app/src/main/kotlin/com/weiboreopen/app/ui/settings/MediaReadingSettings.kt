package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboDropdownMenu
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.core.MediaReadingPreferences
import com.weiboreopen.core.VideoQualityPreference

@Composable
internal fun VideoPlaybackSettings(
    preferences: MediaReadingPreferences,
    onUpdate: ((MediaReadingPreferences) -> MediaReadingPreferences) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("视频播放", modifier) {
        QualityPreference(preferences.videoQuality) { quality -> onUpdate { it.copy(videoQuality = quality) } }
        WeiboHairlineDivider()
        MediaPreferenceSwitch("默认全屏", "按视频比例选择横屏或竖屏。", preferences.videoFullscreen) { enabled ->
            onUpdate { it.copy(videoFullscreen = enabled) }
        }
        WeiboHairlineDivider()
        MediaPreferenceSwitch("播完自动关闭", "当前视频播完后关闭播放器；画中画返回应用后生效。", preferences.closeVideoOnEnd) { enabled ->
            onUpdate { it.copy(closeVideoOnEnd = enabled) }
        }
        WeiboHairlineDivider()
        MediaPreferenceSwitch("视频手势控制", "滑动调节进度、亮度和音量；关闭后仍可使用按钮。", preferences.videoGestures) { enabled ->
            onUpdate { it.copy(videoGestures = enabled) }
        }
    }
}

@Composable
internal fun MediaLoadingSettings(
    preferences: MediaReadingPreferences,
    onUpdate: ((MediaReadingPreferences) -> MediaReadingPreferences) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("评论与图片", modifier) {
        MediaPreferenceSwitch("加载头像", "关闭后以首字代替头像，不请求头像图片。", preferences.showAvatars) { enabled ->
            onUpdate { it.copy(showAvatars = enabled) }
        }
        WeiboHairlineDivider()
        MediaPreferenceSwitch("显示评论图片", "关闭后点击图片数量再查看。", preferences.showCommentPictures) { enabled ->
            onUpdate { it.copy(showCommentPictures = enabled) }
        }
        WeiboHairlineDivider()
        MediaPreferenceSwitch("楼中楼预览", "关闭后只保留查看全部回复的入口。", preferences.showReplyPreviews) { enabled ->
            onUpdate { it.copy(showReplyPreviews = enabled) }
        }
    }
}

@Composable
internal fun InteractionPreferenceSettings(
    preferences: MediaReadingPreferences,
    onUpdate: ((MediaReadingPreferences) -> MediaReadingPreferences) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsSection("交互反馈", modifier) {
        MediaPreferenceSwitch("触觉反馈", "点赞、收藏、切换等操作的触觉反馈，仍遵循系统设置。", preferences.hapticsEnabled) { enabled ->
            onUpdate { it.copy(hapticsEnabled = enabled) }
        }
        WeiboHairlineDivider()
        MediaPreferenceSwitch(
            "视频保存成功提示音",
            "仅新视频保存成功时响一次，遵循系统声音设置。",
            preferences.videoSaveSound,
        ) { enabled -> onUpdate { it.copy(videoSaveSound = enabled) } }
    }
}

@Composable
private fun QualityPreference(
    selected: VideoQualityPreference,
    onSelect: (VideoQualityPreference) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        SettingsNavigationRow(
            "视频画质",
            "仅选择服务端已提供的画质，缺少可辨别档位时使用原有地址。",
            selected.label,
            { open = true },
        )
        Box(Modifier.align(Alignment.BottomEnd).size(1.dp).testTag("settings-menu-anchor-视频画质")) {
            WeiboDropdownMenu(open, { open = false }) {
                VideoQualityPreference.entries.forEach { preference ->
                    DropdownMenuItem(
                        text = { Text(if (preference == selected) "✓ ${preference.label}" else preference.label) },
                        onClick = {
                            open = false
                            onSelect(preference)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaPreferenceSwitch(
    title: String,
    note: String,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.medium),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = WeiboTypography.controlLabel, color = LocalWeiboColors.current.textPrimary)
            SettingsNote(note)
        }
        WeiboSwitch(
            checked = enabled,
            onCheckedChange = onChange,
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}
