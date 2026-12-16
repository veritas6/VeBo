package com.weiboreopen.app.ui.messages

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageEntry
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.Emoji
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirectMessagePressMenuTest {
    @get:Rule
    val compose = createComposeRule()

    private val peer = Author("fixture", "合成会话", null)
    private val thread = DirectMessageThread(peer, "离线消息", null)
    private val actions = mutableListOf<MessagesAction>()
    private val copied = mutableListOf<String>()
    private val opened = mutableListOf<String>()
    private val deleted = mutableListOf<DirectMessageEntry>()
    private val plain = DirectMessageEntry("plain", peer.id, "好", null, false)
    private val single = DirectMessageEntry("single", peer.id, "http://t.cn/fixture", null, true)
    private val mixed = DirectMessageEntry("mixed", peer.id, "甲 http://t.cn/one\n乙 https://t.cn/two。", null, false)

    @Test
    fun threadUsesTheRightSidePressAndKeepsDeleteConfirmation() {
        val row = showThread()
        row.assertHasClickAction().performTouchInput { click() }
        assertEquals(listOf(MessagesAction.OpenThread(thread)), actions)
        row.holdNearCorner(right = true, bottom = false)
        compose.onNodeWithText("删除会话").performClick()
        compose.onNodeWithText("删除私信会话？").assertExists()
        assertEquals(listOf(MessagesAction.OpenThread(thread)), actions)
        compose.onNodeWithText("删除会话").performClick()
        assertEquals(MessagesAction.DeleteThread(thread), actions.last())
    }

    @Test
    fun menuStaysAtTheOriginalPressWhenTheKeyboardMovesTheRow() {
        val shifted = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.offset(y = if (shifted.value) 280.dp else 120.dp)) {
                    ThreadRow(thread, { actions.add(it) })
                }
            }
        }
        val row = compose.onNodeWithText(peer.name)
        val center = row.fetchSemanticsNode().boundsInRoot.center
        row.performTouchInput { longClick() }
        assertAnchor(center)
        compose.runOnIdle { shifted.value = true }
        compose.waitForIdle()
        assertAnchor(center)
    }

    @Test
    fun cancelledThreadPressDoesNotLeakIntoAccessibilityLongClick() {
        val row = showThread()
        row.performTouchInput {
            down(centerRight)
            moveTo(Offset(center.x, -height.toFloat()))
            cancel()
        }
        compose.onNodeWithText("删除会话").assertDoesNotExist()
        assertTrue(actions.isEmpty())
        assertEquals("会话选项", row.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)
        row.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithText("删除会话").assertExists()
        assertAnchor(row.fetchSemanticsNode().boundsInRoot.center)
    }

    @Test
    fun bubblePaddingAcceptsLongPressOnBothSidesWithoutOpeningLinks() {
        showChat()
        val entries = listOf(plain, single, mixed)
        entries.forEachIndexed { index, entry ->
            val bubble = compose.onNodeWithText(entry.singleLink?.label ?: entry.text)
            val bounds = bubble.getUnclippedBoundsInRoot()
            assertTrue(bounds.right - bounds.left >= 48.dp)
            assertTrue(bounds.bottom - bounds.top >= 48.dp)
            bubble.holdNearCorner(right = index != 0, bottom = index != 1)
            compose.onNodeWithText("复制").performClick()
        }
        assertEquals(entries.map { it.text }, copied)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun multilineLinksUseTheActualGlyphBoundsAndIgnorePaddingAndCancelledTaps() {
        showChat()
        val bubble = compose.onNodeWithText(mixed.text)
        val text = compose.onNodeWithText(mixed.text, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val origin = text.fetchSemanticsNode().boundsInRoot.topLeft - bubble.fetchSemanticsNode().boundsInRoot.topLeft
        val layout = results.single()
        val first = layout.getBoundingBox(mixed.links.first().start)
        val last = layout.getBoundingBox(mixed.links.last().end - 1)
        bubble.performTouchInput {
            click(centerLeft)
            click(origin + layout.getBoundingBox(0).center)
            down(origin + first.center)
            cancel()
            click(origin + Offset(first.left + first.width / 4, first.center.y))
            click(origin + Offset(last.right - last.width / 4, last.center.y))
        }
        assertEquals(listOf("https://t.cn/one", "https://t.cn/two"), opened)
        compose.onNodeWithText("复制").assertDoesNotExist()
    }

    @Test
    fun accessibilityRetainsAllLinkActionsAndCentersMessageMenuForConfirmedDelete() {
        showChat()
        val link = compose.onNodeWithText(single.text)
        assertEquals("打开链接", link.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        link.performClick()
        val bubble = compose.onNodeWithText(mixed.text)
        val config = bubble.fetchSemanticsNode().config
        assertEquals("消息操作", config[SemanticsActions.OnLongClick].label)
        val links = config[SemanticsActions.CustomActions]
        assertEquals(2, links.size)
        compose.runOnIdle { links.forEach { assertTrue(it.action()) } }
        bubble.performSemanticsAction(SemanticsActions.OnLongClick)
        assertAnchor(bubble.fetchSemanticsNode().boundsInRoot.center)
        val copy = compose.onNodeWithText("复制").fetchSemanticsNode().boundsInRoot
        val delete = compose.onNodeWithText("删除消息").fetchSemanticsNode().boundsInRoot
        assertEquals(copy.center.y, delete.center.y, 1f)
        assertTrue(copy.right <= delete.left)
        compose.onNodeWithText("删除消息").performClick()
        compose.onNodeWithText("删除这条私信？").assertExists()
        assertTrue(deleted.isEmpty())
        compose.onNodeWithText("删除").performClick()
        assertEquals(listOf(mixed), deleted)
        assertEquals(listOf("https://t.cn/fixture", "https://t.cn/one", "https://t.cn/two"), opened)
    }

    private fun showThread(): SemanticsNodeInteraction {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.padding(16.dp)) {
                    ThreadRow(thread, { actions.add(it) })
                }
            }
        }
        return compose.onNodeWithText(peer.name)
    }

    @Test
    fun inlineEmojiPreservesMentionTopicAndUrlTapPositions() {
        val entry = plain.copy(text = "[笑cry] @小明 #早安# https://t.cn/x")
        showChat(listOf(entry))
        val bubble = compose.onNodeWithText(entry.text)
        val text = compose.onNodeWithText(entry.text, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertEquals(1, layout.placeholderRects.size)
        val origin = text.fetchSemanticsNode().boundsInRoot.topLeft - bubble.fetchSemanticsNode().boundsInRoot.topLeft
        bubble.performTouchInput {
            listOf("小", "早", "t.cn").forEach {
                click(origin + layout.getBoundingBox(entry.text.indexOf(it)).center)
            }
        }
        assertEquals(listOf("@小明", "#早安#", "https://t.cn/x"), opened)
        assertEquals(3, bubble.fetchSemanticsNode().config[SemanticsActions.CustomActions].size)
        bubble.performTouchInput { longClick() }
        compose.onNodeWithText("复制").performClick()
        assertEquals(listOf(entry.text), copied)
    }

    private fun showChat(entries: List<DirectMessageEntry> = listOf(plain, single, mixed)) {
        compose.setContent {
            MaterialTheme {
                DirectMessageChatScreen(
                    peer = peer,
                    messages = entries,
                    emojis = mapOf("[笑cry]" to Emoji("[笑cry]", "https://127.0.0.1/fixture.png")),
                    onReference = { opened.add(it) },
                    loading = false,
                    sending = false,
                    sentCount = 0,
                    error = null,
                    readError = null,
                    onRetry = null,
                    onSend = {},
                    onBack = {},
                    onOpenLink = { opened.add(it) },
                    onCopyMessage = { copied.add(it) },
                    onDeleteMessage = { deleted.add(it) },
                )
            }
        }
    }

    private fun SemanticsNodeInteraction.holdNearCorner(
        right: Boolean,
        bottom: Boolean,
    ) {
        val bounds = fetchSemanticsNode().boundsInRoot
        val inset = with(compose.density) { 8.dp.toPx() }
        val press = Offset(if (right) bounds.width - inset else inset, if (bottom) bounds.height - inset else inset)
        performTouchInput { longClick(press) }
        assertAnchor(bounds.topLeft + press)
    }

    private fun assertAnchor(expected: Offset) {
        val anchor = compose.onNodeWithTag("pressMenuAnchor", useUnmergedTree = true).fetchSemanticsNode()
        val bounds = anchor.boundsInRoot
        assertEquals(expected.x, bounds.center.x, 1f)
        assertEquals(expected.y, bounds.center.y, 1f)
        with(compose.density) {
            assertEquals(1.dp.toPx(), bounds.width, 1f)
            assertEquals(16.dp.toPx(), bounds.height, 1f)
        }
    }
}
