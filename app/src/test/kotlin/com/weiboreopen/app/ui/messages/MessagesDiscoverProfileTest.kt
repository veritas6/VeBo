package com.weiboreopen.app.ui.messages

import com.weiboreopen.app.messageListReadFailure
import com.weiboreopen.app.messageReadCanRetry
import com.weiboreopen.app.messageReadDiagnostic
import com.weiboreopen.app.messageReadFailure
import com.weiboreopen.app.toUi
import com.weiboreopen.app.ui.discover.DiscoverBrowseTab
import com.weiboreopen.app.ui.discover.DiscoverUiState
import com.weiboreopen.app.ui.discover.SearchResultTab
import com.weiboreopen.app.ui.profile.ProfileTab
import com.weiboreopen.app.ui.profile.ProfileTimelineUiState
import com.weiboreopen.app.ui.profile.ProfileUiState
import com.weiboreopen.app.ui.profile.UserProfileUi
import com.weiboreopen.app.ui.profile.manageableGroups
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.FailureStage
import com.weiboreopen.core.FeedGroup
import com.weiboreopen.core.MessageCategory
import com.weiboreopen.core.UnreadSummary
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.userProfile
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesDiscoverProfileTest {
    @Test
    fun malformedPrivateMessageResponseUsesReadableNotice() {
        val failure = ApiResult.Failure(200, 1, "响应不是 JSON", FailureStage.Response)
        assertEquals("微博返回内容异常，请稍后重试", messageListReadFailure(failure))
        val unavailable = failure.copy(status = 503, stage = FailureStage.Http)
        assertEquals("暂时无法加载私信列表", messageListReadFailure(unavailable))
        val invalidRows = ApiResult.Failure(200, 1, "私信结构无法识别", FailureStage.Schema)
        assertEquals("暂时无法加载私信列表", messageListReadFailure(invalidRows))
    }

    @Test
    fun businessFailureOffersKnownRecoveryWithoutExposingServerText() {
        val tooFrequent = ApiResult.Failure(200, 1, "ok=0 code=20019 操作过于频繁", FailureStage.Business)
        assertEquals("操作太频繁，请稍后重试", messageListReadFailure(tooFrequent))
        val unknown = tooFrequent.copy(reason = "ok=0 code=20019 失败 HTTP 500")
        assertEquals("暂时无法加载私信列表", messageListReadFailure(unknown))
    }

    @Test
    fun privateMessageFailureSeparatesUserTextFromSafeDiagnosis() {
        val missing = ApiResult.Failure(404, 1, "synthetic private content", FailureStage.Http)
        assertEquals("当前客户端无法读取私信列表。可尝试网页版私信，或查看官方帮助。", messageListReadFailure(missing))
        assertEquals("暂时无法加载私信记录", messageReadFailure(missing, "私信记录"))
        assertEquals("message_read stage=Http status=404", messageReadDiagnostic(missing))
        assertFalse(messageReadCanRetry(missing))
        val temporary = ApiResult.Failure(503, 1, "synthetic private content", FailureStage.Http)
        assertEquals("暂时无法加载私信列表", messageListReadFailure(temporary))
        assertTrue(messageReadCanRetry(temporary))
        val challenge = ApiResult.SessionChallenge(403, 1)
        assertEquals("请恢复登录后再查看私信列表", messageListReadFailure(challenge))
        assertEquals("请恢复登录后再查看私信记录", messageReadFailure(challenge, "私信记录"))
        assertFalse(messageReadCanRetry(challenge))
    }

    @Test
    fun subscriptionFilterPreservesOriginalThreadsAndOrder() {
        val normal = DirectMessageThread(Author("1", "朋友", null), "你好", null)
        val subscription = DirectMessageThread(Author("2", "订阅", null), "更新", null, isSubscription = true)
        val state = MessagesUiState(threads = MessageListState(listOf(subscription, normal)))
        assertEquals(listOf(subscription, normal), state.visibleThreads)
        assertEquals(listOf(normal), state.copy(hideSubscriptionThreads = true).visibleThreads)
        assertEquals(
            listOf(subscription),
            state.copy(hideSubscriptionThreads = true, subscriptionOnly = true).visibleThreads,
        )
        assertEquals(listOf(subscription, normal), state.threads.items)
    }

    @Test
    fun mutedMessagesRemainRecoverableAndDoNotChangeUnread() {
        val actor = Author("1", "fixture", null)
        val first = com.weiboreopen.core.NotificationItem("1", MessageCategory.Comments, actor, "a", "post", "10", null)
        val second = first.copy(id = "2", targetStatusId = "11")
        val state =
            MessagesUiState(
                activeCategory = MessageCategory.Comments,
                comments = MessageListState(listOf(first, second)),
                mutedStatusIds = setOf("10"),
                unread = UnreadSummary(comments = 2),
            )
        assertEquals(listOf(second), state.notifications.items)
        assertEquals(listOf(first), state.copy(showMutedMessages = true).notifications.items)
        assertEquals(2, state.unread.comments)
    }

    @Test
    fun unreadLabelsOmitZeroCounts() {
        val state = MessagesUiState(unread = UnreadSummary(comments = 2, directMessages = 4))
        assertEquals("评论 2", state.categoryLabel(MessageCategory.Comments))
        assertEquals("@我的", state.categoryLabel(MessageCategory.Mentions))
        assertEquals("赞", state.categoryLabel(MessageCategory.Likes))
        assertEquals("私信 4", state.categoryLabel(MessageCategory.DirectMessages))
    }

    @Test
    fun newSearchHidesPreviousUsersAndPreservesTabChoices() {
        val initial = DiscoverUiState()
        assertTrue(initial.isBrowsing)
        assertEquals(DiscoverBrowseTab.HotTopics, initial.browseTab)
        assertEquals(SearchResultTab.Posts, initial.searchTab)
        val user = UserProfile("1", "用户")
        val previous =
            initial.beginSearch("原词").copy(
                browseTab = DiscoverBrowseTab.HotFeed,
                searchTab = SearchResultTab.Users,
                userResults = listOf(user),
            )
        assertFalse(previous.isBrowsing)
        assertEquals(listOf(user), previous.visibleUsers)
        assertTrue(previous.copy(query = "新词").visibleUsers.isEmpty())
        val next = previous.beginSearch("新词")
        assertTrue(next.visibleUsers.isEmpty())
        assertEquals(SearchResultTab.Users, next.searchTab)
        assertEquals(DiscoverBrowseTab.HotFeed, next.browseTab)
    }

    @Test
    fun authorPagePreservesBothRelationshipDirectionsIndependently() {
        val payloads = WeiboPayloads()
        val cases =
            listOf(
                """"following":true,"follow_me":true""" to (true to true),
                """"following":true,"follow_me":false""" to (true to false),
                """"following":false,"follow_me":true""" to (false to true),
                """"following":false,"follow_me":false""" to (false to false),
                """"following":true""" to (true to null),
                """"follow_me":true""" to (null to true),
                """"following":false,"follow_me":null""" to (false to null),
                """"following":null,"follow_me":false""" to (null to false),
                """"following":"unknown","follow_me":2""" to (null to null),
            )
        for ((fields, expected) in cases) {
            val profile = requireNotNull(payloads.userProfile(Json.parseToJsonElement("""{"id":6005,$fields}""")))
            val author = profile.toUi(isSelf = false)
            assertEquals(fields, expected, author.isFollowing to author.followsMe)
            val expectedLabel =
                when (fields) {
                    """"following":true,"follow_me":true""" -> "互相关注"
                    """"following":false,"follow_me":true""" -> "关注了你"
                    else -> null
                }
            assertEquals(fields, expectedLabel, author.relationshipLabel)
            assertEquals(expected.second, author.copy(isFollowing = true).followsMe)
        }
    }

    @Test
    fun profileTabsOnlyExposePrivateContentToSelf() {
        val own = ProfileUiState(profile = UserProfileUi("1", "自己", isSelf = true))
        assertEquals(listOf("全部", "原创", "相册", "视频", "赞过", "收藏"), own.visibleTabs.map { it.label })
        val other = own.copy(profile = UserProfileUi("2", "别人"))
        assertEquals(listOf("全部", "原创", "相册", "视频"), other.visibleTabs.map { it.label })
        assertEquals(ProfileTab.Posts, other.copy(tab = ProfileTab.Liked).visibleTab)
        assertEquals(ProfileTab.Posts, other.copy(tab = ProfileTab.Favorites).visibleTab)
        val original = ProfileTimelineUiState(hasMore = true)
        assertEquals(original, own.copy(tab = ProfileTab.Original, original = original).visibleTimeline)
    }

    @Test
    fun groupManagerExcludesSystemChannelsAndDuplicateIds() {
        val custom = FeedGroup("2", "同事", "20")
        assertEquals(
            listOf(custom),
            manageableGroups(
                listOf(
                    FeedGroup("1", "全部关注", "1"),
                    custom,
                    custom.copy(name = "别名"),
                    FeedGroup("3", "特别关注", "9"),
                    FeedGroup("4", "热门", "8888"),
                    FeedGroup("", "无标识", "20"),
                    FeedGroup("5", "", "20"),
                ),
            ),
        )
    }
}
