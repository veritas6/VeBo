package com.weiboreopen.app.ui.settings

import androidx.compose.runtime.Composable
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.core.ReaderPreferences
import com.weiboreopen.core.UnreadBadgePreferences

@Composable
internal fun PrivacySettings(
    prefs: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
) {
    SettingsSection("本机设置") {
        ReadingSwitch("记录搜索历史", prefs.recordSearchHistory) { enabled ->
            onAction(SettingsAction.UpdateReadingPreference { it.copy(recordSearchHistory = enabled) })
        }
    }
    SettingsFootnote("搜索历史仅保存在本机。")
}

@Composable
internal fun MessageSettings(
    prefs: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
) {
    SettingsSection("本机设置") {
        ReadingSwitch("隐藏订阅号", prefs.hideSubscriptionMessages) { enabled ->
            onAction(SettingsAction.UpdateReadingPreference { it.copy(hideSubscriptionMessages = enabled) })
        }
        WeiboHairlineDivider()
        ReadingSwitch("私信回车发送", prefs.mediaReading.directMessageEnterSends) { enabled ->
            onAction(SettingsAction.UpdateMediaReadingPreferences { it.copy(directMessageEnterSends = enabled) })
        }
        MessageBadgeSettings(prefs, onAction)
    }
    SettingsFootnote("以上仅调整本机消息显示与输入方式，不改变微博服务器的接收权限。")
}

@Composable
private fun MessageBadgeSettings(
    prefs: ReaderPreferences,
    onAction: (SettingsAction) -> Unit,
) {
    val badges = prefs.feedReading.unreadBadges

    fun update(transform: (UnreadBadgePreferences) -> UnreadBadgePreferences) {
        onAction(
            SettingsAction.UpdateReadingPreference {
                it.copy(feedReading = it.feedReading.copy(unreadBadges = transform(it.feedReading.unreadBadges)))
            },
        )
    }
    SettingsNote("消息角标 · 只调整角标显示，不改变未读状态。")
    ReadingSwitch("评论角标", badges.comments) { value -> update { it.copy(comments = value) } }
    WeiboHairlineDivider()
    ReadingSwitch("@我角标", badges.mentions) { value -> update { it.copy(mentions = value) } }
    WeiboHairlineDivider()
    ReadingSwitch("点赞角标", badges.likes) { value -> update { it.copy(likes = value) } }
    WeiboHairlineDivider()
    ReadingSwitch("私信角标", badges.directMessages) { value -> update { it.copy(directMessages = value) } }
    WeiboHairlineDivider()
    ReadingSwitch("粉丝角标", badges.followers) { value -> update { it.copy(followers = value) } }
}
