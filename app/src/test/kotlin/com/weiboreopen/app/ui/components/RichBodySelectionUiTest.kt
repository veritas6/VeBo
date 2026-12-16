package com.weiboreopen.app.ui.components

import android.content.ClipboardManager
import android.widget.Magnifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.app.ui.detail.DetailCommentActions
import com.weiboreopen.app.ui.detail.DetailScreenActions
import com.weiboreopen.app.ui.detail.DetailUiState
import com.weiboreopen.app.ui.detail.StatusDetailItem
import com.weiboreopen.app.ui.detail.StatusDetailScreen
import com.weiboreopen.core.Author
import com.weiboreopen.core.FeedReadingPreferences
import com.weiboreopen.core.TextSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class RichBodySelectionUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun moreSheetKeepsFullCopyAndSystemShareWithoutSelectionDialog() {
        val actions = mutableListOf<StatusMoreAction>()
        val item = post(listOf(TextSpan.Plain("offline body")))
        compose.setContent {
            MaterialTheme {
                StatusMoreSheet(item, StatusMoreCapabilities(), actions::add, {})
            }
        }
        compose.onNodeWithText("选择文字").assertDoesNotExist()
        compose.onNodeWithText("复制正文").performClick()
        compose.onNodeWithText("分享").performClick()
        compose.runOnIdle { assertEquals(listOf(StatusMoreAction.CopyText, StatusMoreAction.ShareSystem), actions) }
    }

    @Test
    @Config(shadows = [SelectionMagnifierShadow::class])
    fun feedLongPressNeitherSelectsNorOpensButShortTapsStillWork() {
        val spans = listOf(TextSpan.Plain("before chosen after\n"), TextSpan.Accent(LINK))
        val item = post(spans)
        val opened = mutableListOf<String>()
        val links = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                StatusCard(item, cardActions({ opened.add(it) }, { links.add(it) }))
            }
        }
        val body = bodyNode(spans)
        val layout = textLayout(body)
        val text = layout.layoutInput.text.text
        val linkIndex = text.indexOf(LINK) + 8
        val link = layout.getBoundingBox(linkIndex).center
        body.performTouchInput { click(link) }
        compose.runOnIdle {
            assertEquals(listOf(LINK), links)
            assertTrue(opened.isEmpty())
        }
        val wordIndex = text.indexOf("chosen") + 2
        val word = layout.getBoundingBox(wordIndex).center
        body.performTouchInput { longClick(word) }
        compose.runOnIdle {
            assertTrue("long press must not open the detail", opened.isEmpty())
            assertEquals("long press must not activate a link", listOf(LINK), links)
        }
        assertNoSelectionHandles()
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            assertEquals(listOf(LINK), links)
        }
        body.performTouchInput { longClick(link) }
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            assertEquals("long press directly on link must not navigate", listOf(LINK), links)
        }
        assertNoSelectionHandles()
        body.performTouchInput { click(link) }
        compose.runOnIdle {
            assertTrue(opened.isEmpty())
            assertEquals("subsequent short tap must still navigate", listOf(LINK, LINK), links)
        }
    }

    private fun assertNoSelectionHandles() {
        compose
            .onAllNodes(
                SemanticsMatcher("selection handle") { node ->
                    node.config.any { it.key.name == "SelectionHandleInfo" }
                },
                useUnmergedTree = true,
            ).assertCountEquals(0)
    }

    @Test
    @Config(shadows = [SelectionMagnifierShadow::class])
    fun plainAndLinkedWordsRemainSelectableInDetail() {
        val spans = listOf(TextSpan.Plain("before chosen after\n"), TextSpan.Accent(LINK))
        compose.setContent {
            MaterialTheme {
                StatusDetailScreen(
                    DetailUiState(status = StatusDetailItem(post(spans))),
                    detailActions(cardActions({}, {})),
                )
            }
        }
        val body = bodyNode(spans)
        val layout = textLayout(body)
        val text = layout.layoutInput.text.text
        val linkIndex = text.indexOf(LINK) + 8
        body.performTouchInput { longClick(layout.getBoundingBox(text.indexOf("chosen") + 2).center) }
        assertEquals("chosen", copySelection(body))
        body.performTouchInput { longClick(layout.getBoundingBox(linkIndex).center) }
        val word = layout.getWordBoundary(linkIndex)
        assertEquals(text.substring(word.start, word.end), copySelection(body))
    }

    @Test
    fun originalAuthorBadgeUsesOwnVerificationAndDisplayPreference() {
        val item = post(listOf(TextSpan.Plain("离线转发")))
        val original =
            item.copy(
                id = "offline-original",
                author = Author("offline-original-author", "离线原作者", null, verified = true),
            )
        var card by mutableStateOf(item.copy(quote = StatusQuote.Visible(original)))
        var showVerified by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                val style = ReaderStyle(feedReading = FeedReadingPreferences(showVerified = showVerified))
                CompositionLocalProvider(LocalReaderStyle provides style) {
                    StatusCard(card, cardActions({}, {}))
                }
            }
        }
        val badges = compose.onAllNodesWithContentDescription("已认证", useUnmergedTree = true)
        badges.assertCountEquals(1)
        compose.runOnIdle { showVerified = false }
        badges.assertCountEquals(0)
        compose.runOnIdle {
            showVerified = true
            val unverified = original.copy(author = original.author.copy(verified = false))
            card = item.copy(quote = StatusQuote.Visible(unverified))
        }
        badges.assertCountEquals(0)
        compose.runOnIdle {
            card = item.copy(author = item.author.copy(verified = true), quote = StatusQuote.Visible(original))
        }
        badges.assertCountEquals(2)
    }

    @Test
    @Config(shadows = [SelectionMagnifierShadow::class])
    fun expandedDetailCopiesRangeContainingLinkAndInlineEmojiBeyondPreview() {
        val preview = listOf(TextSpan.Plain("line one\nline two\nline three\nline four\nline five\nline six"))
        val full =
            preview +
                listOf(
                    TextSpan.Plain("\nstart "),
                    TextSpan.Accent(LINK),
                    TextSpan.Plain(" "),
                    TextSpan.InlineEmoji("[期待]", "android.resource://android/drawable/btn_star_big_on"),
                    TextSpan.Plain(" end\nunselected tail"),
                )
        val item = post(preview, isLongText = true)
        var detail by mutableStateOf(false)
        val links = mutableListOf<String>()
        val actions = cardActions({ detail = true }, { links.add(it) })
        compose.setContent {
            MaterialTheme {
                if (detail) {
                    StatusDetailScreen(
                        DetailUiState(status = StatusDetailItem(item, longTextSpans = full)),
                        detailActions(actions),
                    )
                } else {
                    StatusCard(item, actions)
                }
            }
        }
        bodyNode(full).assertDoesNotExist()
        compose.onNodeWithText("展开全文").performClick()
        val body = bodyNode(full)
        val layout = textLayout(body)
        val text = layout.layoutInput.text.text
        val start = layout.getBoundingBox(text.indexOf("start") + 2).center
        val endBox = layout.getBoundingBox(text.indexOf(" end") + 3)
        val end = Offset(endBox.right - endBox.width / 4, endBox.center.y)
        body.performTouchInput {
            down(start)
            advanceEventTime(650)
            moveTo(Offset(start.x + 1, start.y))
            moveTo(end)
            up()
        }
        val copied = copySelection(body)
        assertEquals("start $LINK [期待] end", copied)
        assertTrue(copied, copied.contains("$LINK [期待]"))
        assertFalse(copied, copied.contains("line six"))
        assertFalse(copied, copied.contains("unselected tail"))
        compose.runOnIdle { assertTrue(links.isEmpty()) }
    }

    private fun bodyNode(spans: List<TextSpan>): SemanticsNodeInteraction =
        compose.onNodeWithText(spans.joinToString("") { it.text }, useUnmergedTree = true)

    private fun textLayout(body: SemanticsNodeInteraction): TextLayoutResult {
        val action = body.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        val layouts = mutableListOf<TextLayoutResult>()
        compose.runOnIdle { assertTrue(action?.invoke(layouts) == true) }
        return layouts.single()
    }

    private fun copySelection(body: SemanticsNodeInteraction): String {
        val clipboard =
            requireNotNull(RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java))
        compose.runOnIdle { clipboard.clearPrimaryClip() }
        body.performKeyInput {
            keyDown(Key.CtrlLeft)
            pressKey(Key.C)
            keyUp(Key.CtrlLeft)
        }
        return compose.runOnIdle {
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()
                .orEmpty()
        }
    }

    private fun post(
        spans: List<TextSpan>,
        isLongText: Boolean = false,
    ) = StatusCardItem("offline-post", Author("offline-author", "离线作者", null), "刚刚", spans, isLongText = isLongText)

    private fun cardActions(
        onOpen: (String) -> Unit,
        onLink: (String) -> Unit,
    ): StatusCardActions =
        StatusCardActions(
            RichTextActions({}, {}, onLink),
            onOpen,
            { _, _ -> },
            { _, _ -> },
            { _, _ -> },
            { _, _ -> },
            {},
        )

    private fun detailActions(actions: StatusCardActions) =
        DetailScreenActions(
            actions,
            DetailCommentActions({}, {}, {}, { _, _ -> }, {}, {}, {}),
            {},
            {},
            {},
            {},
        )

    // Robolectric 4.15.1 cannot render the API 33 Magnifier's native BLAST surface.
    // Only isolate the platform pixel preview; Compose still handles actual touch, selection
    // geometry and clipboard writes. Magnifier appearance is covered by the independent phone run.
    @Implements(Magnifier::class, minSdk = 33, maxSdk = 33)
    class SelectionMagnifierShadow {
        @Implementation
        fun show(
            sourceCenterX: Float,
            sourceCenterY: Float,
        ) {
            require(sourceCenterX.isFinite() && sourceCenterY.isFinite())
        }

        @Implementation
        fun show(
            sourceCenterX: Float,
            sourceCenterY: Float,
            magnifierCenterX: Float,
            magnifierCenterY: Float,
        ) {
            show(sourceCenterX, sourceCenterY)
            require(magnifierCenterX.isFinite() && magnifierCenterY.isFinite())
        }
    }

    private companion object {
        const val LINK = "https://example.test/item"
    }
}
