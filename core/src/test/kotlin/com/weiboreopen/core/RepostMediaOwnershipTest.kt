package com.weiboreopen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RepostMediaOwnershipTest {
    private val payloads = WeiboPayloads("http://127.0.0.1:18765")

    @Test
    fun duplicateVideoBelongsToOriginalAcrossCacheAndExpansion() {
        val raw =
            WeiboJson.parseToJsonElement(
                """{
          "id":"1000","user":{"id":"6000","screen_name":"合成认证作者","verified":true},
          "page_info":{"page_id":"23044412345","media_info":{"stream_url":"/media/a.mp4"}},
          "retweeted_status":{"id":"999","mix_media_info":{"items":[
            {"id":"1034:12345","type":"video","data":{"media_info":{"stream_url_hd":"/media/b.mp4"}}}
          ]}}
        }""",
            )
        val post = requireNotNull(payloads.status(raw))
        assertTrue(post.author.verified)
        assertTrue(post.media.isEmpty())
        assertEquals(1, post.repost?.media?.size)
        val old = post.copy(media = requireNotNull(post.repost).media)
        assertTrue(
            old
                .toEntity()
                .toStatus()
                .media
                .isEmpty(),
        )
        val expanded = payloads.expandLongText(post, raw)
        assertTrue(expanded.media.isEmpty())
        assertEquals(1, expanded.repost?.media?.size)
    }

    @Test
    fun independentOuterMediaAndMixedIndicesArePreserved() {
        val raw =
            WeiboJson.parseToJsonElement(
                """{
          "id":"1000","mix_media_info":{"items":[
            {"type":"video","id":"1034:12345","data":{"media_info":{"stream_url":"/media/a.mp4"}}},
            {"type":"pic","data":{"largest":{"url":"/media/cover.jpg?photo=2"},"type":"gif"}}
          ]},"retweeted_status":{"id":"999","page_info":{"media_info":{"stream_url":"/media/a.mp4"}}}
        }""",
            )
        val post = requireNotNull(payloads.status(raw))
        assertEquals(1, post.media.size)
        assertEquals(1, post.mediaMeta.size)
        assertTrue(post.media.single() is PostMedia.Picture)
        assertTrue(post.mediaMeta.single().isGif)
        assertEquals(1, post.repost?.videos?.size)
    }
}
