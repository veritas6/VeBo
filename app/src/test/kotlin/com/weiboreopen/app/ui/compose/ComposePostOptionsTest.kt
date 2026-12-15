package com.weiboreopen.app.ui.compose

import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import com.weiboreopen.core.ContentDeclaration
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.Emoji
import com.weiboreopen.core.PostVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposePostOptionsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun topicRequiresActualNameAndInsertsOnlyOnConfirmation() {
        var draft = ComposeUiState(text = "正文")
        var visible by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (visible) {
                    ComposeTopicDialog({ visible = false }) {
                        draft = draft.insertText(it, draft.text.length, draft.text.length)
                        visible = false
                    }
                }
            }
        }
        val insert = compose.onNodeWithText("插入话题")
        insert.assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("#真实话题#")
        assertEquals("正文", draft.text)
        insert.performClick()
        compose.runOnIdle { assertEquals("正文#真实话题#", draft.text) }
        assertNull(topicToken("第一#第二"))
        assertNull(topicToken("# #"))
    }

    @Test
    fun confirmedTopicUndoRestoresReplacedTextAndSelection() {
        var draft by mutableStateOf(ComposeUiState(text = "Alpha REPLACE Omega", draftId = "publish:a"))
        compose.setContent {
            MaterialTheme { ComposeSheet(draft, ComposeSheetActions({ draft = it }, {}, {})) }
        }
        val field = compose.onNode(hasSetTextAction())
        val selected = TextRange(6, 13)
        field.performClick()
        field.performTextInputSelection(selected)
        compose.onNodeWithContentDescription("插入话题").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("撤销插入").assertDoesNotExist()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, selected))
        compose.onNodeWithContentDescription("插入话题").performClick()
        compose.onNode(hasSetTextAction() and hasText("话题名称")).performTextInput("topic")
        compose.onNodeWithText("插入话题").performClick()
        compose.runOnIdle { assertEquals("Alpha #topic# Omega", draft.text) }
        // Non-text changes after insertion must survive the undo.
        compose.runOnIdle {
            draft =
                draft
                    .addImages(listOf("content://fixture/image"))
                    .setVisibility(PostVisibility.OnlyMe)
                    .setDeclaration(ContentDeclaration.AiGenerated, warning = true)
        }
        field.performTextInputSelection(TextRange(0))
        compose.onNodeWithText("撤销插入").performClick()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, selected))
        compose.runOnIdle {
            assertEquals("Alpha REPLACE Omega", draft.text)
            assertEquals(listOf("content://fixture/image"), draft.imageUris)
            assertEquals(PostVisibility.OnlyMe, draft.visibility)
            assertEquals(ContentDeclaration.AiGenerated, draft.declaration)
            assertEquals(true, draft.contentWarning)
        }
        field.performTextInput("X")
        compose.runOnIdle { assertEquals("Alpha X Omega", draft.text) }
        compose.onNodeWithText("撤销插入").assertDoesNotExist()
    }

    @Test
    fun mentionAndEmojiUndoOnlyTheLatestInsertion() {
        var draft by mutableStateOf(ComposeUiState(text = "Alpha Omega", draftId = "publish:a"))
        compose.setContent {
            MaterialTheme {
                ComposeSheet(
                    draft,
                    ComposeSheetActions({ draft = it }, {}, {}),
                    emojiCatalog = listOf(Emoji("[笑]", "")),
                    mentionSuggestions = listOf("测试用户"),
                )
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInputSelection(TextRange(6))
        compose.onNodeWithContentDescription("提及用户").performClick()
        compose.onNodeWithText("@测试用户").performClick()
        compose.runOnIdle { assertEquals("Alpha @测试用户 Omega", draft.text) }
        compose.onNodeWithContentDescription("选择表情").performClick()
        compose.onNodeWithContentDescription("[笑]").performClick()
        compose.onNodeWithContentDescription("关闭表情").performClick()
        compose.runOnIdle { assertEquals("Alpha @测试用户 [笑]Omega", draft.text) }
        compose.onNodeWithText("撤销插入").performClick()
        compose.runOnIdle { assertEquals("Alpha @测试用户 Omega", draft.text) }
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(12)))
        compose.onNodeWithText("撤销插入").assertDoesNotExist()
    }

    @Test
    fun subsequentTypingAndDraftSwitchDiscardOldUndo() {
        var draft by mutableStateOf(ComposeUiState(text = "A", draftId = "publish:a"))
        compose.setContent {
            MaterialTheme { ComposeSheet(draft, ComposeSheetActions({ draft = it }, {}, {})) }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performTextInputSelection(TextRange(1))
        compose.onNodeWithContentDescription("提及用户").performClick()
        compose.onNodeWithText("撤销插入").assertExists()
        field.performTextInput("X")
        compose.onNodeWithText("撤销插入").assertDoesNotExist()
        compose.runOnIdle { assertEquals("A@X", draft.text) }
        compose.onNodeWithContentDescription("提及用户").performClick()
        compose.onNodeWithText("撤销插入").assertExists()
        compose.runOnIdle { draft = draft.copy(draftId = "publish:b") }
        compose.onNodeWithText("撤销插入").assertDoesNotExist()
        compose.runOnIdle { assertEquals("A@X@", draft.text) }
    }

    @Test
    fun audienceMenuOffersOnlySupportedVisibility() {
        var draft by mutableStateOf(ComposeUiState(text = "正文", visibility = PostVisibility.OnlyMe))
        compose.setContent {
            MaterialTheme { ComposeSheet(draft, ComposeSheetActions({ draft = it }, {}, {})) }
        }
        compose.onNodeWithContentDescription("更多").assertDoesNotExist()
        compose.onNodeWithText(PostVisibility.OnlyMe.label).performClick()
        val audienceOption = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        for (visibility in PostVisibility.entries) {
            compose.onNode(hasText(visibility.label) and audienceOption).assertExists()
        }
        compose.onNodeWithText("群可见 · 暂不支持").assertDoesNotExist()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.runOnIdle { assertEquals(PostVisibility.OnlyMe, draft.visibility) }
    }

    @Test
    fun historicalRestrictedDraftRequiresExplicitAudienceReselection() {
        var draft by mutableStateOf(ComposeUiState(text = "保留正文", visibility = null))
        var submitted = 0
        compose.setContent {
            MaterialTheme { ComposeSheet(draft, ComposeSheetActions({ draft = it }, {}, { submitted++ })) }
        }
        compose.onNodeWithText("请重新选择阅读权限后再发布。").assertExists()
        compose.onNodeWithText("发布").assertIsNotEnabled()
        compose.onNodeWithText("选择阅读权限").performClick()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.onNodeWithText("发布").assertIsNotEnabled()
        compose.runOnIdle {
            assertNull(draft.visibility)
            assertEquals("保留正文", draft.text)
            assertEquals(0, submitted)
        }
        compose.onNodeWithText("选择阅读权限").performClick()
        compose.onNodeWithText(PostVisibility.OnlyMe.label).performClick()
        compose.onNodeWithText("发布").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(PostVisibility.OnlyMe, draft.visibility)
            assertEquals(1, submitted)
        }
    }

    @Test
    fun audiencePanelDismissKeepsSelectionAndRowChangesIt() {
        var selected by mutableStateOf(PostVisibility.OnlyMe)
        var visible by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (visible) {
                    ComposeAudienceDialog(selected, { visible = false }, {
                        selected = it
                        visible = false
                    })
                }
            }
        }
        compose.onNodeWithText(PostVisibility.OnlyMe.label).assertIsSelected()
        compose.onNodeWithContentDescription("关闭").performClick()
        compose.runOnIdle {
            assertEquals(PostVisibility.OnlyMe, selected)
            visible = true
        }
        compose.onNodeWithText(PostVisibility.Followers.label).performClick()
        compose.runOnIdle { assertEquals(PostVisibility.Followers, selected) }
    }

    @Test
    fun currentDraftRowReturnsToExistingTextSelection() = verifyCurrentDraftRoundTrip(true)

    @Test
    fun returningToSameDraftWithKeyboardHiddenDoesNotStealFocus() = verifyCurrentDraftRoundTrip(false)

    private fun verifyCurrentDraftRoundTrip(imeOpen: Boolean) {
        var state by mutableStateOf(ComposeUiState(text = "first second", draftId = "publish:fixture"))
        var box by mutableStateOf(false)
        var restoreInput by mutableStateOf(false)
        var requested: Boolean? = null
        val saved = DraftPost("publish:fixture", DraftMode.Publish, text = "first second")
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            MaterialTheme {
                if (box) {
                    DraftBoxScreen(
                        listOf(saved),
                        DraftBoxActions({ box = false }, { box = false }, {}, {}),
                        activeDraftId = saved.id,
                    )
                } else {
                    holder.SaveableStateProvider(saved.id) {
                        ComposeSheet(
                            state,
                            ComposeSheetActions(
                                { state = it },
                                {},
                                {},
                                onOpenDraftBox = { resume ->
                                    requested = resume
                                    restoreInput = resume
                                    box = true
                                },
                                restoreDraftInput = restoreInput,
                                onDraftInputRestored = { restoreInput = false },
                            ),
                        )
                    }
                }
            }
        }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.assertIsFocused()
        dispatchImeInsets(imeOpen)
        field.performTextInputSelection(TextRange(0, 5))
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 5)))
        compose.onNodeWithText("草稿箱").performClick()
        compose.runOnIdle { assertEquals(imeOpen, requested) }
        compose.onNodeWithText("正在编辑").assertExists()
        compose.onNodeWithText(saved.text).performClick()
        dispatchImeInsets(false)
        if (imeOpen) field.assertIsFocused() else field.assertIsNotFocused()
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, 5)))
        field.performTextInput("X")
        compose.runOnIdle { assertEquals("X second", state.text) }
    }

    private fun dispatchImeInsets(visible: Boolean) {
        compose.runOnIdle {
            val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView
            decor.dispatchWindowFocusChanged(true)
            decor.dispatchApplyWindowInsets(
                WindowInsets
                    .Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, if (visible) 300 else 0))
                    .setVisible(WindowInsets.Type.ime(), visible)
                    .build(),
            )
        }
        compose.waitForIdle()
    }
}
