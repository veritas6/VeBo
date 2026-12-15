package com.weiboreopen.app

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.Session
import com.weiboreopen.core.WEIBO_HOME
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginWebViewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun clearCookies() {
        CookieManager.getInstance().removeAllCookies(null)
    }

    @Test
    fun officialFormUsesFullHeightViewportAndDefaultMobileUserAgent() {
        compose.setContent {
            MaterialTheme {
                LoginScreen(loggedIn = false, busy = false, message = null, onSession = { error("Unexpected session") })
            }
        }
        compose.onNodeWithText("验证并保存会话").assertDoesNotExist()
        compose.onNodeWithContentDescription("刷新登录页").assertExists()
        compose.runOnIdle {
            val activity = compose.activity
            val view = checkNotNull(activity.window.decorView.loginWebView())
            assertEquals(
                "https://passport.weibo.com/sso/signin?entry=miniblog&source=miniblog&url=https%3A%2F%2Fweibo.com%2F",
                shadowOf(view).lastLoadedUrl,
            )
            assertEquals(WebSettings.getDefaultUserAgent(activity), view.settings.userAgentString)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, view.layoutParams.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, view.layoutParams.height)
            assertTrue(view.settings.useWideViewPort)
        }
    }

    @Test
    fun automaticallySwitchesToDesktopUserAgentAndSavesSessionWithoutManualTap() {
        var saved: Session? = null
        var closed = false
        compose.setContent {
            MaterialTheme {
                LoginScreen(
                    loggedIn = false,
                    busy = false,
                    message = null,
                    onSession = { session ->
                        saved = session
                        true
                    },
                    onFinished = { closed = true },
                )
            }
        }
        compose.runOnIdle {
            val web = checkNotNull(currentLoginWebView())
            CookieManager.getInstance().setCookie(WEIBO_HOME, cookiePair(SUB_COOKIE, "synthetic_one"))
            val intercepted = web.webViewClient.shouldOverrideUrlLoading(web, mainFrameRequest(WEIBO_HOME))
            assertTrue(intercepted)
            assertEquals(DESKTOP_USER_AGENT, web.settings.userAgentString)
            assertEquals(WEIBO_HOME, shadowOf(web).lastLoadedUrl)
        }
        compose.onNodeWithText("正在自动验证并保存登录状态…").assertExists()
        compose.runOnIdle {
            val web = checkNotNull(currentLoginWebView())
            CookieManager.getInstance().setCookie(WEIBO_HOME, cookiePair(XSRF_COOKIE, "synthetic_two"))
            web.webViewClient.onPageFinished(web, WEIBO_HOME)
        }
        compose.waitForIdle()
        val session = assertNotNull(saved).let { requireNotNull(saved) }
        assertTrue(session.cookieHeader.contains(cookiePair(SUB_COOKIE, "synthetic_one")))
        assertEquals("synthetic_two", session.xsrfToken)
        assertEquals(DESKTOP_USER_AGENT, session.userAgent)
        assertTrue(closed)
    }

    @Test
    fun redirectsFromMobileWeiboCnToDesktopWeiboWhenSubCookieAlreadyPresent() {
        var saved: Session? = null
        compose.setContent {
            MaterialTheme {
                LoginScreen(
                    loggedIn = false,
                    busy = false,
                    message = null,
                    onSession = { session ->
                        saved = session
                        true
                    },
                )
            }
        }
        compose.runOnIdle {
            val web = checkNotNull(currentLoginWebView())
            CookieManager.getInstance().setCookie(WEIBO_HOME, cookiePair(SUB_COOKIE, "synthetic_three"))
            web.webViewClient.onPageFinished(web, "https://m.weibo.cn/?&jumpfrom=weibocom")
            assertEquals(DESKTOP_USER_AGENT, web.settings.userAgentString)
            assertEquals(WEIBO_HOME, shadowOf(web).lastLoadedUrl)
        }
        compose.onNodeWithText("会话尚未就绪，请完成官方验证后再次保存").assertDoesNotExist()
        compose.runOnIdle {
            val web = checkNotNull(currentLoginWebView())
            CookieManager.getInstance().setCookie(WEIBO_HOME, cookiePair(XSRF_COOKIE, "synthetic_four"))
            web.webViewClient.onLoadResource(web, "https://weibo.com/ajax/config/get")
        }
        compose.waitForIdle()
        assertEquals("synthetic_four", saved?.xsrfToken)
    }

    @Test
    fun restoresMobileUserAgentWhenRedirectedToInteractiveSecurityChallenge() {
        compose.setContent {
            MaterialTheme {
                LoginScreen(loggedIn = false, busy = false, message = null, onSession = { error("Unexpected session") })
            }
        }
        compose.runOnIdle {
            val web = checkNotNull(currentLoginWebView())
            val mobileUa = web.settings.userAgentString
            CookieManager.getInstance().setCookie(WEIBO_HOME, cookiePair(SUB_COOKIE, "synthetic_five"))
            web.webViewClient.shouldOverrideUrlLoading(web, mainFrameRequest(WEIBO_HOME))
            assertEquals(DESKTOP_USER_AGENT, web.settings.userAgentString)

            val challengeUrl = "https://security.weibo.com/verify"
            val reloaded = web.webViewClient.shouldOverrideUrlLoading(web, mainFrameRequest(challengeUrl))
            assertTrue(reloaded)
            assertEquals(mobileUa, web.settings.userAgentString)
            assertEquals(challengeUrl, shadowOf(web).lastLoadedUrl)
        }
        compose.onNodeWithText("正在自动验证并保存登录状态…").assertDoesNotExist()
    }

    @Test
    fun onlyMainFrameFailureOffersRetryAndCloseReleasesTheForm() {
        var closed = false
        compose.setContent {
            MaterialTheme {
                LoginScreen(
                    loggedIn = false,
                    busy = false,
                    message = null,
                    onSession = { error("Unexpected session") },
                    onFinished = { closed = true },
                )
            }
        }
        compose.runOnIdle { failRequest(mainFrame = false) }
        compose.onNodeWithText("重试").assertDoesNotExist()

        compose.runOnIdle { failRequest(mainFrame = true) }
        compose.onNodeWithContentDescription("刷新登录页").assertIsNotEnabled()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("重试").assertDoesNotExist()
        compose.runOnIdle {
            val web = checkNotNull(currentLoginWebView())
            assertEquals(View.VISIBLE, web.visibility)
            assertEquals("passport.weibo.com", Uri.parse(shadowOf(web).lastLoadedUrl).host)
        }
        compose.onNodeWithContentDescription("关闭微博登录").performClick()
        compose.runOnIdle {
            assertTrue(closed)
            assertNull(currentLoginWebView())
        }
    }

    private fun failRequest(mainFrame: Boolean) {
        val web = checkNotNull(currentLoginWebView())
        web.webViewClient.onReceivedError(web, mainFrameRequest("https://passport.weibo.com/", mainFrame), null)
    }

    private fun mainFrameRequest(
        url: String,
        mainFrame: Boolean = true,
    ): WebResourceRequest =
        object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)

            override fun isForMainFrame(): Boolean = mainFrame

            override fun isRedirect(): Boolean = false

            override fun hasGesture(): Boolean = false

            override fun getMethod(): String = "GET"

            override fun getRequestHeaders(): Map<String, String> = emptyMap()
        }

    private fun currentLoginWebView(): WebView? {
        val decorView = compose.activity.window.decorView
        return decorView.loginWebView()
    }

    private fun cookiePair(
        name: String,
        value: String,
    ): String = "$name=$value"

    private fun View.loginWebView(): WebView? =
        when (this) {
            is WebView -> this
            is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).loginWebView() }
            else -> null
        }

    private companion object {
        const val SUB_COOKIE = "SUB"
        const val XSRF_COOKIE = "XSRF-TOKEN"
    }
}
