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
import com.weiboreopen.core.PictureReadingPreferences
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
    fun imageQualityChangesOnlyTheFullscreenSource() {
        var settings = PictureReadingPreferences()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PictureSettings(settings) { transform -> settings = transform(settings) }
                }
            }
        }
        compose.onNodeWithText("图片清晰度").assertIsDisplayed()
        compose.onNodeWithText("标清").performClick()
        compose.runOnIdle { assertEquals(PictureReadingPreferences(viewOriginal = false), settings) }
    }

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
    fun messagesShowLocalPreferencesWithoutHelpLinks() {
        val actions = mutableListOf<SettingsAction>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    MessageSettings(ReaderPreferences()) { actions.add(it) }
                }
            }
        }
        compose.onNodeWithText("私信回车发送").assertIsDisplayed()
        compose.onNodeWithText("账号消息设置 · 微博网页").assertDoesNotExist()
        compose.onNodeWithText("官方帮助", substring = true).assertDoesNotExist()
        compose.onNodeWithText("微博客户端 →", substring = true).assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<SettingsAction>(), actions) }
    }
}
