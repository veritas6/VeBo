package com.weiboreopen.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.Session
import com.weiboreopen.core.WEIBO_HOME

internal const val OFFICIAL_SIGNIN =
    "https://passport.weibo.com/sso/signin?entry=miniblog&source=miniblog&" +
        "url=https%3A%2F%2Fweibo.com%2F"
internal const val DEFAULT_LOGIN_PROMPT = "请在官方页面完成登录或验证"
private const val DEFAULT_LOGIN_HOST = "passport.weibo.com"
private const val MAX_DESKTOP_ATTEMPTS = 2
private val loginCookieOrigins = listOf(WEIBO_HOME, "https://passport.weibo.com/")
private val loginCookieNames = setOf("SUB", "SUBP", "XSRF-TOKEN", "WBPSESS", "SSOLoginState", "ALF", "SCF")

internal fun isWeiboHomeHost(host: String): Boolean =
    host.equals("weibo.com", ignoreCase = true) ||
        host.equals("www.weibo.com", ignoreCase = true)

internal fun isWeiboMobileHost(host: String): Boolean =
    host.equals("m.weibo.cn", ignoreCase = true) ||
        host.equals("weibo.cn", ignoreCase = true)

internal fun isInteractiveAuthUrl(uri: Uri): Boolean {
    val host = uri.host.orEmpty()
    val path = uri.encodedPath.orEmpty().lowercase()
    return when {
        host.equals("security.weibo.com", ignoreCase = true) -> true
        host.equals("passport.weibo.com", ignoreCase = true) ->
            !path.startsWith("/visitor") && !path.contains("crossdomain")
        host.equals("login.sina.com.cn", ignoreCase = true) ->
            path.contains("signin") || path.contains("login")
        else -> false
    }
}

internal fun allowedLoginHost(host: String): Boolean =
    host.equals("weibo.com", ignoreCase = true) ||
        host.endsWith(".weibo.com", ignoreCase = true) ||
        host.equals("weibo.cn", ignoreCase = true) ||
        host.endsWith(".weibo.cn", ignoreCase = true) ||
        host.endsWith(".sina.com.cn", ignoreCase = true)

private fun isOfficialHttps(uri: Uri): Boolean = uri.scheme == "https" && allowedLoginHost(uri.host.orEmpty())

private fun isWeiboResourceUrl(url: String?): Boolean =
    url != null && (url.startsWith("https://weibo.com/") || url.startsWith("https://www.weibo.com/"))

private fun needsDesktopSwitch(
    homeRequested: Boolean,
    host: String,
    userAgent: String?,
): Boolean = !homeRequested || isWeiboMobileHost(host) || userAgent != DESKTOP_USER_AGENT

private fun readWeiboLoginCookies(cookies: CookieManager): Map<String, String> =
    buildMap {
        for (url in loginCookieOrigins) {
            for (entry in cookies.getCookie(url).orEmpty().split(';')) {
                val name = entry.substringBefore('=').trim()
                val value = entry.substringAfter('=', "").trim()
                if (name in loginCookieNames && value.isNotEmpty() && value.all { it in '!'..'~' }) {
                    putIfAbsent(name, value)
                }
            }
        }
    }

private fun buildReadySession(values: Map<String, String>): Session? {
    val token = values["XSRF-TOKEN"].orEmpty()
    if (values["SUB"].isNullOrBlank() || token.isBlank()) return null
    val header = values.entries.joinToString("; ") { (name, value) -> "$name=$value" }
    val decoded = Uri.decode(token).takeIf { it.all { char -> char in '!'..'~' } } ?: token
    return Session(header, decoded, DESKTOP_USER_AGENT, System.currentTimeMillis(), true)
}

