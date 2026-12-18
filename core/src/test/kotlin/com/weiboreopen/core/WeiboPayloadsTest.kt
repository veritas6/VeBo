package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WeiboPayloadsTest {
    private val origin = "http://127.0.0.1:8080"
    private val payloads = WeiboPayloads(origin)

    @Test
    fun `timeline preserves pagination and mixed media while filtering promotion`() {
        val page = payloads.feed(fixture("friends-1"))
        assertEquals(6, page.posts.size)
        assertEquals(1, page.filteredCount)
        assertEquals("1001", page.nextCursor)
        assertEquals(
            listOf("$origin/media/a.mp4", "$origin/media/b.mp4"),
            page.visiblePosts.first().videos.map {
                it.preferredUrl
            },
        )
        assertEquals("1005", page.visiblePosts.first().id)
        assertNotNull(page.visiblePosts.first().createdAt)
        val picture =
            page.visiblePosts
                .first { it.id == "1003" }
                .media
                .single() as PostMedia.Picture
        assertEquals("$origin/media/a.mp4", picture.livePhoto)
        assertEquals(PictureFocus(.55f, .4f), picture.focus)
        val second = payloads.feed(fixture("friends-2"))
        assertEquals("997", second.nextCursor)
        assertEquals(
            "999",
            second.posts
                .first { it.id == "1000" }
                .repost
                ?.id,
        )
    }

    @Test
    fun `details include long text groups and nested comments`() {
        assertTrue(payloads.longText(fixture("longtext")).orEmpty().contains("<br>"))
        assertEquals(
            setOf("500", "501", "502", "503", "504", "505", "506", "509"),
            payloads.groups(fixture("groups")).map(FeedGroup::id).toSet(),
        )
        val comments = payloads.comments(fixture("comments"))
        assertEquals("301", comments.comments.single().id)
        assertEquals(
            "401",
            comments.comments
                .single()
                .replies
                .single()
                .id,
        )
        assertEquals(
            "401",
            payloads
                .comments(fixture("replies"))
                .comments
                .single()
                .id,
        )
    }

    @Test
    fun `normalizes only supported remote media hosts and explicit loopback`() {
        val remote = "http:" + "//wx1.sinaimg.cn/file.jpg"
        assertEquals("https://wx1.sinaimg.cn/file.jpg", mediaUrl(remote))
        assertNull(mediaUrl("https://weibo.com.evil.invalid/file.jpg"))
        assertNull(mediaUrl("http://127.0.0.1:8081/a.mp4", origin))
        assertEquals("$origin/a.mp4", mediaUrl("/a.mp4", origin))
    }

    @Test
    fun `background rich text preserves known emoji and markup breaks`() =
        runBlocking {
            val spans = RichText.parse("开头<br>[期待] #话题# @离线用户", payloads.emojis(fixture("emoji")))
            assertEquals("开头\n", spans.first().text)
            assertEquals("$origin/media/emoji.jpg", spans.filterIsInstance<TextSpan.InlineEmoji>().single().url)
            assertEquals(listOf("#话题#", "@离线用户"), spans.filterIsInstance<TextSpan.Accent>().map { it.text })
        }

    @Test
    fun `sanitizer removes identity secrets and remote URLs while preserving structure`() {
        val source =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"max_id":"7890123456789","cookie":"PRIVATE","ip":"172.16.1.2",
                 "statuses":[{"id":"7890123456789","user":{"id":78002341,"screen_name":"PRIVATE"},
                 "text":"PRIVATE<br>[期待] [私人标签]","promotion":{"type":1},
                 "pic_infos":{"private-key":{"largest":{"url":"https://wx1.sinaimg.cn/avatar?sig=PRIVATE"}}}}]}}""",
            )
        val clean = FixtureSanitizer(setOf("[期待]")).sanitize(source, "friends-1")
        val exported = clean.toString()
        for (privateValue in listOf(
            "PRIVATE",
            "7890123456789",
            "78002341",
            "cookie",
            "172.16.1.2",
            "私人标签",
            "private-key",
        )) {
            assertFalse(exported.contains(privateValue))
        }
        val page = payloads.feed(clean)
        assertEquals(page.posts.single().id, page.nextCursor)
        assertEquals(1, page.filteredCount)
        assertTrue(
            page.posts
                .single()
                .text
                .contains("<br>已脱敏的样本文本 [期待]"),
        )
    }

    @Test
    fun `sanitized repost preserves verification separately for both authors without reason`() {
        val source =
            WeiboJson.parseToJsonElement(
                """{"id":1,"user":{"id":2,"verified":false,"verified_type":123,
                    "verified_reason":"SYNTHETIC_REASON"},
                    "retweeted_status":{"id":3,"user":{"id":4,"verified":true,"verified_type":456}}}""",
            )
        val sanitized = FixtureSanitizer(emptySet()).sanitize(source, "show")
        val post = requireNotNull(payloads.status(sanitized))
        val original = requireNotNull(post.repost)
        assertFalse(post.author.verified)
        assertEquals(123, post.author.verificationType)
        assertTrue(original.author.verified)
        assertEquals(456, original.author.verificationType)
        assertFalse(sanitized.toString().contains("SYNTHETIC_REASON"))
    }

    @Test
    fun `gap state rejects a duplicate fill and allows a failed fill to retry`() {
        val gap = FeedGapEntity("sample", "20", "10")
        val loading = requireNotNull(GapState.Available(gap).start())
        assertNull(loading.start())
        assertEquals(GapState.Failed(gap), loading.finish(filled = false))
        assertEquals(loading, loading.finish(filled = false)?.start())
        assertNull(loading.finish(filled = true))
    }

    @Test
    fun `dynamic mixed picture keeps the live source and rectangular focus`() {
        val status =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","mix_media_info":{"items":[
                        {"type":"dynamic","data":{"mw2000":{"url":"http://wx1.sinaimg.cn/large.jpg"},
                         "bmiddle":{"url":"http://wx1.sinaimg.cn/middle.jpg"},
                         "video":"https://video.weibo.com/media/play?livephoto=http%3A%2F%2Fus.sinaimg.cn%2Fclip.mov",
                         "focus_point":{"left":0.1,"top":0.2,"width":0.8,"height":0.7}}},
                        {"type":"livephoto","data":{"bmiddle":{"url":"/media/cover.jpg"},
                         "livephoto":{"video_url":"/media/b.mp4"}}}
                    ]}}""",
                ),
            )
        val pictures = requireNotNull(status).media.filterIsInstance<PostMedia.Picture>()
        assertEquals(2, pictures.size)
        assertEquals("https://wx1.sinaimg.cn/large.jpg", pictures.first().url)
        assertEquals("https://wx1.sinaimg.cn/middle.jpg", pictures.first().preferredUrl(true))
        assertEquals("https://wx1.sinaimg.cn/large.jpg", pictures.first().preferredUrl(false))
        assertEquals(pictures.last().url, pictures.last().preferredUrl(true))
        assertEquals(
            "https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fus.sinaimg.cn%2Fclip.mov",
            pictures.first().livePhoto,
        )
        assertEquals(PictureFocus(0.1f, 0.2f, 0.8f, 0.7f), pictures.first().focus)
        assertEquals("$origin/media/cover.jpg", pictures.last().url)
        assertEquals("$origin/media/b.mp4", pictures.last().livePhoto)
    }

    @Test
    fun `explicit live picture accepts 8k source when ordinary source is absent`() {
        val status =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","pic_infos":{
                        "1":{"type":"livephoto","largest":{"url":"http://wx1.sinaimg.cn/cover.jpg"},
                            "video_8k":"http://us.sinaimg.cn/live.mov"},
                        "2":{"type":"live_photo","largest":{"url":"/media/cover.jpg"},
                            "video_8k":"https://video.weibo.com/media/play?livephoto=http%3A%2F%2Fus.sinaimg.cn%2Fwrapped.mov"}
                    }}""",
                ),
            )
        val pictures = requireNotNull(status).media.filterIsInstance<PostMedia.Picture>()
        assertEquals(listOf("https://wx1.sinaimg.cn/cover.jpg", "$origin/media/cover.jpg"), pictures.map { it.url })
        assertEquals(
            listOf(
                "https://us.sinaimg.cn/live.mov",
                "https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fus.sinaimg.cn%2Fwrapped.mov",
            ),
            pictures.map { it.livePhoto },
        )
    }

    @Test
    fun `mixed live pictures preserve regular source priority and select permitted 8k fallback`() {
        val status =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","mix_media_info":{"items":[
                        {"type":"dynamic","data":{"largest":{"url":"/media/first.jpg"},
                            "video_8k":"/media/first.mp4"}},
                        {"type":"livephoto","data":{"largest":{"url":"/media/second.jpg"},
                            "livephoto":{"video_url":"/media/regular.mp4"},"video":"/media/other.mp4",
                            "video_8k":"/media/ultra.mp4"}},
                        {"type":"livephoto","data":{"largest":{"url":"/media/third.jpg"},
                            "video":"","video_8k":"/media/third.mp4"}}
                    ]}}""",
                ),
            )
        val pictures = requireNotNull(status).media.filterIsInstance<PostMedia.Picture>()
        assertEquals(
            listOf("$origin/media/first.mp4", "$origin/media/regular.mp4", "$origin/media/third.mp4"),
            pictures.map { it.livePhoto },
        )
    }

    @Test
    fun `8k field alone does not convert static images or bypass media host allowlist`() {
        val status =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","pic_infos":{
                        "1":{"type":"pic","largest":{"url":"/media/static.jpg"},"video_8k":"/media/a.mp4"},
                        "2":{"largest":{"url":"/media/untyped.jpg"},"video_8k":"/media/b.mp4"},
                        "3":{"type":"livephoto","largest":{"url":"/media/blocked.jpg"},
                            "video_8k":"https://example.invalid/clip.mov"},
                        "4":{"type":"livephoto","largest":{"url":"/media/wrapper.jpg"},
                            "video_8k":"https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fexample.invalid%2Fclip.mov"}
                    }}""",
                ),
            )
        val pictures = requireNotNull(status).media.filterIsInstance<PostMedia.Picture>()
        assertEquals(4, pictures.size)
        assertTrue(pictures.all { it.livePhoto == null })
    }

    @Test
    fun `livephoto wrapper keeps valid outer url upgrades inner http and rejects unsafe variants`() {
        val exact =
            "https://video.weibo.com/media/play?extra=1%2B2&" +
                "livephoto=https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0015.mov%3FExpires%3D1%26ssig%3Da%252Bb%253D&tail=ok"
        val upgraded =
            "https://video.weibo.com/media/play?a=1%2B2&" +
                "livephoto=http%3A%2F%2Flivephoto.us.sinaimg.cn%2F0016.mov%3FExpires%3D2%26ssig%3Dc%252Bd&b=3"
        val status =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1002","pic_infos":{
                        "1":{"type":"livephoto","largest":{"url":"/media/1.jpg"},"video":"$exact"},
                        "2":{"type":"livephoto","largest":{"url":"/media/2.jpg"},"video":"$upgraded"},
                        "3":{"type":"livephoto","largest":{"url":"/media/3.jpg"},
                            "video":"https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fus.sinaimg.cn%2Fa.mov&livephoto=https%3A%2F%2Fus.sinaimg.cn%2Fb.mov"},
                        "4":{"type":"livephoto","largest":{"url":"/media/4.jpg"},
                            "video":"https://video.weibo.com/media/play?livephoto=$origin%2Fmedia%2Flocal.mov"},
                        "5":{"type":"livephoto","largest":{"url":"/media/5.jpg"},
                            "video":"https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fpassport.weibo.com%2Fclip.mov"},
                        "6":{"type":"livephoto","largest":{"url":"/media/6.jpg"},
                            "video":"https://video.weibo.com/media/play?livephoto=https%3A%2F%2Fuser%3Apass%40us.sinaimg.cn%2Fclip.mov"},
                        "7":{"type":"livephoto","largest":{"url":"/media/7.jpg"},
                            "video":"https://video.weibo.com/media/play?fid=1034:123"}
                    }}""",
                ),
            )
        val pictures = requireNotNull(status).media.filterIsInstance<PostMedia.Picture>()
        assertEquals(7, pictures.size)
        assertEquals(exact, pictures[0].livePhoto)
        assertEquals(
            "https://video.weibo.com/media/play?a=1%2B2&" +
                "livephoto=https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0016.mov%3FExpires%3D2%26ssig%3Dc%252Bd&b=3",
            pictures[1].livePhoto,
        )
        assertTrue(pictures.drop(2).all { it.livePhoto == null })
    }

    @Test
    fun `cached long text merge upgrades bare livephoto when fresh excerpt carries wrapper`() {
        val wrapped = "https://video.weibo.com/media/play?livephoto=https%3A%2F%2Flivephoto.us.sinaimg.cn%2F0015.mov"
        val bare = "https://livephoto.us.sinaimg.cn/0015.mov"
        val untouchableBare = "https://livephoto.us.sinaimg.cn/0099.mov"
        val cached =
            StatusEntity("1003", "full text", null)
                .toStatus()
                .copy(
                    details = PostDetails(true, AdSignals(false, null, null, null, false, false), null, null, true),
                    media =
                        listOf(
                            PostMedia.Picture("https://wx1.sinaimg.cn/large/a.jpg", bare, null),
                            PostMedia.Picture("https://wx1.sinaimg.cn/large/b.jpg", untouchableBare, null),
                        ),
                )
        val excerpt =
            cached.copy(
                text = "short text",
                details = cached.details.copy(isLongTextExpanded = false),
                media = listOf(PostMedia.Picture("https://wx1.sinaimg.cn/large/a.jpg", wrapped, null)),
            )
        val merged = excerpt.withCachedLongText(cached).media.filterIsInstance<PostMedia.Picture>()
        assertEquals(listOf(wrapped, untouchableBare), merged.map { it.livePhoto })
    }

    @Test
    fun `mixed video unwraps media_info and ranks distinct playback URLs`() {
        val status =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","mix_media_info":{"items":[{"type":"video","data":{"media_info":{
                         "playback_list":[{"play_info":{"url":"/media/sd.mp4","label":"480P"}}],
                         "mp4_720p_mp4":"/media/720.mp4","hevc_mp4_1080p":"/media/1080.mp4",
                         "mp4_hd_url":"/media/720.mp4","mp4_sd_url":"/media/sd.mp4"}}}]}}""",
                ),
            )
        val variants = requireNotNull(status).videos.single().variants
        assertEquals(listOf("1080.mp4", "720.mp4", "sd.mp4"), variants.map { it.url.substringAfterLast('/') })
        assertEquals("480P", variants.last().quality)
    }

    @Test
    fun scrubberSourcesNeverBecomePlayableQualities() {
        val parsed =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","page_info":{"media_info":{"stream_url":"/media/a.mp4","playback_list":[
                       {"meta":{"quality":"scrubber_hd"},"play_info":{"url":"/media/a.mp4"}},
                       {"play_info":{"url":"/media/b.mp4","meta":{"label":" Scrubber "}}},
                       {"quality_label":"SCRUBBER_SD","play_info":{"url":"/media/c.mp4"}},
                       {"play_info":{"url":"/media/d.mp4","quality_desc":"scrubber_hd"}},
                       {"play_info":{"url":"/media/e.mp4","quality_label":"180P"}},
                       {"play_info":{"url":"/media/f.mp4","quality_label":"高清"}}
                    ]}}}""",
                ),
            )
        val variants = requireNotNull(parsed).videos.single().variants
        assertEquals(listOf("180P", "高清"), variants.map { it.platformLabel })
    }

    @Test
    fun platformQualityKeepsLowAndHighFrameRateLabels() {
        val parsed =
            payloads.status(
                WeiboJson.parseToJsonElement(
                    """{"id":"1001","page_info":{"media_info":{"playback_list":[
                       {"meta":{"label":"标清"},"play_info":{"url":"/media/a.mp4","height":360}},
                       {"play_info":{"url":"/media/b.mp4","meta":{"quality_label":"1080P60"}}},
                       {"meta":{"is_show":0},"play_info":{"url":"/media/c.mp4"}},
                       {"type":"audio","play_info":{"url":"/media/d.mp4"}}
                    ]}}}""",
                ),
            )
        val variants = requireNotNull(parsed).videos.single().variants
        assertEquals(listOf("1080P60", "标清"), variants.map { it.platformLabel })
    }

    @Test
    fun `nested allGroups prefers gid and traverses titled containers`() {
        val response =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"groups":[
                    {"id":"102803","title":"热门","group":[{"id":"102804","title":"热门子栏目"}]},
                    {"id":"1","title":"我的关注","group":[
                        {"id":"8","gid":"0","title":"空分组"},
                        {"id":"9","list_id":"10000","gid":"10001","title":"好友圈"},
                        {"gid":"10002","title":"同事"}]}]}}""",
            )
        assertEquals(listOf(FeedGroup("10001", "好友圈"), FeedGroup("10002", "同事")), payloads.groups(response))
    }

    @Test
    fun `allGroups separates default system groups from custom user groups even when type is 20`() {
        val response =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"groups":[
                    {"title":"默认分组","group":[
                        {"gid":"1000112345","title":"全部关注","type":"1"},
                        {"gid":"1100012345","title":"最新微博","type":"20"},
                        {"gid":"1000912345","title":"互相关注","type":"9"},
                        {"gid":"1100112345","title":"原创","type":"20"},
                        {"gid":"1100212345","title":"视频","type":"20"}
                    ]},
                    {"title":"我的分组","group":[
                        {"gid":"4987654321","title":"数码朋友","type":"20"}
                    ]}]}}""",
            )
        val parsed = payloads.groups(response).associateBy(FeedGroup::name)
        assertFalse(requireNotNull(parsed["最新微博"]).isCustom)
        assertFalse(requireNotNull(parsed["原创"]).isCustom)
        assertFalse(requireNotNull(parsed["视频"]).isCustom)
        assertFalse(requireNotNull(parsed["互相关注"]).isCustom)
        assertTrue(requireNotNull(parsed["数码朋友"]).isCustom)
    }

    @Test
    fun `group response ignores unrelated nested metadata and distinguishes unavailable list`() {
        val response =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"groups":[{"gid":"501","title":"本人分组","type":20,
                    "recommend":{"gid":"777","title":"非分组数据","type":20}}],
                    "recommendations":[{"gid":"888","title":"推荐","type":20}]}}""",
            )
        assertEquals(listOf("501"), payloads.groups(response).map(FeedGroup::id))
        assertEquals(emptyList<FeedGroup>(), groupsOrNull(WeiboJson.parseToJsonElement("""{"data":{"groups":[]}}""")))
        assertNull(groupsOrNull(WeiboJson.parseToJsonElement("""{"data":{"unexpected":[]}}""")))
    }

    @Test
    fun `fixture permission metadata never authorizes an online group`() {
        val payload = fixture("groups")
        val online = requireNotNull(groupsOrNull(payload)).first { it.id == "501" }
        assertNull(online.canRename)
        assertNull(online.canDelete)
        val fixture = requireNotNull(groupsOrNull(payload, fixture = true)).first { it.id == "501" }
        assertEquals(true, fixture.canRename)
        assertEquals(true, fixture.canDelete)
    }

    @Test
    fun `profile relationship flags distinguish false from unknown`() {
        val cases =
            listOf(
                """"following":true,"follow_me":true""" to (true to true),
                """"following":true,"follow_me":false""" to (true to false),
                """"following":false,"follow_me":true""" to (false to true),
                """"following":false,"follow_me":false""" to (false to false),
                """"following":true""" to (true to null),
                """"follow_me":true""" to (null to true),
                """"following":true,"follow_me":null""" to (true to null),
                """"following":null,"follow_me":true""" to (null to true),
                """"following":2,"follow_me":"unknown"""" to (null to null),
                """"following":1,"follow_me":"0"""" to (true to false),
                """"following":"false","follow_me":"1"""" to (false to true),
            )
        for ((fields, expected) in cases) {
            val profile = requireNotNull(payloads.userProfile(WeiboJson.parseToJsonElement("""{"id":6005,$fields}""")))
            assertEquals(fields, expected, profile.following to profile.followMe)
        }
    }

    @Test
    fun `explicit verification flag controls badge independently of reason and unknown type`() {
        val user = """{"id":6005,"screen_name":"合成账号","verified":true,"verified_type":123}"""
        val profile = requireNotNull(DiscoveryPayloads.profile(WeiboJson.parseToJsonElement(user), null))
        assertTrue(profile.verified)
        assertEquals(123, profile.verificationType)
        val unverified =
            requireNotNull(
                DiscoveryPayloads.profile(
                    WeiboJson.parseToJsonElement(
                        """{"id":6005,"verified":false,"verified_reason":"合成说明","verified_type":123}""",
                    ),
                    null,
                ),
            )
        assertFalse(unverified.verified)
        assertEquals(123, unverified.verificationType)
        val post =
            requireNotNull(
                payloads.status(WeiboJson.parseToJsonElement("""{"id":1001,"user":$user,"text_raw":"合成"}""")),
            )
        assertTrue(post.author.verified)
        assertEquals(123, post.author.verificationType)
    }

    @Test
    fun `group metadata is parsed and export retains only allowlisted routes and substitute ids`() {
        val source =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"groups":[
                    {"gid":"501","title":"好友","type":20,"apipath":"/ajax/feed/friendstimeline"},
                    {"gid":"502","title":"频道","type":8888,"api_path":"feed/groupstimeline",
                     "container_id":"private-container"},
                    {"gid":"503","title":"外部","type":8888,"apipath":"https://example.com/feed/groupstimeline",
                     "containerid":"private-container"}]}}""",
            )
        val groups = payloads.groups(source)
        assertEquals("/ajax/feed/friendstimeline", groups[0].apiPath)
        assertEquals("feed/groupstimeline", groups[1].apiPath)
        assertEquals("private-container", groups[1].containerId)
        assertEquals("private-container", groups[2].containerId)

        val sanitized = FixtureSanitizer(emptySet()).sanitize(source, "groups")
        val replay = payloads.groups(sanitized)
        assertEquals(listOf("feed/friendstimeline", "feed/groupstimeline", null), replay.map(FeedGroup::apiPath))
        assertEquals(replay[1].containerId, replay[2].containerId)
        assertFalse(sanitized.toString().contains("private-container"))
        assertFalse(sanitized.toString().contains("example.com"))
    }

    @Test
    fun `nested status config only imports emoticons and normalizes their hosts`() {
        val response =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"emoticon":{"basic":[{"items":[
                    {"phrase":"[微笑]","url":"http://face.t.sinajs.cn/a.png"},
                    {"phrase":"期待","url":"//h5.sinaimg.cn/b.png"},
                    {"phrase":"[伪造]","url":"https://face.t.sinajs.cn.invalid/a.png"}
                ]}]},"other":{"phrase":"[无关配置]","url":"https://h5.sinaimg.cn/c.png"}}}""",
            )
        assertEquals(
            mapOf(
                "[微笑]" to Emoji("[微笑]", "https://face.t.sinajs.cn/a.png"),
                "[期待]" to Emoji("[期待]", "https://h5.sinaimg.cn/b.png"),
            ),
            payloads.emojis(response),
        )
    }

    @Test
    fun `discovers inline emojis from statuses and nested comments`() {
        val status =
            WeiboJson.parseToJsonElement(
                """{"ok":1,"data":{"statuses":[{"id":10,"text_raw":"[微笑]","text":
                    "<img alt='[微笑]' src='http://h5.sinaimg.cn/a.png'/>
                    <img alt='头像' src='//h5.sinaimg.cn/avatar'/>"}]}}""".replace("\n", ""),
            )
        val comment =
            WeiboJson.parseToJsonElement(
                """{"data":[{"id":12,"comments":[{"id":13,"text":
                    "<IMG src='//face.t.sinajs.cn/b.png' ALT='[开拍]'>
                    <img alt='[伪造]' src='//invalid.example/b.png'>"}]}]}""".replace("\n", ""),
            )
        assertEquals(mapOf("[微笑]" to Emoji("[微笑]", "https://h5.sinaimg.cn/a.png")), payloads.inlineEmojis(status))
        assertEquals(mapOf("[开拍]" to Emoji("[开拍]", "https://face.t.sinajs.cn/b.png")), payloads.inlineEmojis(comment))
    }

    @Test
    fun `rich text with only HTML renders image alt as a known emoji`() =
        runBlocking {
            val text = """开头<img class="face" src='http://h5.sinaimg.cn/a.png' alt="[微笑]"/>"""
            val emoji = Emoji("[微笑]", "https://h5.sinaimg.cn/a.png")
            val spans = RichText.parse(text, mapOf(emoji.shortcode to emoji))
            assertEquals(listOf(TextSpan.Plain("开头"), TextSpan.InlineEmoji(emoji.shortcode, emoji.url)), spans)
        }

    @Test
    fun `rich text parse trims trailing blank lines and zero-width spaces before attached media`() =
        runBlocking {
            val spans = RichText.parse("正文末尾<br/><br/> \u200B\u200B\u200B\n", emptyMap())
            assertEquals(listOf(TextSpan.Plain("正文末尾")), spans)
        }

    @Test
    fun `rich text URL parsing stops at Chinese text and unbalanced closing punctuation`() =
        runBlocking {
            val prose = "这条微博（http://t.cn/AXHRWC6v）里提到的观点。我告诉大家 PPT 上"
            assertEquals(
                listOf(
                    TextSpan.Plain("这条微博（"),
                    TextSpan.Accent("http://t.cn/AXHRWC6v"),
                    TextSpan.Plain("）里提到的观点。我告诉大家 PPT 上"),
                ),
                RichText.parse(prose, emptyMap()),
            )

            val wrapped = "参考 (https://example.com/path?a=1&b=2)."
            assertEquals(
                listOf(
                    TextSpan.Plain("参考 ("),
                    TextSpan.Accent("https://example.com/path?a=1&b=2"),
                    TextSpan.Plain(")."),
                ),
                RichText.parse(wrapped, emptyMap()),
            )

            val balanced = "详见 https://en.wikipedia.org/wiki/Kotlin_(language) 说明"
            assertEquals(
                listOf(
                    TextSpan.Plain("详见 "),
                    TextSpan.Accent("https://en.wikipedia.org/wiki/Kotlin_(language)"),
                    TextSpan.Plain(" 说明"),
                ),
                RichText.parse(balanced, emptyMap()),
            )
        }

    private fun fixture(name: String) =
        WeiboJson.parseToJsonElement(File("../fixtures/sanitized/$name.json").readText())
}
