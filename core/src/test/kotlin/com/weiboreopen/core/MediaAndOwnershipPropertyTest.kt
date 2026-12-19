package com.weiboreopen.core

import com.weiboreopen.core.engine.deterministicMediaStem
import com.weiboreopen.testing.forAll
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_REQ_TOO_LONG
import java.net.HttpURLConnection.HTTP_UNAUTHORIZED
import kotlin.random.Random

class MediaAndOwnershipPropertyTest {
    private val payloads = WeiboPayloads()

    @Test
    fun `BUG-086 BUG-087 INV-06 parent pollution and explicit attachment lists agree in both reply paths`() {
        forAll("BUG-086/087 INV-06 attachments", COMMENT_SEED, generate = { random ->
            Triple(random.token(), random.nextBoolean(), random.nextBoolean())
        }) { (suffix, inLink, referenceParent) ->
            val root = pid("A", suffix)
            val own = pid("B", suffix)
            val unrelated = pid("C", suffix)
            val selected = if (referenceParent && inLink) root else own
            val info = """"pic_ids":["$selected"],"pic_infos":{${entry(selected)},${entry(unrelated)}}"""
            val plain = "回复 https://t.cn/News$suffix"
            val kept = "https://t.cn/Keep$suffix"
            val rootLink = """{"short_url":"https://t.cn/Root$suffix","pic_url":"${image(root)}"}"""
            val fields =
                if (inLink) {
                    """"text_raw":"$plain $kept","url_struct":[$rootLink,{"short_url":"$kept",$info}]"""
                } else {
                    """"text_raw":"$plain",$info,"url_struct":[$rootLink]"""
                }
            val attached = """{"id":"2","rootid":"1",$fields}"""
            val inherited = """{"id":"3","rootid":"1","text_raw":"$plain","pic_url":"${image(root)}"}"""
            val children = "$attached,$inherited"
            val outer = """{"id":"1","pic_url":"${image(root)}","comments":[$children]}"""
            val parent = payloads.comments(Json.parseToJsonElement("""{"data":[$outer]}""")).comments.single()
            assertEquals(listOf(image(root)), parent.pictureUrls)
            val page = Json.parseToJsonElement("""{"data":[$children]}""")
            val replies = payloads.replies(page, rootPictureUrls = parent.pictureUrls).comments
            for (rows in listOf(parent.replies, replies)) {
                assertEquals(listOf("2", "3"), rows.map { it.id })
                assertEquals(listOf(image(selected)), rows.first().pictureUrls)
                assertEquals(image(selected), rows.first().picUrl)
                assertTrue(rows.last().pictureUrls.isEmpty())
                assertNull(rows.last().picUrl)
                assertTrue(rows.all { it.text == plain })
            }
        }
    }

    @Test
    fun `BUG-091 BUG-092 INV-08 original owns duplicates and metadata follows the retained picture`() {
        forAll("BUG-091/092 INV-08", OWNERSHIP_SEED, generate = ::pictureCase) { (suffix, reverse) ->
            val common = pid("A", suffix)
            val outer = pid("B", suffix)
            val quoted = pid("C", suffix)
            val rows = listOf(picture(common), picture(outer, gif = true))
            val ordered = if (reverse) rows.reversed() else rows
            val base = """"id":"2","pics":[${ordered.joinToString()}]"""
            val original = """{"id":"1","pics":[${picture(quoted)},${picture(common)}]}"""
            val post = status("""{$base,"retweeted_status":$original}""")
            assertEquals(listOf(image(outer)), post.pictureUrls())
            assertTrue(post.mediaMeta.single().isGif)
            val repost = requireNotNull(post.repost)
            assertEquals(listOf(image(quoted), image(common)), repost.pictureUrls())
            assertEquals(repost.media.size, repost.mediaMeta.size)
            assertEquals(post, post.withOwnedMedia())
            val nullable = status("""{$base,"retweeted_status":null}""")
            assertNull(nullable.repost)
            assertEquals(status("{$base}"), nullable)
        }
    }

