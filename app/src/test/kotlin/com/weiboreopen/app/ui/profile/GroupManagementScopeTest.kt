package com.weiboreopen.app.ui.profile

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import com.weiboreopen.app.GroupLayout
import com.weiboreopen.core.FeedGroup
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupManagementScopeTest {
    @get:Rule
    val compose = createComposeRule()

    private fun mountGroups() {
        compose.setContent {
            MaterialTheme {
                GroupManageScreen(
                    GroupManageState(
                        groups =
                            listOf(
                                FeedGroup("509", "特别关注", "9"),
                                FeedGroup("503", "合成只读组", "20", canRename = false, canDelete = false),
                                FeedGroup("504", "合成未知权限组", "20"),
                                FeedGroup("505", "合成仅可改名组", "20", canRename = true, canDelete = false),
                                FeedGroup("506", "合成仅可删除组", "20", canRename = false, canDelete = true),
                            ),
                        layout = GroupLayout(),
                        loading = false,
                        error = null,
                        confirmedCreatedIds = setOf("504"),
                    ),
                    GroupManageActions(
                        create = { error("Opening or cancelling must not create a group") },
                        rename = { _, _ -> error("Opening or cancelling must not rename a group") },
                        delete = { error("Opening or cancelling must not delete a group") },
                        setLayout = { error("Opening or cancelling must not change local layout") },
                        back = {},
                    ),
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun localLayoutAndPermissionEntriesAreDistinguished() {
        mountGroups()
        compose.onNodeWithText("首页显示 · 仅本机").assertExists()
        compose.onNodeWithText("分组 · 本机拖动排序").assertExists()
        compose.onNodeWithText("只读").assertExists()
        compose.onNodeWithText("管理权限未确认").assertExists()
        compose.onNodeWithText("本机创建记录").assertExists()
        for (name in listOf("合成只读组", "合成未知权限组")) {
            compose.onNodeWithText(name).assertExists()
            compose.onNodeWithContentDescription("编辑$name").assertDoesNotExist()
            compose.onNodeWithContentDescription("删除$name").assertDoesNotExist()
        }
        compose.onNodeWithText("合成仅可改名组").assertExists()
        compose.onNodeWithText("合成仅可删除组").assertExists()
        compose.onNodeWithContentDescription("删除合成仅可改名组").assertDoesNotExist()
        compose.onNodeWithContentDescription("编辑合成仅可删除组").assertDoesNotExist()
        compose.onNodeWithContentDescription("编辑合成仅可改名组").assertExists()
        compose.onNodeWithContentDescription("删除合成仅可删除组").assertExists()
    }

    @Test
    fun createDialogExplainsAccountEffectAndCancels() {
        checkNameDialog("新建分组", "")
    }

    @Test
    fun renameDialogExplainsAccountEffectAndCancels() {
        checkNameDialog("编辑分组", "合成仅可改名组")
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun deleteDialogExplainsAccountEffectAndCancels() {
        mountGroups()
        compose.onNodeWithContentDescription("删除合成仅可删除组").performClick()
        compose.onNodeWithText("将向微博提交删除当前账号分组「合成仅可删除组」的请求。").assertExists()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("删除分组？").assertDoesNotExist()
        compose.onNodeWithText("合成仅可删除组").assertExists()
    }

    private fun checkNameDialog(
        title: String,
        initial: String,
    ) {
        var visible by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (visible) {
                    GroupNameDialog(title, initial, { visible = false }) {
                        error("Cancelling must not submit a group mutation")
                    }
                }
            }
        }
        compose.onNodeWithText(title).assertExists()
        compose.onNodeWithText("保存将向微博提交当前账号的分组变更。").assertExists()
        compose.onNode(hasSetTextAction()).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(initial)),
        )
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText(title).assertDoesNotExist()
    }
}
