package com.weiboreopen.app

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.app.ui.detail.CommentItem
import com.weiboreopen.app.ui.detail.CommentMenuTarget
import com.weiboreopen.app.ui.detail.commentReportUrl
import com.weiboreopen.app.ui.detail.commentRepostPrefill
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.Author
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.Status
import com.weiboreopen.core.TextSpan
import com.weiboreopen.core.WeiboComposer
import com.weiboreopen.testing.Shrinkers
import com.weiboreopen.testing.forAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.UUID

class DraftAndSharePropertyTest {
    @Test
    fun commentRepostKeysSeparateBothIdentifiersAndOrdinaryReposts() {
        forAll(
            name = "BUG-033 comment repost key boundaries",
            seed = REPOST_SEED,
            generate = { it.nextInt(1, Int.MAX_VALUE).toString() to it.nextInt(1, Int.MAX_VALUE).toString() },
        ) { (status, comment) ->
            // The middle two pairs collide if the separator between IDs is lost.
            val keys =
                listOf(
                    commentRepostDraftId(status, comment),
                    commentRepostDraftId("${status}1", comment),
                    commentRepostDraftId(status, "1$comment"),
                    ComposeUiState(ComposeMode.Repost(status, "")).effectiveDraftId,
                )
            assertEquals(keys.size, keys.toSet().size)
            assertEquals("repost-comment:$status:$comment", keys.first())
        }
    }

    @Test
    fun sharesWithTheSamePrefixPersistUnderTheirFullUuids() {
        forAll(
            name = "INV-05 shared prefix",
            seed = SHARE_SEED,
            generate = { UUID(it.nextLong(), it.nextLong()) },
        ) { first ->
            val second = UUID(first.mostSignificantBits, first.leastSignificantBits xor 1L)
            val saved = mutableListOf<String>()
            val composer =
                Proxy.newProxyInstance(javaClass.classLoader, arrayOf(WeiboComposer::class.java)) { _, method, args ->
                    check(method.name == "saveDraft")
                    saved.add((args.first() as DraftPost).id)
                    Unit
                } as WeiboComposer
            runBlocking {
                for (id in listOf(first, second)) {
                    val editor = DraftEditor(this, composer)
                    editor.openPersistedShare(id.toString()) { ClaimedShare("分享", emptyList()) }
                    assertEquals("share:$id", editor.state.value?.effectiveDraftId)
                }
            }
            assertEquals(listOf("share:$first", "share:$second"), saved)
        }
    }

    @Test
    fun unsupportedDraftOptionsSurviveRestorationAndBlockSubmission() {
        forAll(
            name = "BUG-035 unsupported publishing options",
            seed = OPTIONS_SEED,
            generate = { random ->
                ContentDeclaration.entries.filterNot { it == ContentDeclaration.Unselected }.random(random)
            },
        ) { declaration ->
            val ready = ComposeUiState(text = "正文")
            assertNotNull(ready.beginSubmission())
            val blocked =
                listOf(
                    ready.setVisibility(null),
                    ready.setDeclaration(declaration),
                    ready.setDeclaration(ContentDeclaration.Unrecognized),
                    ready.copy(contentWarning = true),
                    ready.setVideo("content://clip"),
                )
            for (state in blocked) {
                val restored = state.toDraft().toComposeState(state.mode)
                assertEquals(state.copy(draftId = restored.draftId), restored)
                assertFalse(restored.canSubmit)
                assertNotNull(restored.unsupportedPublishReason)
                assertNull(restored.beginSubmission())
            }
        }
    }

    @Test
    fun attachmentMovesPreserveMultiplicityAndRejectInvalidIndices() {
        forAll(
            name = "BUG-036 attachment permutation",
            seed = MOVE_SEED,
            generate = { random ->
                val count = random.nextInt(1, POST_LIMIT + 1)
                val images = List(count) { "content://image/${random.nextInt(count)}" }
                Triple(images, random.nextInt(count), random.nextInt(count))
            },
        ) { (images, from, to) ->
            val original = ComposeUiState(imageUris = images)
            val moved = original.moveImage(from, to)
            assertEquals(images.sorted(), moved.imageUris.sorted())
            assertEquals(images[from], moved.imageUris[to])
            assertEquals(original, moved.moveImage(to, from))
            for (invalid in listOf(-1, images.size, Int.MAX_VALUE)) {
                assertEquals(original, original.moveImage(invalid, to))
                assertEquals(original, original.moveImage(from, invalid))
            }
        }
    }

    @Test
    fun imageImportCapsAndValidationAgreeAcrossModes() {
        forAll(
            name = "BUG-039 attachment limits",
            seed = LIMIT_SEED,
            generate = { it.nextInt(POST_LIMIT * 2 + 1) },
            shrink = Shrinkers::shrinkInt,
        ) { count ->
            val inputs = List(count) { "content://image/$it" }
            for ((mode, limit) in listOf(ComposeMode.NewPost to POST_LIMIT, ComposeMode.Comment("1", "") to 1)) {
                val draft = ComposeUiState(mode, text = "正文")
                val added = draft.addImages(inputs + "" + inputs)
                assertEquals(inputs.take(limit), added.imageUris)
                assertEquals(count < limit, added.canAddImages)
                assertTrue(added.canSubmit)
                assertEquals(count <= limit, draft.copy(imageUris = inputs).canSubmit)
            }
        }
    }

