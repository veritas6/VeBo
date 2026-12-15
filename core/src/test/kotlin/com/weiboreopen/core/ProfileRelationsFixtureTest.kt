package com.weiboreopen.core

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileRelationsFixtureTest {
    @Test
    fun `independent relationship sets page to their own end and preserve ordinary fixtures`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val discovery = DiscoveryRepository(api, WeiboPayloads(server.origin))
                val ordinary = social.userFriends(OWNER).value()
                server.configureProfileRelations(true)
                val friends = listPages { social.userFriends(OWNER, it).value() }
                val followers = listPages { social.userFollowers(OWNER, it).value() }
                val common = listOf("7301", "7302")
                assertEquals((7101..7112).map(Int::toString) + common, friends.map { it.id })
                assertEquals((7201..7212).map(Int::toString) + common, followers.map { it.id })
                assertTrue(friends.all { it.following == true })
                assertTrue(followers.all { it.followMe == true })
                assertEquals(common.toSet(), friends.map { it.id }.toSet().intersect(followers.map { it.id }.toSet()))
                val owner = discovery.userProfile(OWNER).value()
                assertEquals(14, owner.friendsCount)
                assertEquals(14L, owner.followersCount)
                assertEquals(friends, listPages { social.userFriends(OWNER, it).value() })
                assertEquals(followers, listPages { social.userFollowers(OWNER, it).value() })
                assertEquals("粉丝独有01", discovery.userProfile("7201").value().name)
                server.configureProfileRelations(false)
                assertEquals(ordinary, social.userFriends(OWNER).value())
            }
        }

    @Test
    fun `same category notifications retain their distinct original status targets`() =
        runBlocking {
            openFixtures().use { server ->
                val api = client(server)
                val social = SocialRepository(api)
                val ordinary = social.notifications(MessageCategory.Comments).value()
                val ordinaryMentions = social.notifications(MessageCategory.Mentions).value()
                server.configureProfileRelations(true)
                val payloads = WeiboPayloads(server.origin)
                val targets = listOf("1005", "1004")
                for (category in listOf(MessageCategory.Comments, MessageCategory.Mentions, MessageCategory.Likes)) {
                    val rows =
                        social
                            .notifications(category)
                            .value()
                            .items
                            .take(2)
                    assertEquals(targets, rows.map { it.targetStatusId })
                    assertEquals(2, rows.map { it.id }.distinct().size)
                    for ((row, id) in rows.zip(targets)) {
                        val original = requireNotNull(payloads.status(api.show(id).payload()))
                        assertEquals(id, original.id)
                        assertEquals(original.text, row.targetText)
                    }
                }
                server.configureProfileRelations(false)
                assertEquals(ordinary, social.notifications(MessageCategory.Comments).value())
                assertEquals(ordinaryMentions, social.notifications(MessageCategory.Mentions).value())
            }
        }

    @Test
    fun `rejected follow restores cached and remote state before explicit successful retry`() =
        runBlocking {
            openFixtures().use { server ->
                server.configureProfileRelations(true)
                val api = client(server)
                assertEquals(OWNER, api.currentUserId().value())
                val social = SocialRepository(api)
                val discovery = DiscoveryRepository(api, WeiboPayloads(server.origin))
                val target = "7201"
                val before = discovery.userProfile(target).value()
                val control = discovery.userProfile("7202").value()
                val friends = listPages { social.userFriends(OWNER, it).value() }
                val followers = listPages { social.userFollowers(OWNER, it).value() }
                assertEquals(false, before.following)
                server.failOnce(String("follow".toCharArray()))
                assertFalse(discovery.setFollow(target, true).success)
                assertEquals(before, discovery.observeProfile(target).first())
                assertEquals(before, discovery.userProfile(target).value())
                assertEquals(friends, listPages { social.userFriends(OWNER, it).value() })
                assertTrue(discovery.setFollow(target, true).success)
                assertEquals(true, discovery.userProfile(target).value().following)
                val after = listPages { social.userFriends(OWNER, it).value() }
                assertEquals(friends.map { it.id }.toSet() + target, after.map { it.id }.toSet())
                assertEquals(1, after.count { it.id == target })
                assertEquals(
                    followers.map { it.id },
                    listPages { social.userFollowers(OWNER, it).value() }.map { it.id },
                )
                assertEquals(control, discovery.userProfile(control.id).value())
                assertTrue(discovery.setFollow(target, false).success)
                val reopened = DiscoveryRepository(api, WeiboPayloads(server.origin))
                assertEquals(before, reopened.userProfile(target).value())
                val freshSocial = SocialRepository(api)
                assertEquals(friends, listPages { freshSocial.userFriends(OWNER, it).value() })
                assertEquals(followers, listPages { freshSocial.userFollowers(OWNER, it).value() })
                assertEquals(control, reopened.userProfile(control.id).value())
            }
        }

    @Test
    fun `rejected unfollow restores existing relationship until explicit retry`() =
        runBlocking {
            openFixtures().use { server ->
                server.configureProfileRelations(true)
                val api = client(server)
                assertEquals(OWNER, api.currentUserId().value())
                val social = SocialRepository(api)
                val discovery = DiscoveryRepository(api, WeiboPayloads(server.origin))
                val target = "7101"
                val before = discovery.userProfile(target).value()
                val control = discovery.userProfile("7102").value()
                val friends = listPages { social.userFriends(OWNER, it).value() }
                val followers = listPages { social.userFollowers(OWNER, it).value() }
                assertEquals(true, before.following)
                server.failOnce(String("follow".toCharArray()))
                assertFalse(discovery.setFollow(target, false).success)
                assertEquals(before, discovery.observeProfile(target).first())
                assertEquals(before, discovery.userProfile(target).value())
                assertEquals(friends, listPages { social.userFriends(OWNER, it).value() })
                assertEquals(followers, listPages { social.userFollowers(OWNER, it).value() })
                assertEquals(control, discovery.userProfile(control.id).value())
                assertTrue(discovery.setFollow(target, false).success)
                val reopened = DiscoveryRepository(api, WeiboPayloads(server.origin))
                val freshSocial = SocialRepository(api)
                assertEquals(false, reopened.userProfile(target).value().following)
                assertEquals(
                    friends.filterNot { it.id == target },
                    listPages { freshSocial.userFriends(OWNER, it).value() },
                )
                assertEquals(followers, listPages { freshSocial.userFollowers(OWNER, it).value() })
                assertEquals(control, reopened.userProfile(control.id).value())
            }
        }

    @Test
    fun `rejected special follow leaves remote profiles unchanged before successful retry`() =
        runBlocking {
            openFixtures().use { server ->
                server.configureProfileRelations(true)
                val api = client(server)
                val social = SocialRepository(api)
                val target = "7101"
                val before = profileFields(api, target)
                val control = profileFields(api, "7102")
                server.failOnce(String("special-follow".toCharArray()))
                assertFalse(social.setSpecialFollow(target, true).success)
                assertEquals(before, profileFields(api, target))
                assertEquals(control, profileFields(api, "7102"))
                assertTrue(social.setSpecialFollow(target, true).success)
                assertEquals(true, profileFields(api, target).flag("special_follow"))
                assertEquals(control, profileFields(api, "7102"))
            }
        }

    @Test
    fun `rejected normal and fast repost have no new rows until explicit retry`() =
        runBlocking {
            for (fast in listOf(false, true)) {
                openFixtures().use { server ->
                    val api = client(server)
                    val social = SocialRepository(api)
                    val payloads = WeiboPayloads(server.origin)
                    val before = social.statusReposts("1005").value().posts
                    val control = social.statusReposts("1004").value().posts

                    suspend fun send() =
                        if (fast) social.fastRepost("1005") else payloads.writeResult(api.repost("1005", "合成转发重试"))
                    server.failOnce(String("repost".toCharArray()))
                    assertFalse(send().success)
                    assertEquals(before, social.statusReposts("1005").value().posts)
                    assertEquals(control, social.statusReposts("1004").value().posts)
                    assertTrue(send().success)
                    val after = social.statusReposts("1005").value().posts
                    val new = after.single { row -> before.none { it.id == row.id } }
                    assertEquals(before, after.filterNot { it.id == new.id })
                    assertEquals("1005", new.repost?.id)
                    assertEquals(control, social.statusReposts("1004").value().posts)
                }
            }
        }

    private suspend fun listPages(load: suspend (Int) -> UserPage): List<UserProfile> {
        val first = load(1)
        assertEquals(10, first.users.size)
        assertEquals(2, first.nextPage)
        val last = load(2)
        assertNull(last.nextPage)
        assertTrue(last.users.isNotEmpty())
        val rows = first.users + last.users
        assertEquals(rows.size, rows.map { it.id }.distinct().size)
        return rows
    }

    private suspend fun profileFields(
        api: WeiboAjaxClient,
        id: String,
    ) = api
        .userProfile(id)
        .payload()
        .content.fields["user"]
        .fields

    private fun client(server: LoopbackFixtureServer) = WeiboAjaxClient(server.origin, allowLoopback = true)

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value

    private companion object {
        const val OWNER = "6005"
    }
}
