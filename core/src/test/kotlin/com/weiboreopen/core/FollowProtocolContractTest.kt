package com.weiboreopen.core

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowProtocolContractTest {
    @Test
    fun `follow unfollow and special follow use real weibo web endpoints and payload keys`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(jsonResponse("""{"ok":1,"idstr":"7302","following":true}"""))
                server.enqueue(jsonResponse("""{"ok":1,"idstr":"7302","following":false}"""))
                server.enqueue(jsonResponse("""{"ok":1,"result":true}"""))
                server.enqueue(jsonResponse("""{"ok":1,"result":true}"""))
                val origin = server.url("/").toString().trimEnd('/')
                val api = WeiboAjaxClient(origin, allowLoopback = true)
                val payloads = WeiboPayloads(origin)

                assertTrue(payloads.writeResult(api.setFollow("7302", true)).success)
                assertTrue(payloads.writeResult(api.setFollow("7302", false)).success)
                assertTrue(api.setSpecialFollow("7302", true).success)
                assertTrue(api.setSpecialFollow("7302", false).success)

                val follow = server.takeRequest()
                assertEquals("POST", follow.method)
                assertEquals("/ajax/friendships/create", follow.path)
                assertEquals("""{"friend_uid":"7302"}""", follow.body.readUtf8())

                val unfollow = server.takeRequest()
                assertEquals("POST", unfollow.method)
                assertEquals("/ajax/friendships/destory", unfollow.path)
                assertEquals("""{"uid":"7302"}""", unfollow.body.readUtf8())

                val addSpecial = server.takeRequest()
                assertEquals("POST", addSpecial.method)
                assertEquals("/ajax/friendships/specialAdd", addSpecial.path)
                assertEquals("""{"touid":"7302"}""", addSpecial.body.readUtf8())

                val removeSpecial = server.takeRequest()
                assertEquals("POST", removeSpecial.method)
                assertEquals("/ajax/friendships/specialDestory", removeSpecial.path)
                assertEquals("""{"touid":"7302"}""", removeSpecial.body.readUtf8())
            }
        }

    @Test
    fun `special follow requires both ok and truthy result and preserves challenge state`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(jsonResponse("""{"ok":1,"result":true}"""))
                server.enqueue(jsonResponse("""{"ok":1,"result":1}"""))
                server.enqueue(jsonResponse("""{"ok":1}"""))
                server.enqueue(jsonResponse("""{"ok":1,"result":false,"msg":"设置失败"}"""))
                server.enqueue(jsonResponse("""{"ok":0,"result":true,"msg":"操作失败"}"""))
                server.enqueue(MockResponse().setResponseCode(HTTP_FORBIDDEN))
                val origin = server.url("/").toString().trimEnd('/')
                val api = WeiboAjaxClient(origin, allowLoopback = true)

                assertTrue(api.setSpecialFollow("7302", true).success)
                assertTrue(api.setSpecialFollow("7302", false).success)
                assertFalse(api.setSpecialFollow("7302", true).success)
                assertFalse(api.setSpecialFollow("7302", true).success)
                assertFalse(api.setSpecialFollow("7302", true).success)
                val challenge = api.setSpecialFollow("7302", true)
                assertFalse(challenge.success)
                assertTrue(challenge.sessionChallenge)
            }
        }

    @Test
    fun `profile and status payloads parse special follow flags and unfollow clears cached flag`() =
        runBlocking {
            val payloads = WeiboPayloads()
            val profilePayload =
                Json.parseToJsonElement(
                    """
                    {
                      "ok": 1,
                      "data": {
                        "user": {
                          "idstr": "7302",
                          "screen_name": "特关样本",
                          "following": true,
                          "special_follow": true
                        },
                        "block": true
                      }
                    }
                    """.trimIndent(),
                )
            val parsedProfile = requireNotNull(payloads.userProfile(profilePayload))
            assertEquals(true, parsedProfile.specialFollow)
            assertEquals(true, parsedProfile.blocked)

            val statusPayload =
                Json.parseToJsonElement(
                    """
                    {
                      "ok": 1,
                      "idstr": "9001",
                      "text_raw": "测试正文",
                      "user": {
                        "idstr": "7302",
                        "screen_name": "特关样本",
                        "following": true,
                        "is_special_attention": true
                      }
                    }
                    """.trimIndent(),
                )
            val parsedStatus = requireNotNull(payloads.status(statusPayload))
            assertEquals(true, parsedStatus.author.specialFollow)

            MockWebServer().use { server ->
                server.enqueue(jsonResponse(profilePayload.toString()))
                server.enqueue(MockResponse().setResponseCode(503))
                server.enqueue(jsonResponse("""{"ok":1,"idstr":"7302","following":false}"""))
                val origin = server.url("/").toString().trimEnd('/')
                val api = WeiboAjaxClient(origin, allowLoopback = true)
                val discovery = DiscoveryRepository(api, WeiboPayloads(origin))

                val loaded = (discovery.userProfile("7302") as WeiboResult.Success).value
                assertEquals(true, loaded.specialFollow)

                assertFalse(discovery.setFollow("7302", false).success)
                assertEquals(true, discovery.observeProfile("7302").first()?.specialFollow)

                assertTrue(discovery.setFollow("7302", false).success)
                val afterUnfollow = requireNotNull(discovery.observeProfile("7302").first())
                assertEquals(false, afterUnfollow.following)
                assertEquals(false, afterUnfollow.specialFollow)
            }
        }

    @Test
    fun `friend group create rename and delete use profile endpoints`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(jsonResponse("""{"ok":1,"data":{"idstr":"7101","name":"技术圈","mode":"private"}}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":{"idstr":"7101","name":"工程圈"}}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":{"idstr":"7101"}}"""))
                val origin = server.url("/").toString().trimEnd('/')
                val api = WeiboAjaxClient(origin, allowLoopback = true)

                val created = (api.createFriendGroup("技术圈") as WeiboResult.Success).value
                assertEquals("7101", created.id)
                assertEquals("技术圈", created.name)
                assertTrue(api.renameFriendGroup("7101", "工程圈").success)
                assertTrue(api.deleteFriendGroup("7101").success)

                val createReq = server.takeRequest()
                assertEquals("/ajax/profile/createGroup", createReq.path)
                assertEquals("""{"name":"技术圈"}""", createReq.body.readUtf8())

                val renameReq = server.takeRequest()
                assertEquals("/ajax/profile/updateGroup", renameReq.path)
                assertEquals("""{"list_id":"7101","name":"工程圈"}""", renameReq.body.readUtf8())

                val deleteReq = server.takeRequest()
                assertEquals("/ajax/profile/destroyGroup", deleteReq.path)
                assertEquals("""{"list_id":"7101"}""", deleteReq.body.readUtf8())
            }
        }

    @Test
    fun `updateGroupMember reads current groups before setGroup and validates receipts`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(jsonResponse("""{"ok":1,"data":[{"idstr":"7001","name":"旧组"}]}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":{"result":true}}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":[{"idstr":"7001"},{"idstr":"7101"}]}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":{"result":true}}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":[{"idstr":"7001"}]}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":{"result":true}}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":[{"idstr":"7001"}]}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":{}}"""))
                server.enqueue(jsonResponse("""{"ok":1,"data":"unexpected"}"""))
                val origin = server.url("/").toString().trimEnd('/')
                val api = WeiboAjaxClient(origin, allowLoopback = true)

                assertTrue(api.updateGroupMember("7101", "7302", add = true).success)
                assertTrue(api.updateGroupMember("7101", "7302", add = false).success)
                assertTrue(api.updateGroupMember("7001", "7302", add = false).success)
                assertFalse(api.updateGroupMember("7101", "7302", add = true).success)
                assertFalse(api.updateGroupMember("7101", "7302", add = true).success)

                assertEquals("/ajax/profile/getGroupList?uid=7302", server.takeRequest().path)
                val setForAdd = server.takeRequest()
                assertEquals("/ajax/profile/setGroup", setForAdd.path)
                assertEquals(
                    """{"uids":"7302","list_ids":"7001,7101","origin_list_ids":"7001"}""",
                    setForAdd.body.readUtf8(),
                )

                assertEquals("/ajax/profile/getGroupList?uid=7302", server.takeRequest().path)
                val setForRemoveOne = server.takeRequest()
                assertEquals("/ajax/profile/setGroup", setForRemoveOne.path)
                assertEquals(
                    """{"uids":"7302","list_ids":"7001","origin_list_ids":"7001,7101"}""",
                    setForRemoveOne.body.readUtf8(),
                )

                assertEquals("/ajax/profile/getGroupList?uid=7302", server.takeRequest().path)
                val setForRemoveLast = server.takeRequest()
                assertEquals("/ajax/profile/setGroup", setForRemoveLast.path)
                assertEquals("""{"uids":"7302","origin_list_ids":"7001"}""", setForRemoveLast.body.readUtf8())

                server.takeRequest()
                server.takeRequest()
                assertEquals("/ajax/profile/getGroupList?uid=7302", server.takeRequest().path)
                assertEquals(9, server.requestCount)
            }
        }

    @Test
    fun `block unblock and filtered user pagination follow real weibo web protocol`() =
        runBlocking {
            MockWebServer().use { server ->
                server.enqueue(jsonResponse("""{"ok":1}"""))
                server.enqueue(jsonResponse("""{"ok":1}"""))
                server.enqueue(
                    jsonResponse(
                        """{"ok":1,"card_group":[{"id":"8002","title_sub":"屏蔽样本"}],"next_cursor":2}""",
                    ),
                )
                server.enqueue(
                    jsonResponse(
                        """{"ok":1,"card_group":[{"id":"8003","title_sub":"屏蔽末页"}],"next_cursor":0}""",
                    ),
                )
                val origin = server.url("/").toString().trimEnd('/')
                val api = WeiboAjaxClient(origin, allowLoopback = true)

                assertTrue(api.setBlockUser("7302", blocked = true).success)
                assertTrue(api.setBlockUser("7302", blocked = false).success)
                val page1 = (api.blockedUsers(page = 1) as WeiboResult.Success).value
                assertEquals(listOf("8002"), page1.users.map { it.id })
                assertEquals(2, page1.nextPage)
                val page2 = (api.blockedUsers(page = 2) as WeiboResult.Success).value
                assertEquals(listOf("8003"), page2.users.map { it.id })
                assertEquals(null, page2.nextPage)

                val blockReq = server.takeRequest()
                assertEquals("POST", blockReq.method)
                assertEquals("/ajax/statuses/filterUser", blockReq.path)
                assertEquals("""{"uid":"7302","status":1,"interact":1,"follow":1}""", blockReq.body.readUtf8())

                val unblockReq = server.takeRequest()
                assertEquals("POST", unblockReq.method)
                assertEquals("/ajax/statuses/deleteFilters", unblockReq.path)
                assertEquals("""{"uid":"7302"}""", unblockReq.body.readUtf8())

                assertEquals("/ajax/setting/getFilteredUsers?page=1", server.takeRequest().path)
                assertEquals("/ajax/setting/getFilteredUsers?page=2", server.takeRequest().path)
            }
        }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json; charset=UTF-8").setBody(body)

    private companion object {
        const val HTTP_FORBIDDEN = 403
    }
}