    @Test
    fun insertingToolsAndImmediatelyUndoingRestoresUnicodeAndSelection() {
        // The session snapshot is file-private in ComposeSheet. Exercise the real record/consume pair.
        val type = Class.forName("com.weiboreopen.app.ui.compose.EditorUndoState")
        val constructor = type.getDeclaredConstructor().apply { isAccessible = true }
        val record = type.declaredMethods.single { it.name == "record" }.apply { isAccessible = true }
        val available = type.declaredMethods.single { it.name == "available" }.apply { isAccessible = true }
        val consume = type.declaredMethods.single { it.name == "consume" }.apply { isAccessible = true }
        forAll(
            name = "BUG-040 Unicode tool selection",
            seed = TOOL_SEED,
            generate = { random ->
                val text = "🙂" + "甲🚀é".repeat(random.nextInt(POST_LIMIT)) + "🌙"
                Triple(text, random.nextInt(text.length + 1), random.nextInt(text.length + 1))
            },
        ) { (text, start, end) ->
            val draft = ComposeUiState(text = text)
            val inserted = draft.insertEmoji("[微笑]", start, end)
            assertTrue(inserted.text != text)
            assertTrue(inserted.text.contains("[微笑]"))
            inserted.text.encodeToByteArray(throwOnInvalidSequence = true)
            val before = TextFieldValue(text, TextRange(start, end))
            val undo = constructor.newInstance()
            record.invoke(undo, draft.mode, before, inserted.text)
            val snapshot = requireNotNull(available.invoke(undo, inserted.text))
            assertEquals(before, consume.invoke(undo, snapshot))
            assertNull(consume.invoke(undo, snapshot))
        }
    }

    @Test
    fun summariesKeepWholeCodePointsAtTheTruncationBoundary() {
        forAll(
            name = "INV-12 Unicode draft summary",
            seed = SUMMARY_SEED,
            generate = { it.nextInt(SUMMARY_LIMIT + 1) },
            shrink = Shrinkers::shrinkInt,
        ) { count ->
            val prefix = "甲".repeat(count) + "🚀".repeat(SUMMARY_LIMIT - count)
            val status =
                Status(
                    id = "post",
                    mblogId = "post",
                    author = Author("author", "甲", null),
                    text = prefix + "🌙尾",
                    createdAt = null,
                    details = PostDetails(false, AdSignals(false, null, null, null, false, false), false, false),
                    media = emptyList(),
                    repost = null,
                    textIsRaw = true,
                )
            assertEquals(prefix, status.targetSummary())
            assertEquals(prefix, status.copy(text = prefix).targetSummary())
        }
    }

    @Test
    fun commentPrefillIncludesTheRootExactlyOnce() {
        forAll(
            name = "BUG-089 quote chain",
            seed = QUOTE_SEED,
            generate = { it.nextInt().toString() },
            shrink = Shrinkers::shrinkString,
        ) { suffix ->
            val root = comment("1", "楼主$suffix", "原文🌙")
            val reply = comment("2", "回复者", "正文$suffix")
            val quote = "//@楼主$suffix:原文🌙"
            val chain = "//@回复者:正文$suffix $quote"
            assertEquals(quote, commentRepostPrefill(CommentMenuTarget(root)))
            assertEquals(quote, commentRepostPrefill(CommentMenuTarget(root, root.copy())))
            assertEquals(chain, commentRepostPrefill(CommentMenuTarget(reply, root)))
            val quoted = comment("2", "回复者", "正文$suffix $quote")
            assertEquals(chain, commentRepostPrefill(CommentMenuTarget(quoted, root)))
        }
    }

    @Test
    fun complaintRejectsAnythingOutsideAsciiDecimalIds() {
        forAll(
            name = "BUG-089 complaint ID validation",
            seed = REPORT_SEED,
            generate = { it.nextLong(1, Long.MAX_VALUE).toString() },
        ) { id ->
            assertNull(commentReportUrl(""))
            for (invalid in listOf(" ", "-", "a", "１", "٣", "&type=1", "\n", "/")) {
                assertNull(commentReportUrl(invalid + id))
                assertNull(commentReportUrl(id + invalid))
            }
        }
    }

    private fun comment(
        id: String,
        name: String,
        text: String,
    ) = CommentItem(id, Author(id, name, null), listOf(TextSpan.Plain(" $text ")), "")

    private companion object {
        const val POST_LIMIT = 9
        const val SUMMARY_LIMIT = 140
        const val REPOST_SEED = 3301L
        const val SHARE_SEED = 3302L
        const val OPTIONS_SEED = 3501L
        const val MOVE_SEED = 3601L
        const val LIMIT_SEED = 3901L
        const val TOOL_SEED = 4001L
        const val SUMMARY_SEED = 1201L
        const val QUOTE_SEED = 8901L
        const val REPORT_SEED = 8902L
    }
}
