package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.core.FeedReadingPreferences
import com.weiboreopen.core.ReaderPreferences

@Composable
internal fun AdditionalReadingSettings(
    prefs: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
) {
    fun updateFeed(update: (FeedReadingPreferences) -> FeedReadingPreferences) {
        onAction(SettingsAction.UpdateReadingPreference { it.copy(feedReading = update(it.feedReading)) })
    }

    SettingsSection("浏览与搜索") {
        ReadingSwitch("在应用内打开网页", prefs.useCustomTabs) { enabled ->
            onAction(SettingsAction.UpdateReadingPreference { it.copy(useCustomTabs = enabled) })
        }
        WeiboHairlineDivider()
        ReadingSwitch("搜索页隐藏热搜", prefs.hideSearchHotTopics) { enabled ->
            onAction(SettingsAction.UpdateReadingPreference { it.copy(hideSearchHotTopics = enabled) })
        }
        WeiboHairlineDivider()
        ReadingSwitch("滚动时保持浮岛显示", prefs.keepDockVisible) { enabled ->
            onAction(SettingsAction.UpdateReadingPreference { it.copy(keepDockVisible = enabled) })
        }
        WeiboHairlineDivider()
        ReadingSwitch("启动时自动刷新", prefs.feedReading.refreshOnStartup) { enabled ->
            updateFeed { it.copy(refreshOnStartup = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("切换分组时自动刷新", prefs.feedReading.refreshOnGroupSwitch) { enabled ->
            updateFeed { it.copy(refreshOnGroupSwitch = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("评论默认按时间排序", prefs.latestCommentsByDefault) { enabled ->
            onAction(SettingsAction.UpdateReadingPreference { it.copy(latestCommentsByDefault = enabled) })
        }
        WeiboHairlineDivider()
        ReadingSwitch("热门动态显示评论预览入口", prefs.feedReading.hotCommentPreview) { enabled ->
            updateFeed { it.copy(hotCommentPreview = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("接近边界时预读", prefs.feedReading.preRead) { enabled ->
            updateFeed { it.copy(preRead = enabled) }
        }
        WeiboHairlineDivider()
        ReadingSwitch("隐藏最近赞过的微博", prefs.feedReading.hideRecentLikes) { enabled ->
            updateFeed { it.copy(hideRecentLikes = enabled) }
        }
    }
}

@Composable
internal fun ReadingSwitch(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = WeiboSpacing.minTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = WeiboTypography.controlLabel,
            color = LocalWeiboColors.current.textPrimary,
        )
        WeiboSwitch(checked, onChange, modifier = Modifier.semantics { contentDescription = title })
    }
}

@Composable
internal fun FeedDisplaySettings(
    prefs: FeedReadingPreferences,
    update: ((FeedReadingPreferences) -> FeedReadingPreferences) -> Unit,
) {
    SettingsSection("卡片操作") {
        ReadingSwitch("显示认证标识", prefs.showVerified) { enabled -> update { it.copy(showVerified = enabled) } }
        WeiboHairlineDivider()
        ReadingSwitch("快速滚动定位", prefs.fastScroll) { enabled -> update { it.copy(fastScroll = enabled) } }
        WeiboHairlineDivider()
        ReadingSwitch("横滑详情标签栏切换", prefs.swipeDetailTabs) { enabled -> update { it.copy(swipeDetailTabs = enabled) } }
        WeiboHairlineDivider()
        ReadingSwitch("显示互动栏", prefs.showEngagement) { enabled -> update { it.copy(showEngagement = enabled) } }
        if (prefs.showEngagement) {
            WeiboHairlineDivider()
            ReadingSwitch("互动栏显示收藏", prefs.showFavorite) { enabled -> update { it.copy(showFavorite = enabled) } }
        }
    }
}
