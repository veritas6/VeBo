package com.weiboreopen.app.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.ReaderStyle
import com.weiboreopen.core.Author
import com.weiboreopen.core.FeedReadingPreferences
import com.weiboreopen.core.TextSpan
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OriginalAuthorBadgeUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun originalAuthorBadgeUsesOwnVerificationAndDisplayPreference() {
        val item =
            StatusCardItem(
                "offline-post",
                Author("offline-author", "离线作者", null),
                "刚刚",
                listOf(TextSpan.Plain("离线转发")),
            )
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
                    StatusCard(card, cardActions())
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
    fun authorAndOriginalAuthorUseTheirOwnBadgeTiersAndFollowState() {
        val item =
            StatusCardItem(
                "offline-post",
                Author("offline-author", "离线作者", null, verified = true, verificationType = 0, following = true),
                "刚刚",
                listOf(TextSpan.Plain("离线转发")),
            )
        val original =
            item.copy(
                id = "offline-original",
                author =
                    Author(
                        "offline-original-author",
                        "离线原作者",
                        null,
                        verified = true,
                        verificationType = 1,
                        following = true,
                        followMe = true,
                    ),
            )
        compose.setContent {
            MaterialTheme { StatusCard(item.copy(quote = StatusQuote.Visible(original)), cardActions()) }
        }
        compose.onAllNodesWithContentDescription("个人认证", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithContentDescription("机构认证", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("互相关注", useUnmergedTree = true).assertCountEquals(1)
    }

    private fun cardActions(): StatusCardActions =
        StatusCardActions(
            RichTextActions({}, {}, {}),
            {},
            { _, _ -> },
            { _, _ -> },
            { _, _ -> },
            { _, _ -> },
            {},
        )
}
