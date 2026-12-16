package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CommentAttachmentLoopbackTest {
    @Test
    fun uploadedPictureSurvivesReceiptAndFreshReadsInBothCommentOrders() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val jpeg = File("../fixtures/sanitized/media/cover.jpg").readBytes()
                val pid = requireNotNull(payloads.writeResult(api.uploadPicture(jpeg, "image/jpeg"), upload = true).id)
                val expected = listOf("${server.origin}/media/cover.jpg")
                val plain = payloads.writeResult(api.createComment("1005", "文字对照"))
                val withImage = payloads.writeResult(api.createComment("1005", "合成图片评论", picId = pid))
                assertTrue(withImage.success)
                assertEquals(expected, requireNotNull(withImage.comment).pictureUrls)
                val reader = WeiboAjaxClient(server.origin, allowLoopback = true)
                for (order in listOf(CommentOrder.Hot, CommentOrder.Latest)) {
                    val result = reader.comments("1005", "6005", order = order)
                    val rows = payloads.comments(result.payload()).comments
                    val saved = rows.single { it.id == withImage.id }
                    assertEquals("合成图片评论", saved.text)
                    assertEquals(expected, saved.pictureUrls)
                    assertTrue(rows.single { it.id == plain.id }.pictureUrls.isEmpty())
                }
            }
        }

    @Test
    fun missingOrMultiplePictureIdsDoNotSilentlyBecomeTextOnlyComments() =
        runBlocking {
            openFixtures().use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val payloads = WeiboPayloads(server.origin)
                val before = payloads.comments(api.comments("1005", "6005").payload())
                val upload = api.uploadPicture(File("../fixtures/sanitized/media/cover.jpg").readBytes(), "image/jpeg")
                val id = requireNotNull(payloads.writeResult(upload, upload = true).id)
                for (invalid in listOf("never-uploaded", "$id,$id")) {
                    val result = api.createComment("1005", "应拒绝的合成评论", asJson = true, picId = invalid)
                    assertFalse(payloads.writeResult(result).success)
                }
                assertEquals(before, payloads.comments(api.comments("1005", "6005").payload()))
            }
        }
}