internal class OfficialLogin(
    private val onStatus: (String) -> Unit,
    private val onSession: (Session) -> Unit,
) : WebViewClient() {
    private val cookies = CookieManager.getInstance()
    private var defaultUserAgent: String? = null
    private var homeRequested = false
    private var completed = false
    private var desktopAttempts = 0
    var progress by mutableIntStateOf(0)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var currentHost by mutableStateOf(DEFAULT_LOGIN_HOST)
        private set
    var verifying by mutableStateOf(false)
        private set
    var needsManualRetry by mutableStateOf(false)
        private set

    // The official interactive sign-in and verification pages require JavaScript.
    @SuppressLint("SetJavaScriptEnabled")
    fun configure(view: WebView) {
        completed = false
        homeRequested = false
        desktopAttempts = 0
        progress = 0
        loadFailed = false
        currentHost = DEFAULT_LOGIN_HOST
        verifying = false
        needsManualRetry = false
        defaultUserAgent = view.settings.userAgentString
        onStatus(DEFAULT_LOGIN_PROMPT)
        view.setBackgroundColor(android.graphics.Color.WHITE)
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(view, true)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
        }
        view.webViewClient = this
        view.webChromeClient =
            object : WebChromeClient() {
                override fun onProgressChanged(
                    view: WebView,
                    newProgress: Int,
                ) {
                    progress = newProgress
                }
            }
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError?,
    ) {
        if (!request.isForMainFrame) return
        homeRequested = false
        verifying = false
        loadFailed = true
    }

    fun retryPage(view: WebView) {
        progress = 0
        loadFailed = false
        homeRequested = false
        verifying = false
        needsManualRetry = false
        desktopAttempts = 0
        currentHost = DEFAULT_LOGIN_HOST
        defaultUserAgent?.let { view.settings.userAgentString = it }
        onStatus(DEFAULT_LOGIN_PROMPT)
        view.loadUrl(OFFICIAL_SIGNIN)
    }

    fun checkOrLoadHome(
        view: WebView,
        restartIfUnauthenticated: Boolean = false,
    ) {
        if (completed || saveIfReady()) return
        if (readWeiboLoginCookies(cookies)["SUB"].isNullOrBlank()) {
            if (restartIfUnauthenticated) {
                retryPage(view)
            } else {
                verifying = false
                onStatus("尚未检测到登录状态，请在官方页面完成登录")
            }
        } else {
            desktopAttempts = 0
            loadDesktopWeibo(view, WEIBO_HOME)
        }
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        if (!request.isForMainFrame) return false
        val url = request.url
        val host = url.host.orEmpty()
        val hasSub = !readWeiboLoginCookies(cookies)["SUB"].isNullOrBlank()
        return when {
            !isOfficialHttps(url) || completed -> true
            hasSub && (isWeiboHomeHost(host) || isWeiboMobileHost(host)) -> handlePostLoginNavigation(view, url, host)
            isInteractiveAuthUrl(url) -> handleInteractiveAuthNavigation(view, url)
            else -> false
        }
    }

    override fun onPageStarted(
        view: WebView,
        url: String?,
        favicon: Bitmap?,
    ) {
        val parsed = url?.let(Uri::parse) ?: return
        val official = isOfficialHttps(parsed)
        if (official) currentHost = parsed.host.orEmpty().ifBlank { currentHost }
        val activeOfficial = !completed && !loadFailed && official
        if (activeOfficial && !saveIfReady() && isInteractiveAuthUrl(parsed)) {
            verifying = false
        }
    }

    override fun onLoadResource(
        view: WebView,
        url: String?,
    ) {
        val active = !completed && !loadFailed
        if (active && isWeiboResourceUrl(url)) saveIfReady()
    }

    override fun onPageFinished(
        view: WebView,
        url: String,
    ) {
        val parsed = Uri.parse(url)
        val official = isOfficialHttps(parsed)
        if (official) currentHost = parsed.host.orEmpty().ifBlank { currentHost }
        val skip = completed || loadFailed || !official
        if (skip || saveIfReady()) return

        val host = parsed.host.orEmpty()
        val hasSub = !readWeiboLoginCookies(cookies)["SUB"].isNullOrBlank()
        when {
            hasSub && !isInteractiveAuthUrl(parsed) -> {
                val shouldSwitch = needsDesktopSwitch(homeRequested, host, view.settings.userAgentString)
                if (shouldSwitch && desktopAttempts < MAX_DESKTOP_ATTEMPTS) {
                    loadDesktopWeibo(view, WEIBO_HOME)
                } else if (isWeiboHomeHost(host)) {
                    verifying = true
                }
            }
            homeRequested && view.url == url -> {
                homeRequested = false
                verifying = false
                needsManualRetry = true
                onStatus("未能自动完成验证，请完成页面提示或点击重试")
            }
        }
    }

    fun tryComplete(): Boolean = !completed && !loadFailed && saveIfReady()

    fun retrySave(
        view: WebView? = null,
        status: String = "未能保存登录状态，请完成验证后重试",
    ) {
        completed = false
        homeRequested = false
        verifying = false
        needsManualRetry = true
        val mobileUa = defaultUserAgent
        if (view != null && mobileUa != null) view.settings.userAgentString = mobileUa
        onStatus(status)
    }

    private fun handlePostLoginNavigation(
        view: WebView,
        url: Uri,
        host: String,
    ): Boolean {
        if (saveIfReady()) return true
        val needsReload = isWeiboMobileHost(host) || view.settings.userAgentString != DESKTOP_USER_AGENT
        return if (needsReload) {
            loadDesktopWeibo(view, if (isWeiboHomeHost(host)) url.toString() else WEIBO_HOME)
            true
        } else {
            verifying = true
            false
        }
    }

    private fun handleInteractiveAuthNavigation(
        view: WebView,
        url: Uri,
    ): Boolean {
        verifying = false
        homeRequested = false
        val mobileUa = defaultUserAgent
        return if (mobileUa != null && view.settings.userAgentString != mobileUa) {
            view.settings.userAgentString = mobileUa
            view.loadUrl(url.toString())
            true
        } else {
            false
        }
    }

    private fun loadDesktopWeibo(
        view: WebView,
        url: String,
    ) {
        desktopAttempts += 1
        homeRequested = true
        verifying = true
        needsManualRetry = false
        onStatus("已登录，正在自动验证并保存会话…")
        if (view.settings.userAgentString != DESKTOP_USER_AGENT) {
            view.settings.userAgentString = DESKTOP_USER_AGENT
        }
        view.loadUrl(url)
    }

    private fun saveIfReady(): Boolean {
        val session = buildReadySession(readWeiboLoginCookies(cookies)) ?: return false
        completed = true
        verifying = true
        needsManualRetry = false
        onStatus("正在保存登录状态…")
        onSession(session)
        return true
    }
}