    @Test
    fun `BUG-091 BUG-092 INV-07 inherited short codes match exactly in either prefix direction`() {
        forAll("BUG-091/092 INV-07", CODE_SEED, generate = ::pictureCase) { (suffix, reverse) ->
            val short = "Abc$suffix"
            val longer = "${short}d"
            val ownCode = if (reverse) longer else short
            val quotedCode = if (reverse) short else longer
            val ownPic = image(pid("A", suffix))
            val quotedPic = image(pid("B", suffix))
            val first = """{"short_url":"https://t.cn/$ownCode","pic_url":"$ownPic"}"""
            val second = """{"short_url":"https://t.cn/$quotedCode","pic_url":"$quotedPic"}"""
            val quoted = """{"id":"1","text_raw":"原文 https://t.cn/$quotedCode"}"""
            val outer = """"id":"2","text_raw":"分享 https://t.cn/$ownCode","url_struct":[$first,$second]"""
            val post = status("""{$outer,"retweeted_status":$quoted}""")
            assertEquals(listOf(ownPic), post.pictureUrls())
            assertEquals(setOf("t.cn/$ownCode"), post.pictureLinks.keys)
            val original = requireNotNull(post.repost)
            assertEquals(listOf(quotedPic), original.pictureUrls())
            assertEquals(setOf("t.cn/$quotedCode"), original.pictureLinks.keys)
        }
    }

    @Test
    fun `BUG-099 BUG-100 BUG-101 media URLs are canonical allowlisted and credential free`() {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor(SinaRefererInterceptor({ "fixture" }, null))
                .addInterceptor { chain ->
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(HTTP_OK)
                        .message("fixture")
                        .body("".toResponseBody())
                        .build()
                }.build()
        forAll("BUG-099/100/101 media boundary", URL_SEED, generate = { random ->
            Triple(hosts.random(random), random.token(), schemes.random(random))
        }) { (host, suffix, scheme) ->
            val path = "$host/large/$suffix.jpg"
            val expected = "https://$path"
            assertEquals(expected, mediaUrl("$scheme//$path"))
            assertEquals(expected, mediaUrl(mediaUrl(expected)))
            assertNull(mediaUrl("https://$host.invalid/$suffix"))
            assertNull(mediaUrl("https://fixture@$path"))
            assertNull(mediaUrl("https://notweibo.com/$suffix"))
            val request = Request.Builder().url(expected)
            credentials.forEach { request.header(it, "synthetic-$suffix") }
            client.newCall(request.build()).execute().use { response ->
                val sent = response.request
                credentials.forEach { assertNull(sent.header(it)) }
                assertEquals(WEIBO_HOME, sent.header("Referer"))
                assertEquals(expected, sent.url.toString())
            }
        }
    }

    @Test
    fun `BUG-102 BUG-103 BUG-104 BUG-105 LivePhoto accepts one exact parameter and stable signed identity`() {
        forAll("BUG-102/103/104/105 LivePhoto", LIVE_SEED, generate = { it.token() to it.token() }) { (id, key) ->
            val path = "//video.weibocdn.com/media/$id.mov"
            val signed = "https:$path?Expires=$id&ssig=$key&kid=1"
            val wrapped = wrap(signed.replaceFirst("https:", "http:"))
            val parsed = requireNotNull(parseLivePhotoWrapper(wrapped))
            assertEquals(signed, parsed.mediaUrl)
            assertEquals(signed, parsed.requestUrl.toHttpUrl().queryParameter("livephoto"))
            assertEquals(parsed, parseLivePhotoWrapper(parsed.requestUrl))
            val renewed = wrap("https:$path?Expires=$key&ssig=${key}a&kid=2")
            assertEquals(deterministicMediaStem(signed), deterministicMediaStem(renewed))
            assertEquals(deterministicMediaStem(wrapped), deterministicMediaStem(renewed))
            assertNull(parseLivePhotoWrapper(wrap(wrapped)))
            assertNull(parseLivePhotoWrapper("$wrapped&livephoto=$id"))
            assertNull(parseLivePhotoWrapper("$wrapped&LivePhoto=$id"))
            assertNull(parseLivePhotoWrapper(wrapped.replace("livephoto=", "LivePhoto=")))
            assertNull(parseLivePhotoWrapper(wrap("https://weibo.com/login/$id")))
            assertNull(parseLivePhotoWrapper(wrap("https://127.0.0.1/$id")))
        }
    }

    @Test
    fun `BUG-107 BUG-108 recovery rejects challenges and spends at most one retry`() {
        forAll("BUG-107/108 recovery", RETRY_SEED, generate = { random ->
            Triple(random.token(), signatures.random(random), random.nextBoolean())
        }) { (id, parameter, gone) ->
            val recovery = VideoUrlRecovery()
            val url = "https://video.weibocdn.com/$id.mp4"
            val signed = "$url?$parameter=$id"
            assertFalse(recovery.start(HTTP_UNAUTHORIZED, signed))
            assertFalse(recovery.start(HTTP_REQ_TOO_LONG, signed))
            assertFalse(recovery.start(HTTP_FORBIDDEN, url))
            assertFalse(recovery.start(HTTP_FORBIDDEN, "$url?$parameter="))
            assertTrue(if (gone) recovery.start(HTTP_GONE, url) else recovery.start(HTTP_FORBIDDEN, signed))
            assertFalse(recovery.start(HTTP_GONE, url))
            assertFalse(recovery.start(HTTP_FORBIDDEN, signed))
            assertNull(recovery.replacement(listOf(url), 0, url))
            assertEquals(signed, recovery.replacement(listOf(signed), 0, url))
        }
    }

