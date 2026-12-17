package com.weiboreopen.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class OnlineEndpointCompatibilityTest {
    @Test
    fun `extractOwnerUidFromGroups finds owner uid from real allGroups payload`() {
        val payload =
            Json.parseToJsonElement(
                """
                {
                  "ok": 1,
                  "groups": [
                    {
                      "title": "默认分组",
                      "group": [
                        {"gid": "1", "uid": 0, "type": "3"},
                        {"gid": "10001", "uid": 1000199999, "type": "20", "title": "全部关注"},
                        {"gid": "10002", "uid": 1000199999, "type": "1", "title": "好友圈"}
                      ]
                    }
                  ]
                }
                """.trimIndent(),
            )
        assertEquals("1000199999", extractOwnerUidFromGroups(payload))
    }

    @Test
    fun `extractOwnerUidFromGroups ignores zero or non-numeric uids`() {
        val payload =
            Json.parseToJsonElement(
                """
                {
                  "ok": 1,
                  "groups": [
                    {"gid": "1", "uid": 0, "type": "20"},
                    {"gid": "2", "uid": "abc", "type": "1"}
                  ]
                }
                """.trimIndent(),
            )
        assertNull(extractOwnerUidFromGroups(payload))
    }

    @Test
    fun `extractConfigUid supports nested user idstr and rejects zero`() {
        val zero = Json.parseToJsonElement("""{"ok":1,"data":{"uid":0}}""")
        val nested = Json.parseToJsonElement("""{"ok":1,"data":{"user":{"idstr":"987654321"}}}""")
        assertNull(extractConfigUid(zero))
        assertEquals("987654321", extractConfigUid(nested))
    }

    @Test
    fun `like notification defaults blank body to friendly label and preserves target mblog`() {
        val payload =
            Json.parseToJsonElement(
                """
                {
                  "ok": 1,
                  "data": {
                    "list": [
                      {
                        "idstr": "att-1",
                        "created_at": "Tue Dec 10 10:00:00 +0800 2026",
                        "user": {"idstr": "6001", "screen_name": "合成读者"},
                        "mblog": {"idstr": "1005", "text_raw": "测试微博正文"}
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        val page = requireNotNull(SocialPayloads("http://127.0.0.1:1").notifications(payload, MessageCategory.Likes))
        val item = page.items.single()
        assertEquals("att-1", item.id)
        assertEquals("赞了你的微博", item.text)
        assertEquals("1005", item.targetStatusId)
        assertEquals("测试微博正文", item.targetText)
    }

    @Test
    fun `aggregated like notification with users array and null sibling key parses cleanly`() {
        val payload =
            Json.parseToJsonElement(
                """
                {
                  "ok": 1,
                  "data": {
                    "attitudes": null,
                    "list": [
                      {
                        "created_at": "Tue Dec 10 10:00:00 +0800 2026",
                        "total_number": 3,
                        "users": [
                          {"idstr": "6001", "screen_name": "合成点赞者"},
                          {"idstr": "6002", "screen_name": "合成点赞者二"}
                        ],
                        "object": {"idstr": "1005", "text_raw": "目标微博"}
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        val page = requireNotNull(SocialPayloads(null).notifications(payload, MessageCategory.Likes))
        val item = page.items.single()
        assertEquals("合成点赞者", item.actor.name)
        assertEquals("等 3 人赞了你的微博", item.text)
        assertEquals("1005", item.targetStatusId)
    }

    @Test
    fun `searchHtmlParser extracts status cards images counts and https urls`() {
        val html =
            """
            <div class="card-wrap" action-type="feed_list_item" mid="5001234567890">
              <div class="avator"><a href="//weibo.com/u/6001"><img src="http://tvax1.sinaimg.cn/crop/a.jpg"></a></div>
              <div class="info"><a href="//weibo.com/u/6001" class="name">合成测试号</a><i class="icon-vip-b"></i></div>
              <p class="txt" node-type="feed_list_content" nick-name="合成测试号">
                测试搜索结果 &amp; 换行<br/>第二行<a action-type="fl_unfold">展开c</a>
              </p>
              <div class="media media-piclist"><ul><li><img src="//wx1.sinaimg.cn/orj360/pic1.jpg"></li></ul></div>
              <div class="from"><a href="//weibo.com/6001/abc">5分钟前</a> <a href="#">微博网页版</a></div>
              <div class="card-act"><ul><li>转发 12</li><li>评论 34</li><li><span class="woo-like-count">56</span></li></ul></div>
            </div>
            <a class="next" href="/weibo?q=test&page=2">下一页</a>
            """.trimIndent()
        val now = Instant.parse("2026-12-10T10:00:00Z")
        val payload = requireNotNull(SearchHtmlParser.parse(searchDocument(html), page = 1, now = now))
        val feed = WeiboPayloads().search(payload)
        val status = feed.posts.single()
        assertEquals("5001234567890", status.id)
        assertEquals("6001", status.author.id)
        assertEquals("合成测试号", status.author.name)
        assertTrue(status.author.avatar?.startsWith("https://") == true)
        assertEquals("测试搜索结果 & 换行\n第二行", status.text)
        assertEquals(12, status.repostsCount)
        assertEquals(34, status.commentsCount)
        assertEquals(56, status.attitudesCount)
        val pictures = status.media.filterIsInstance<PostMedia.Picture>()
        assertEquals(1, pictures.size)
        assertEquals("https://wx1.sinaimg.cn/large/pic1.jpg", pictures.single().url)
        assertEquals(2, feed.nextPage)
    }

    @Test
    fun `empty online inbox business notice maps cleanly while HTTP errors stay failures`() {
        val emptyNotice = ApiResult.Failure(200, 10, "ok=0 code=- 这里还没有内容", FailureStage.Business)
        val notFound = ApiResult.Failure(404, 10, "请求未成功", FailureStage.Http)
        assertTrue(emptyNotice.isEmptyOnlineInbox())
        assertTrue(!notFound.isEmptyOnlineInbox())
    }

    @Test
    fun `userSearchFallback parses side search uid and nick fields`() {
        val payload =
            Json.parseToJsonElement(
                """{"ok":1,"data":{"user":[{"uid":"7001","nick":"合成昵称","avatar":"http://tvax1.sinaimg.cn/u.jpg"}]}}""",
            )
        val page = SocialPayloads(null).users(payload)
        val user = page.users.single()
        assertEquals("7001", user.id)
        assertEquals("合成昵称", user.name)
        assertEquals("https://tvax1.sinaimg.cn/u.jpg", user.avatar)
    }

    @Test
    fun `comment like notification from message attitudes preserves comment excerpt and parent status id`() {
        val payload =
            Json.parseToJsonElement(
                """
                {
                  "ok": 1,
                  "data": {
                    "attitudes": [
                      {
                        "idstr": "att-cmt-1",
                        "created_at": "Tue Dec 10 10:00:00 +0800 2026",
                        "user": {"idstr": "6001", "screen_name": "合成赞友"},
                        "comment": {
                          "idstr": "9001",
                          "text": "我的测试评论",
                          "status": {"idstr": "500123", "text": "原微博正文"}
                        }
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        val page = requireNotNull(SocialPayloads(null).notifications(payload, MessageCategory.Likes))
        val item = page.items.single()
        assertEquals("att-cmt-1", item.id)
        assertEquals("赞了你的评论", item.text)
        assertEquals("我的测试评论", item.targetText)
        assertEquals("500123", item.targetStatusId)
    }

    @Test
    fun `likeShow and filteredUsers payloads parse user rows cleanly`() {
        val likeShow =
            Json.parseToJsonElement(
                """{"ok":1,"data":[{"id":"1","user":{"idstr":"8001","screen_name":"点赞用户"}}]}""",
            )
        val filtered =
            Json.parseToJsonElement(
                """{"ok":1,"card_group":[{"id":"8002","title_sub":"屏蔽用户","pic":"http://tvax1.sinaimg.cn/b.jpg"}]}""",
            )
        val likeUsers = SocialPayloads(null).users(likeShow).users
        val blockedUsers = SocialPayloads(null).users(filtered).users
        assertEquals("8001", likeUsers.single().id)
        assertEquals("点赞用户", likeUsers.single().name)
        assertEquals("8002", blockedUsers.single().id)
        assertEquals("屏蔽用户", blockedUsers.single().name)
        assertEquals("https://tvax1.sinaimg.cn/b.jpg", blockedUsers.single().avatar)
    }
}
