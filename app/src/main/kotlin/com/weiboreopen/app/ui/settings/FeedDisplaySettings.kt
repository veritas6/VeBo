package com.weiboreopen.app.ui.settings

import androidx.compose.runtime.Composable
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.core.FeedReadingPreferences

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
        SettingsNote("关闭后仍可进入正文点赞、评论、转发或收藏。")
        if (prefs.showEngagement) {
            WeiboHairlineDivider()
            ReadingSwitch("互动栏显示收藏", prefs.showFavorite) { enabled -> update { it.copy(showFavorite = enabled) } }
        }
    }
}