    @Test
    fun `BUG-108 INV-11 scrubber URLs cannot return via another stream or fallback`() {
        forAll("BUG-108 INV-11 scrubber", SCRUB_SEED, generate = { random ->
            Triple(random.token(), random.nextBoolean(), random.nextBoolean())
        }) { (id, innerLabel, includeReal) ->
            val outer = "https://video.weibocdn.com/outer$id.mp4"
            val inner = "https://video.weibocdn.com/inner$id.mp4"
            val real = "https://video.weibocdn.com/full$id.mp4"
            val marker = """"quality_label":"Scrubber_hd","""
            val inside = if (innerLabel) marker else ""
            val outside = if (innerLabel) "" else marker
            val scrub = """{$outside"url":"$outer","play_info":{$inside"url":"$inner"}}"""
            val valid = if (includeReal) """,{"url":"$real"}""" else ""
            val list = """[$scrub,{"url":"$outer"},{"play_info":{"url":"$inner"}}$valid]"""
            val info = """{"playback_list":$list,"stream_url":"$inner","stream_url_hd":"$outer"}"""
            val post = status("""{"id":"$id","page_info":{"media_info":$info}}""")
            val variants = post.videos.flatMap { video -> video.variants.map { it.url } }
            assertEquals(if (includeReal) listOf(real) else emptyList<String>(), variants)
        }
    }

    @Test
    fun `BUG-120 avatar identity ignores signature changes but retains version and transform`() {
        forAll("BUG-120 avatar", AVATAR_SEED, generate = { random ->
            Triple(random.token(), random.token(), signatures.shuffled(random))
        }) { (id, version, names) ->
            val base = "https://wx1.sinaimg.cn/avatar/$id.jpg?v=$version&size=small"
            val first = names.joinToString("&") { "$it=$id" }
            val renewed = names.reversed().joinToString("&") { "${it.uppercase()}=${version}a" }
            assertEquals("avatar:$base", avatarCacheKey("$base&$first"))
            assertEquals("avatar:$base", avatarCacheKey("$base&$renewed"))
            assertNull(avatarCacheKey(base))
        }
    }

    private fun pictureCase(random: Random) = random.token() to random.nextBoolean()

    private fun Random.token() = nextInt(TOKEN_LIMIT).toString()

    private fun status(json: String) = requireNotNull(payloads.status(Json.parseToJsonElement(json)))

    private fun Status.pictureUrls() = media.map { (it as PostMedia.Picture).url }

    private fun pid(
        prefix: String,
        token: String,
    ) = "abcdef123y$prefix${token.padStart(PID_SUFFIX, '0')}"

    private fun image(id: String) = "https://wx1.sinaimg.cn/large/$id.jpg"

    private fun entry(id: String) = """"$id":${picture(id)}"""

    private fun picture(
        id: String,
        gif: Boolean = false,
    ) = """{"large":{"url":"${image(id)}"},"type":"${if (gif) "gif" else "pic"}"}"""

    private fun wrap(url: String) =
        "https://video.weibo.com/media/play"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("livephoto", url)
            .build()
            .toString()

    private companion object {
        const val COMMENT_SEED = 86087L
        const val OWNERSHIP_SEED = 91092L
        const val CODE_SEED = 91007L
        const val URL_SEED = 99101L
        const val LIVE_SEED = 102105L
        const val RETRY_SEED = 107108L
        const val SCRUB_SEED = 108011L
        const val AVATAR_SEED = 120001L
        const val TOKEN_LIMIT = 100000
        const val PID_SUFFIX = 21
        val hosts = listOf("weibo.com", "video.weibo.com", "wx1.sinaimg.cn", "tv.weibocdn.com", "face.t.sinajs.cn")
        val schemes = listOf("http:", "https:", "", "HTTP:")
        val signatures = listOf("Expires", "ssig", "kid")
        val credentials =
            listOf("Cookie", "Cookie2", "Authorization", "Proxy-Authorization", "X-XSRF-TOKEN", "XSRF-TOKEN")
    }
}
