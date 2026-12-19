package com.weiboreopen.core

import com.weiboreopen.core.engine.ContentFilterEngine
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

class SocialEndpointsAndLoopbackTest {
    @Test
    fun `unread notifications and conversations round trip`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                assertEquals(UnreadSummary(2, 1, 3, directMessages = 1), social.unreadSummary().value())
                val counts =
                    listOf(
                        MessageCategory.Comments to 2,
                        MessageCategory.Mentions to 1,
                        MessageCategory.Likes to 3,
                    )
                for ((category, count) in counts) {
                    val page = social.notifications(category).value()
                    assertEquals(count, page.items.size)
                    assertTrue(page.items.all { it.category == category && it.targetStatusId != null })
                    assertTrue(page.items.all { it.createdAt != null })
                    assertTrue(page.items.all { it.actor.avatar?.startsWith(server.origin) == true })
                }
                val threads = social.directMessageThreads().value()
                assertEquals(2, threads.size)
                val peer = threads.first().peer.id
                val before = social.directMessageHistory(peer).value()
                assertTrue(social.sendDirectMessage(peer, "合成测试消息").success)
                val after = social.directMessageHistory(peer).value()
                assertEquals(before.size + 1, after.size)
                assertEquals("合成测试消息", after.last().text)
                assertTrue(after.last().fromSelf)
                assertEquals(
                    "合成测试消息",
                    social
                        .directMessageThreads()
                        .value()
                        .first()
                        .lastText,
                )
            }
        }

    @Test
    fun `long incoming fixture is complete and leaves default thread data unchanged`() =
        runBlocking {
            openFixtures().use { server ->
                val social = SocialRepository(client(server))
                val initial = social.directMessageThreads().value()
                assertEquals("合成会话消息", initial.first().lastText)
                assertEquals(404, advanceDmFixture(server))
                assertEquals(initial, social.directMessageThreads().value())
            }
            openFixtures().use { server ->
                server.configureDmReadStage("long-incoming")
                val social = SocialRepository(client(server))
                val threads = social.directMessageThreads().value()
                val incoming = social.directMessageHistory(threads.first().peer.id).value()
                assertEquals("合成会话消息", incoming.first().text)
                val long = incoming.last()
                assertFalse(long.fromSelf)
                assertTrue(long.text.length >= 130)
                assertFalse(long.text.contains('\n'))
                assertTrue(long.text.endsWith("不代表任何真实账号或真实聊天内容。"))
                assertEquals(long.text, threads.first().lastText)
                assertEquals(long.id, threads.first().lastMessageId)
                assertEquals(listOf(1, 0), threads.map { it.unreadCount })
                assertEquals(404, advanceDmFixture(server))
            }
        }

    @Test
    fun `dynamic fixture advances exactly once and restarts with the same observed message`() =
        runBlocking {
            val replaced =
                openFixtures().use { server ->
                    server.configureDmReadStage("dynamic")
                    val social = SocialRepository(client(server))
                    val initial = social.directMessageThreads().value()
                    assertEquals(0, social.unreadSummary().value().total)
                    assertEquals(listOf(0, 0), initial.map { it.unreadCount })
                    assertEquals(initial, social.directMessageThreads().value())
                    assertEquals(200, advanceDmFixture(server))
                    assertEquals(1, social.unreadSummary().value().total)
                    val updated = social.directMessageThreads().value()
                    assertEquals(listOf(1, 0), updated.map { it.unreadCount })
                    assertEquals(initial.last(), updated.last())
                    assertEquals(initial.first().updatedAt, updated.first().updatedAt)
                    assertTrue(initial.first().lastMessageId != updated.first().lastMessageId)
                    assertEquals("合成动态会话消息", updated.first().lastText)
                    val history = social.directMessageHistory(updated.first().peer.id).value()
                    assertEquals(updated.first().lastMessageId, history.last().id)
                    assertEquals(404, advanceDmFixture(server))
                    assertEquals(updated, social.directMessageThreads().value())
                    updated
                }
            openFixtures().use { server ->
                server.configureDmReadStage("dynamic-replaced")
                val social = SocialRepository(client(server))
                // Origins change with the server, so compare the stable message fields, not avatar URLs.
                assertEquals(
                    replaced.map { it.copy(peer = it.peer.copy(avatar = null)) },
                    social.directMessageThreads().value().map { it.copy(peer = it.peer.copy(avatar = null)) },
                )
                assertEquals(1, social.unreadSummary().value().total)
            }
        }

    @Test
    fun `post detail and management mutations round trip`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val post = requireNotNull(payloads.status((api.show("1005") as ApiResult.Success).payload))
                val history = social.statusEditHistory(post.id).value().revisions
                assertEquals(2, history.size)
                assertNotNull(history.last().editedAt)
                assertTrue(
                    social
                        .statusLikes(post.id)
                        .value()
                        .users
                        .isNotEmpty(),
                )
                val before =
                    social
                        .statusReposts(post.id)
                        .value()
                        .posts.size
                val repost = social.fastRepost(post.id)
                assertTrue(repost.success)
                assertEquals(
                    before + 1,
                    social
                        .statusReposts(post.id)
                        .value()
                        .posts.size,
                )
                val newId = requireNotNull(repost.id)
                assertTrue(social.setStatusVisibility(newId, PostVisibility.OnlyMe).success)
                assertEquals(
                    "1",
                    (api.show(newId) as ApiResult.Success)
                        .payload.content.fields
                        .text("visible"),
                )
                assertTrue(social.deleteStatus(newId).success)
                assertFalse(api.show(newId) is ApiResult.Success)
                assertTrue(
                    social
                        .hotFeed()
                        .value()
                        .posts
                        .none { it.id == newId },
                )
            }
        }

    @Test
    fun `discovery and profile filters use typed payloads`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val discovery = DiscoveryRepository(api, payloads)
                val post = requireNotNull(payloads.status((api.show("1005") as ApiResult.Success).payload))
                val uid = post.author.id
                assertTrue(
                    social
                        .searchUsers(post.author.name)
                        .value()
                        .users
                        .any { it.id == uid },
                )
                assertTrue(social.mentionSuggestions(post.author.name).value().any { it.id == uid })
                val hot = social.hotFeed().value()
                val next = social.hotFeed(maxId = requireNotNull(hot.nextCursor)).value()
                assertTrue(hot.posts.isNotEmpty() && next.posts.isNotEmpty())
                assertTrue(next.posts.none { later -> hot.posts.any { it.id == later.id } })
                val all = discovery.userTimeline(uid).value().posts
                assertTrue(all.any { it.id == post.id })
                val original = discovery.userTimeline(uid, feature = UserTimelineFilter.Original).value().posts
                assertTrue(original.isNotEmpty() && original.all { it.repost == null })
                val imagePost = requireNotNull(payloads.status((api.show("1003") as ApiResult.Success).payload))
                val images =
                    discovery
                        .userTimeline(imagePost.author.id, feature = UserTimelineFilter.Images)
                        .value()
                        .posts
                assertTrue(images.isNotEmpty() && images.all { it.media.any { medium -> medium is PostMedia.Picture } })
                val videos = discovery.userTimeline(uid, feature = UserTimelineFilter.Videos).value().posts
                assertTrue(videos.isNotEmpty() && videos.all { it.videos.isNotEmpty() })
                assertTrue(api.write(post.id, WriteAction.Like, true) is ApiResult.Success)
                assertTrue(
                    social
                        .userLikedStatuses(uid)
                        .value()
                        .posts
                        .any { it.id == post.id },
                )
                assertTrue(
                    social
                        .searchUserStatuses(uid, post.text.take(2))
                        .value()
                        .posts
                        .any { it.id == post.id },
                )
            }
        }

    @Test
    fun `all supported publish audiences round trip independently`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val payloads = WeiboPayloads(server.origin)
                for (visibility in PostVisibility.entries) {
                    val result = api.publishStatus("合成可见范围", visibility = visibility) as ApiResult.Success
                    val created = requireNotNull(payloads.writeResult(result).id)
                    val actual =
                        (api.show(created) as ApiResult.Success)
                            .payload
                            .content
                            .fields
                            .text("visible")
                    assertEquals(visibility.apiValue.takeUnless { visibility == PostVisibility.Public }, actual)
                }
            }
        }

    @Test
    fun `social graph and custom group CRUD reflect writes`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val post = requireNotNull(payloads.status((api.show("1005") as ApiResult.Success).payload))
                val uid = post.author.id
                assertTrue(
                    social
                        .userFriends(uid)
                        .value()
                        .users
                        .isNotEmpty(),
                )
                assertTrue(
                    social
                        .userFollowers(uid)
                        .value()
                        .users
                        .isNotEmpty(),
                )
                assertTrue(social.setSpecialFollow(uid, true).success)
                val profile =
                    (api.userProfile(uid) as ApiResult.Success)
                        .payload.content.fields["user"]
                        .fields
                assertEquals(true, profile.flag("special_follow"))
                assertTrue(social.setSpecialFollow(uid, false).success)
                assertTrue(social.setBlockUser(uid, true).success)
                assertTrue(
                    social
                        .blockedUsers()
                        .value()
                        .users
                        .any { it.id == uid },
                )
                assertTrue(social.setBlockUser(uid, false).success)
                assertTrue(
                    social
                        .blockedUsers()
                        .value()
                        .users
                        .none { it.id == uid },
                )
                val group = social.createFriendGroup("合成新分组").value()
                assertTrue(groups(api, payloads).any { it.id == group.id })
                assertTrue(social.renameFriendGroup(group.id, "合成重命名").success)
                assertEquals("合成重命名", groups(api, payloads).first { it.id == group.id }.name)
                assertTrue(social.updateGroupMember(group.id, uid, true).success)
                val groupFeed = payloads.feed((api.groupTimeline(group) as ApiResult.Success).payload)
                assertTrue(groupFeed.posts.any { it.author.id == uid })
                assertTrue(social.updateGroupMember(group.id, uid, false).success)
                assertTrue(payloads.feed((api.groupTimeline(group) as ApiResult.Success).payload).posts.isEmpty())
                assertTrue(social.deleteFriendGroup(group.id).success)
                assertTrue(groups(api, payloads).none { it.id == group.id })
            }
        }

    @Test
    fun `existing groups and account lookup have real readback`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val owner = api.currentUserId().value()
                val profile = requireNotNull(payloads.userProfile(api.userProfile(owner).payload()))
                assertEquals(owner, api.userIdByName(profile.name).value())
                val existing = groups(api, payloads).first { it.type == "20" }
                assertTrue(social.renameFriendGroup(existing.id, "合成已有分组改名").success)
                assertEquals("合成已有分组改名", groups(api, payloads).single { it.id == existing.id }.name)
                assertTrue(social.deleteFriendGroup(existing.id).success)
                assertFalse(groups(api, payloads).any { it.id == existing.id })
            }
        }

    @Test
    fun `fixture rejects unknown and read only operations without mutating group state`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                for (id in listOf("503", "504", "505", "506")) {
                    val before = groups(api, payloads).single { it.id == id }
                    val renamed = social.renameFriendGroup(id, "合成改名结果")
                    assertEquals(before.canRename == true, renamed.success)
                    val after = groups(api, payloads).single { it.id == id }
                    assertEquals(if (renamed.success) "合成改名结果" else before.name, after.name)
                    val deleted = social.deleteFriendGroup(id)
                    assertEquals(before.canDelete == true, deleted.success)
                    assertEquals(!deleted.success, groups(api, payloads).any { it.id == id })
                }
            }
        }

    @Test
    fun `isolated contacts unavailable returns HTTP failure not empty conversation list`() =
        runBlocking {
            openFixtures().use { server ->
                server.directMessageContactsUnavailable = true
                val social = SocialRepository(client(server))
                val failure = social.directMessageThreads() as WeiboResult.Failure
                assertEquals(404, failure.result.status)
                assertEquals(FailureStage.Http, (failure.result as ApiResult.Failure).stage)
                server.directMessageContactsUnavailable = false
                assertTrue(social.directMessageThreads().value().isNotEmpty())
            }
        }

    @Test
    fun `temporary fixture read failures are consumed once and retry returns data`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                server.failOnce("feed")
                assertEquals(503, api.friends().status)
                val page = payloads.feed(api.friends().payload())
                assertTrue(page.visiblePosts.isNotEmpty())
                server.failOnce("comments")
                val post = requireNotNull(payloads.status(api.show("1005").payload()))
                assertEquals(503, api.comments(post.id, post.author.id).status)
                assertTrue(payloads.comments(api.comments(post.id, post.author.id).payload()).comments.isNotEmpty())
                server.failOnce("profile-search")
                val first = social.searchUserStatuses("6005", "portraitfixture") as WeiboResult.Failure
                assertEquals(503, first.result.status)
                val found = social.searchUserStatuses("6005", "portraitfixture").value().posts
                assertTrue(found.any { it.id == "992" })
                val profile = requireNotNull(payloads.userProfile(api.userProfile("6005").payload()))
                assertTrue(profile.verified)
                server.failOnce("edit-history")
                val historyFailure = social.statusEditHistory("1005") as WeiboResult.Failure
                assertEquals(503, historyFailure.result.status)
                val recoveredHistory = social.statusEditHistory("1005").value().revisions
                assertEquals(2, recoveredHistory.size)
            }
        }

    @Test
    fun `like updates post count own likes and detail liker list together`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val owner = api.currentUserId().value()
                val post = requireNotNull(payloads.status(api.show("1005").payload()))
                assertTrue(payloads.writeResult(api.write(post.id, WriteAction.Like, true)).success)
                val liked = requireNotNull(payloads.status(api.show(post.id).payload()))
                assertEquals(post.attitudesCount + 1, liked.attitudesCount)
                assertTrue(
                    social
                        .userLikedStatuses(owner)
                        .value()
                        .posts
                        .any { it.id == post.id },
                )
                assertTrue(
                    social
                        .statusLikes(post.id)
                        .value()
                        .users
                        .any { it.id == owner },
                )
                assertTrue(payloads.writeResult(api.write(post.id, WriteAction.Like, false)).success)
                assertEquals(post.attitudesCount, payloads.status(api.show(post.id).payload())?.attitudesCount)
                assertFalse(
                    social
                        .userLikedStatuses(owner)
                        .value()
                        .posts
                        .any { it.id == post.id },
                )
                assertFalse(
                    social
                        .statusLikes(post.id)
                        .value()
                        .users
                        .any { it.id == owner },
                )
            }
        }

    @Test
    fun `business rejection consumes one like action without changing server state`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val owner = api.currentUserId().value()
                val post = requireNotNull(payloads.status(api.show("1005").payload()))
                assertFalse(post.details.liked == true)
                server.failOnce("like")
                val rejected = api.write(post.id, WriteAction.Like, true)
                assertTrue(rejected is ApiResult.Failure)
                assertEquals(200, rejected.status)
                assertEquals(FailureStage.Business, (rejected as ApiResult.Failure).stage)
                assertFalse(payloads.writeResult(rejected).success)
                val after = requireNotNull(payloads.status(api.show(post.id).payload()))
                assertEquals(post.details.liked, after.details.liked)
                assertEquals(post.attitudesCount, after.attitudesCount)
                assertFalse(
                    social
                        .userLikedStatuses(owner)
                        .value()
                        .posts
                        .any { it.id == post.id },
                )
                assertFalse(
                    social
                        .statusLikes(post.id)
                        .value()
                        .users
                        .any { it.id == owner },
                )
                assertTrue(payloads.writeResult(api.write(post.id, WriteAction.Like, true)).success)
                val liked = requireNotNull(payloads.status(api.show(post.id).payload()))
                assertTrue(liked.details.liked == true)
                assertEquals(post.attitudesCount + 1, liked.attitudesCount)
            }
        }

    @Test
    fun `favorites and own likes contain distinct posts after independent writes`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val owner = api.currentUserId().value()
                assertTrue(payloads.writeResult(api.write("992", WriteAction.Favorite, true)).success)
                assertTrue(payloads.writeResult(api.write("989", WriteAction.Like, true)).success)
                val favorites = payloads.favorites(api.favorites().payload()).posts.map(Status::id)
                val likes =
                    social
                        .userLikedStatuses(owner)
                        .value()
                        .posts
                        .map(Status::id)
                assertTrue("992" in favorites)
                assertFalse("989" in favorites)
                assertTrue("989" in likes)
                assertFalse("992" in likes)
                server.failOnce("unfavorite")
                assertFalse(payloads.writeResult(api.write("992", WriteAction.Favorite, false)).success)
                assertTrue(payloads.favorites(api.favorites().payload()).posts.any { it.id == "992" })
                assertTrue(payloads.writeResult(api.write("992", WriteAction.Favorite, false)).success)
                assertFalse(payloads.favorites(api.favorites().payload()).posts.any { it.id == "992" })
            }
        }

    @Test
    fun `isolated mute comparison distinguishes source identity and structured topics`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val payloads = WeiboPayloads(server.origin)
                server.configureMuteComparison(true)
                val posts = payloads.feed(api.friends().payload()).posts
                assertEquals(listOf("7803", "7802", "7801"), posts.map { it.id })
                assertEquals(listOf("离线来源甲", "离线来源乙", "离线来源乙"), posts.map { it.sourceLabel })
                val rules =
                    listOf(
                        MuteRule("source", MuteRuleType.SOURCE, "离线来源甲"),
                        MuteRule("name", MuteRuleType.USER_NAME, "规则样本"),
                        MuteRule("id", MuteRuleType.USER_ID, "7605"),
                        MuteRule("blocked", MuteRuleType.BLOCKED_USER, "7605"),
                        MuteRule("topic", MuteRuleType.TOPIC, "#规则主题#"),
                    )
                for (rule in rules) {
                    val filtered = ContentFilterEngine.filterFeed(posts, listOf(rule))
                    assertEquals(rule.id, listOf("7802", "7801"), filtered.visiblePosts.map { it.id })
                    assertEquals(rule.id, 1, filtered.ruleBlockedCount)
                    val disabled = ContentFilterEngine.filterFeed(posts, listOf(rule.copy(enabled = false)))
                    assertEquals(posts, disabled.visiblePosts)
                }
                assertEquals(posts, payloads.feed(api.friends().payload()).posts)
                server.configureMuteComparison(false)
                assertTrue(payloads.feed(api.friends().payload()).posts.any { it.id == "1005" })
            }
        }

    @Test
    fun `draft write observation is explicit and counts only synthetic upload and publish`() =
        runBlocking {
            val log = CopyOnWriteArrayList<String>()
            val root = File("../fixtures/sanitized")
            val fixture =
                LoopbackFixtureServer(onDiagnostic = { log.add(it) }) { path ->
                    root.resolve(path).readBytes()
                }
            fixture.use { server ->
                val api = client(server)
                val payloads = WeiboPayloads(server.origin)
                assertTrue(payloads.writeResult(api.publishStatus("not observed")).success)
                assertTrue(log.isEmpty())
                server.configureWriteDiagnostics(true)
                api.friends().payload()
                val uploaded = api.uploadPicture(byteArrayOf(1), "image/jpeg")
                val pid = requireNotNull(payloads.writeResult(uploaded, upload = true).id)
                assertTrue(payloads.writeResult(api.publishStatus("observe only", listOf(pid))).success)
                assertEquals(
                    listOf(
                        "draft_write_observation=enabled",
                        "group_write_observation=enabled",
                        "draft_write=upload",
                        "draft_write=publish",
                    ),
                    log,
                )
            }
        }

    @Test
    fun `message rejection leaves both conversations unchanged`() =
        runBlocking {
            openFixtures().use { server ->
                val social = SocialRepository(client(server))
                val threads = social.directMessageThreads().value()
                val target = threads.first().peer.id
                val control = threads.last().peer.id
                val before = social.directMessageHistory(target).value()
                val other = social.directMessageHistory(control).value()
                server.failOnce(String("dm-send".toCharArray()))
                assertFalse(social.sendDirectMessage(target, "rejected synthetic message").success)
                assertEquals(before, social.directMessageHistory(target).value())
                assertEquals(other, social.directMessageHistory(control).value())
                assertTrue(social.sendDirectMessage(target, "explicit retry").success)
                val after = social.directMessageHistory(target).value()
                assertEquals(before, after.dropLast(1))
                assertEquals("explicit retry", after.last().text)
                assertEquals(other, social.directMessageHistory(control).value())
            }
        }

    @Test
    fun `successful message arms exactly one subsequent history failure without losing the write`() =
        runBlocking {
            openFixtures().use { server ->
                val social = SocialRepository(client(server))
                val threads = social.directMessageThreads().value()
                val target = threads.first().peer.id
                val control = threads.last().peer.id
                server.failOnce(String("dm-after-send-history".toCharArray()))
                val before = social.directMessageHistory(target).value()
                val other = social.directMessageHistory(control).value()
                assertTrue(social.sendDirectMessage(target, "accepted synthetic message").success)
                assertTrue(social.directMessageHistory(target) is WeiboResult.Failure)
                val after = social.directMessageHistory(target).value()
                assertEquals(before, after.dropLast(1))
                assertEquals("accepted synthetic message", after.last().text)
                assertTrue(after.last().fromSelf)
                assertEquals(after, social.directMessageHistory(target).value())
                assertEquals(other, social.directMessageHistory(control).value())
            }
        }

    private fun client(server: LoopbackFixtureServer) = WeiboAjaxClient(server.origin, allowLoopback = true)

    private fun advanceDmFixture(server: LoopbackFixtureServer): Int {
        val request = URI.create("${server.origin}/fixture/dm/advance").toURL().openConnection() as HttpURLConnection
        return try {
            request.requestMethod = "POST"
            request.connectTimeout = 2_000
            request.readTimeout = 2_000
            request.responseCode
        } finally {
            request.disconnect()
        }
    }

    private suspend fun groups(
        api: WeiboAjaxClient,
        payloads: WeiboPayloads,
    ) = payloads.groups((api.groups() as ApiResult.Success).payload)

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value
}
