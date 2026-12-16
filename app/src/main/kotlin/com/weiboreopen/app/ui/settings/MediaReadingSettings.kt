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
        ReadingSwitch("默认全屏", preferences.videoFullscreen) { enabled ->
            onUpdate { it.copy(videoFullscreen = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("播完自动关闭", preferences.closeVideoOnEnd) { enabled ->
            onUpdate { it.copy(closeVideoOnEnd = enabled) }
        }
        WeiboHairlineDivider()
        MediaPreferenceSwitch("视频手势控制", "滑动调节进度、亮度与音量", preferences.videoGestures) { enabled ->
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
        ReadingSwitch("加载头像", preferences.showAvatars) { enabled ->
            onUpdate { it.copy(showAvatars = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("显示评论图片", preferences.showCommentPictures) { enabled ->
            onUpdate { it.copy(showCommentPictures = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("楼中楼预览", preferences.showReplyPreviews) { enabled ->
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
        ReadingSwitch("触觉反馈", preferences.hapticsEnabled) { enabled ->
            onUpdate { it.copy(hapticsEnabled = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("视频保存成功提示音", preferences.videoSaveSound) { enabled ->
            onUpdate { it.copy(videoSaveSound = enabled) }
        }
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
            null,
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
