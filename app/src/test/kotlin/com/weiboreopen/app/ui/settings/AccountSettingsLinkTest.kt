package com.weiboreopen.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.weiboreopen.app.settingsExternalUrl
import com.weiboreopen.core.ReaderPreferences
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountSettingsLinkTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun privacyOmitsOfficialWeiboAccountHelp() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PrivacySettings(ReaderPreferences()) {}
                }
            }
        }
        compose.onNodeWithText("记录搜索历史").assertIsDisplayed()
        compose.onNodeWithText("账号隐私设置 · 微博网页").assertDoesNotExist()
        compose.onNodeWithText("微博账号").assertDoesNotExist()
        compose.onNodeWithText("账号隐私保护 · 官方帮助").assertDoesNotExist()
        compose.onNodeWithText("微博客户端 → 我 → 设置 → 隐私设置").assertDoesNotExist()
    }

    @Test
    fun messagesShowOfficialAppPathAndOpenHelp() {
        val destinations = mutableListOf<String?>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    MessageSettings(ReaderPreferences()) { destinations.add(settingsExternalUrl(it)) }
                }
            }
        }
        compose.onNodeWithText("账号消息设置 · 微博网页").assertDoesNotExist()
        compose.onNodeWithText("微博客户端 → 消息 → 右上角设置 → 消息设置").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("账号消息设置 · 官方帮助").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(
                listOf("https://kefu.weibo.com/faqdetail?id=12860"),
                destinations,
            )
        }
    }
}
