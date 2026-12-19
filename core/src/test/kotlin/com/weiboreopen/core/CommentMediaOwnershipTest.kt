package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentMediaOwnershipTest {
    private val rootPid = "abcdef123y0000000000000000000001"
    private val ownPid = "abcdef123y0000000000000000000002"
    private val rootLargeUrl = "https://wx1.sinaimg.cn/large/$rootPid.jpg"
    private val rootSmallUrl = "//wx3.sinaimg.cn/bmiddle/$rootPid.jpg"
    private val ownLargeUrl = "https://wx2.sinaimg.cn/large/$ownPid.jpg"

    @Test
    fun pollutedRootMetadataDoesNotLeakOntoNestedOrSubFloorReplies() {
        val rootStruct =
            """{"short_url":"http://t.cn/RootPic","pic_ids":["$rootPid"],
            "pic_infos":{"$rootPid":{"large":{"url":"$rootLargeUrl"}}}}"""
        val nestedPayload =
            """{"data":[{"id":"5500","text_raw":"7这个人道歉了 http://t.cn/RootPic",
            "url_struct":[$rootStruct],
            "comments":[
              {"id":"5501","rootid":"5500","text_raw":"第一条纯文字回复","url_struct":[$rootStruct]},
              {"id":"5502","rootid":"5500","text_raw":"第二条带pic字段污染","pic":{"url":"$rootSmallUrl"}},
              {"id":"5503","rootid":"5500","text_raw":"第三条带pic_url污染","pic_url":"$rootLargeUrl"},
              {"id":"5504","rootid":"5500","text_raw":"第四条带pic_infos污染","pic_infos":{"$rootPid":{"large":{"url":"$rootLargeUrl"}}}},
              {"id":"5505","rootid":"5500","text_raw":"第五条带pic_ids污染","pic_ids":["$rootPid"]}
            ]}]}"""

        val root = WeiboPayloads().comments(WeiboJson.parseToJsonElement(nestedPayload)).comments.single()
        assertEquals("7这个人道歉了", root.text)
        assertEquals(listOf(rootLargeUrl), root.pictureUrls)
        assertEquals(rootLargeUrl, root.picUrl)
        assertEquals(5, root.replies.size)
        root.replies.forEach { reply ->
            assertEquals("reply ${reply.id} should not inherit root picture", emptyList<String>(), reply.pictureUrls)
            assertEquals("reply ${reply.id} picUrl should be null", null, reply.picUrl)
        }

        val subFloorPayload =
            """{"data":[
              {"id":"5501","rootid":"5500","text_raw":"第一条纯文字回复","url_struct":[$rootStruct]},
              {"id":"5502","rootid":"5500","text_raw":"第二条带pic字段污染","pic":{"url":"$rootSmallUrl"}},
              {"id":"5503","rootid":"5500","text_raw":"第三条带pic_url污染","pic_url":"$rootLargeUrl"},
              {"id":"5504","rootid":"5500","text_raw":"第四条带pic_infos污染","pic_infos":{"$rootPid":{"large":{"url":"$rootLargeUrl"}}}},
              {"id":"5505","rootid":"5500","text_raw":"第五条带pic_ids污染","pic_ids":["$rootPid"]}
            ]}"""
        val replies =
            WeiboPayloads()
                .replies(WeiboJson.parseToJsonElement(subFloorPayload), rootPictureUrls = listOf(rootLargeUrl))
                .comments
        assertEquals(5, replies.size)
        replies.forEach { reply ->
            assertEquals(
                "subfloor reply ${reply.id} should not inherit root picture",
                emptyList<String>(),
                reply.pictureUrls,
            )
            assertEquals(null, reply.picUrl)
        }
    }

    @Test
    fun embeddedReplyCommentOrRootCommentPicturesServeAsParentEvidenceWithoutExplicitContext() {
        val payload =
            """{"data":[
              {"id":"6001","rootid":"5500","text_raw":"仅通过reply_comment识别",
               "pic":{"large":{"url":"$rootSmallUrl"}},
               "reply_comment":{"id":"5500","pic":{"large":{"url":"$rootLargeUrl"}}}},
              {"id":"6002","rootid":"5500","text_raw":"仅通过rootComment识别",
               "pic_url":"$rootSmallUrl",
               "rootComment":{"id":"5500","pic_ids":["$rootPid"]}}
            ]}"""

        val replies = WeiboPayloads().comments(WeiboJson.parseToJsonElement(payload)).comments
        assertEquals(2, replies.size)
        replies.forEach { reply ->
            assertEquals(emptyList<String>(), reply.pictureUrls)
            assertEquals(null, reply.picUrl)
        }
    }

    @Test
    fun replyWithOwnOrExplicitlyLinkedPicturesKeepsOnlyItsOwnMedia() {
        val rootStruct =
            """{"short_url":"http://t.cn/RootPic","pic_ids":["$rootPid"],
            "pic_infos":{"$rootPid":{"large":{"url":"$rootLargeUrl"}}}}"""
        val ownStruct =
            """{"short_url":"https://t.cn/OwnPic","pic_ids":["$ownPid"],
            "pic_infos":{"$ownPid":{"large":{"url":"$ownLargeUrl"}}}}"""
        val sameStruct =
            """{"short_url":"http://t.cn/SamePic","pic_ids":["$rootPid"],
            "pic_infos":{"$rootPid":{"large":{"url":"$rootLargeUrl"}}}}"""

        val payload =
            """{"data":[
              {"id":"7001","rootid":"5500","text_raw":"我自己的图 http://t.cn/OwnPic",
               "url_struct":[$rootStruct,$ownStruct]},
              {"id":"7002","rootid":"5500","text_raw":"我也发原图 http://t.cn/SamePic",
               "url_struct":[$sameStruct]},
              {"id":"7003","rootid":"5500","text_raw":"","pic_url":"$ownLargeUrl"},
              {"id":"7004","rootid":"5500","text_raw":"保留普通链接 http://t.cn/News",
               "url_struct":[$rootStruct,{"short_url":"http://t.cn/News","url_title":"新闻"}]}
            ]}"""

        val replies =
            WeiboPayloads()
                .replies(WeiboJson.parseToJsonElement(payload), rootPictureUrls = listOf(rootLargeUrl))
                .comments

        assertEquals("我自己的图", replies[0].text)
        assertEquals(listOf(ownLargeUrl), replies[0].pictureUrls)

        assertEquals("我也发原图", replies[1].text)
        assertEquals(listOf(rootLargeUrl), replies[1].pictureUrls)

        assertEquals("", replies[2].text)
        assertEquals(listOf(ownLargeUrl), replies[2].pictureUrls)

        assertEquals("保留普通链接 http://t.cn/News", replies[3].text)
        assertTrue(replies[3].pictureUrls.isEmpty())
    }

    @Test
    fun targetedSubFloorRequestSendsIsMixAndAnchorIdWithoutChangingDefaultCalls() =
        runBlocking {
            MockWebServer().use { server ->
                repeat(2) { server.enqueue(MockResponse().setBody("""{"ok":1,"data":[]}""")) }
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                api.comments("1005", "21", replyTo = "301", maxId = "45")
                api.comments("1005", "21", replyTo = "301", anchorId = "401")

                val plainQuery = server.takeRequest().requestUrl?.query
                val targetedQuery = server.takeRequest().requestUrl?.query
                assertEquals(
                    "id=301&uid=21&flow=0&is_reload=1&is_show_bulletin=2&is_mix=0&count=20&fetch_level=1&max_id=45",
                    plainQuery,
                )
                assertEquals(
                    "id=301&uid=21&flow=0&is_reload=1&is_show_bulletin=2&is_mix=1&count=20&fetch_level=1&anchor_id=401",
                    targetedQuery,
                )
            }
        }
}
