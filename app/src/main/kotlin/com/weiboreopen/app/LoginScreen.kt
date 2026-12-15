package com.weiboreopen.app

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboErrorState
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.Session
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val PAGE_LOADED = 100
private const val VERIFY_POLL_TICKS = 24
private const val VERIFY_POLL_INTERVAL_MS = 250L

@Suppress("LongParameterList") // Public login screen accepts optional title for add-account vs sign-in.
@Composable
internal fun LoginScreen(
    loggedIn: Boolean,
    busy: Boolean,
    message: String?,
    onSession: suspend (Session) -> Boolean,
    modifier: Modifier = Modifier,
    title: String = "官方登录",
    onFinished: () -> Unit = {},
) {
    var web by remember { mutableStateOf<LoginWebView?>(null) }
    var visible by remember { mutableStateOf(true) }
    var pendingSession by remember { mutableStateOf<Session?>(null) }
    var loginStatus by remember { mutableStateOf("") }
    val currentOnSession by rememberUpdatedState(onSession)
    val signIn = remember { OfficialLogin(onStatus = { loginStatus = it }, onSession = { pendingSession = it }) }
    LoginEffects(
        signIn = signIn,
        web = web,
        pendingSession = pendingSession,
        busy = busy,
        onSession = { currentOnSession(it) },
        onSaved = {
            onFinished()
            visible = false
        },
        onClearPending = { pendingSession = null },
    )
    val close = {
        web?.cleanup?.clear()
        visible = false
        onFinished()
    }
    BackHandler(visible, onBack = close)
    SecondaryPaneSurface(modifier) {
        Column(Modifier.fillMaxSize()) {
            if (!visible) {
                LoginEntryCard(loggedIn, busy, loginStatus.ifBlank { message.orEmpty() }) { visible = true }
            } else {
                LoginWebChrome(
                    title = title,
                    signIn = signIn,
                    busy = busy,
                    message = message,
                    status = loginStatus,
                    close = close,
                    refresh = { web?.let { signIn.checkOrLoadHome(it, restartIfUnauthenticated = true) } },
                    retryVerify = { web?.let { signIn.checkOrLoadHome(it) } },
                )
                LoginWebContent(
                    signIn = signIn,
                    verifying = signIn.verifying || busy,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onWebView = { web = it },
                    isActive = { web === it },
                    onMarkFailed = {
                        loginStatus = "无法初始化安全登录状态，请重试"
                        visible = false
                    },
                    retry = { web?.let(signIn::retryPage) },
                )
                LoginSecurityFooter()
            }
        }
    }
}

@Suppress("LongParameterList") // Coordinates session persistence and auto-verification cookie polling.
@Composable
private fun LoginEffects(
    signIn: OfficialLogin,
    web: LoginWebView?,
    pendingSession: Session?,
    busy: Boolean,
    onSession: suspend (Session) -> Boolean,
    onSaved: () -> Unit,
    onClearPending: () -> Unit,
) {
    LaunchedEffect(pendingSession) {
        val pending = pendingSession ?: return@LaunchedEffect
        val cleanup = web?.cleanup ?: return@LaunchedEffect
        if (cleanup.afterVerifiedSave { onSession(pending) }) {
            onSaved()
        } else {
            signIn.retrySave(web)
        }
        onClearPending()
    }
    LaunchedEffect(signIn.verifying, pendingSession, busy) {
        if (!signIn.verifying || pendingSession != null || busy) return@LaunchedEffect
        repeat(VERIFY_POLL_TICKS) {
            if (signIn.tryComplete()) return@LaunchedEffect
            delay(VERIFY_POLL_INTERVAL_MS)
        }
        if (signIn.verifying) {
            signIn.retrySave(status = "未能自动获取完整会话，请点击重试验证")
        }
    }
}

@Composable
private fun LoginSecurityFooter() {
    val colors = LocalWeiboColors.current
    Text(
        "仅通过 Android Keystore 加密保存会话，不保存密码",
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        style = WeiboTypography.caption,
        color = colors.textTertiary,
        textAlign = TextAlign.Center,
    )
}

@Suppress("LongParameterList") // Hosts official WebView alongside failure and auto-verification overlays.
@Composable
private fun LoginWebContent(
    signIn: OfficialLogin,
    verifying: Boolean,
    onWebView: (LoginWebView?) -> Unit,
    isActive: (LoginWebView) -> Boolean,
    onMarkFailed: () -> Unit,
    retry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Box(modifier.background(colors.surface)) {
        AndroidView(
            factory = { context -> createLoginWebView(context, signIn, onWebView, isActive, onMarkFailed) },
            onRelease = { view ->
                onWebView(null)
                view.cleanup.clear()
                view.destroy()
            },
            update = { it.visibility = if (signIn.loadFailed) View.INVISIBLE else View.VISIBLE },
            modifier = Modifier.fillMaxSize(),
        )
        if (verifying && !signIn.loadFailed) {
            LoginVerificationOverlay()
        }
        if (signIn.loadFailed) {
            WeiboErrorState("无法打开微博登录页，请检查网络后重试。", retry)
        }
    }
}

@Composable
private fun LoginVerificationOverlay() {
    val colors = LocalWeiboColors.current
    Box(
        Modifier.fillMaxSize().background(colors.surface),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = colors.accent,
                strokeWidth = 2.5.dp,
            )
            Text(
                "正在自动验证并保存登录状态…",
                style = WeiboTypography.bodySecondary,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun LoginEntryCard(
    loggedIn: Boolean,
    busy: Boolean,
    message: String,
    open: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.panel)
    Box(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 400.dp)
                .fillMaxWidth()
                .background(colors.surface, shape)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (loggedIn) "已登录（加密持久化）" else "尚未登录",
                style = WeiboTypography.titleLarge,
                color = colors.textPrimary,
            )
            if (message.isNotBlank()) {
                Text(message, style = WeiboTypography.bodySecondary, color = colors.textSecondary)
            }
            WeiboButton(if (loggedIn) "重新验证" else "打开微博登录", open, enabled = !busy)
        }
    }
}

@Suppress("LongParameterList") // Single clean chrome bar above official WebView.
@Composable
private fun LoginWebChrome(
    title: String,
    signIn: OfficialLogin,
    busy: Boolean,
    message: String?,
    status: String,
    close: () -> Unit,
    refresh: () -> Unit,
    retryVerify: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val actionEnabled = !busy && !signIn.loadFailed && !signIn.verifying
    val banner = message?.takeIf { it.isNotBlank() } ?: status.takeIf { it.isNotBlank() && it != DEFAULT_LOGIN_PROMPT }
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SocialIconButton(SocialGlyph.Back, close, label = "关闭微博登录", tint = colors.textPrimary)
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = WeiboTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    signIn.currentHost,
                    style = WeiboTypography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SocialIconButton(
                SocialGlyph.Refresh,
                refresh,
                label = "刷新登录页",
                enabled = actionEnabled,
                tint = if (actionEnabled) colors.textSecondary else colors.textTertiary,
            )
        }
        if (banner != null && !signIn.verifying) {
            LoginStatusBanner(banner, signIn.needsManualRetry && actionEnabled, retryVerify)
        }
        LoginProgressBar(signIn.progress, signIn.loadFailed)
    }
}

@Composable
private fun LoginStatusBanner(
    text: String,
    showRetry: Boolean,
    onRetry: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.accentSurface)
            .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, Modifier.weight(1f), style = WeiboTypography.caption, color = colors.accent)
        if (showRetry) {
            Box(
                Modifier
                    .heightIn(min = WeiboSpacing.minTouchTarget)
                    .clickable(role = Role.Button, onClick = onRetry),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "重试验证",
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .background(colors.accent)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    style = WeiboTypography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.onAccent,
                )
            }
        }
    }
}

@Composable
private fun LoginProgressBar(
    progress: Int,
    loadFailed: Boolean,
) {
    val colors = LocalWeiboColors.current
    Box(Modifier.fillMaxWidth().height(2.dp).background(colors.borderSubtle)) {
        if (progress < PAGE_LOADED && !loadFailed) {
            LinearProgressIndicator(
                progress = { progress / PAGE_LOADED.toFloat() },
                modifier = Modifier.fillMaxSize(),
                color = colors.accent,
                trackColor = colors.borderSubtle,
            )
        }
    }
}

private fun createLoginWebView(
    context: Context,
    signIn: OfficialLogin,
    onAttach: (LoginWebView) -> Unit,
    isActive: (LoginWebView) -> Boolean,
    onMarkFailed: () -> Unit,
): LoginWebView =
    LoginWebView(context).apply {
        layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        signIn.configure(this)
        onAttach(this)
        clearWebLoginData(this) {
            if (!isActive(this)) return@clearWebLoginData
            val opened =
                openLoginPageIfMarked(
                    markDirty = { markWebLoginDirty(context, dirty = true) },
                    load = { loadUrl(OFFICIAL_SIGNIN) },
                )
            if (!opened) onMarkFailed()
        }
    }

internal class LoginWebCleanup(
    private val clearData: () -> Unit,
) {
    private var cleared = false

    suspend fun afterVerifiedSave(persist: suspend () -> Boolean): Boolean {
        if (!persist()) return false
        clear()
        return true
    }

    fun clear() {
        if (cleared) return
        cleared = true
        clearData()
    }
}

private class LoginWebView(
    context: Context,
) : WebView(context) {
    val cleanup = LoginWebCleanup { clearWebLoginData(this) }
}

internal const val WEB_LOGIN_PREFS = "appearance"
internal const val WEB_DATA_CLEANED = "web_login_data_cleaned"
internal const val WEB_LOGIN_DIRTY = "web_login_dirty"

internal fun shouldCleanWebLoginData(
    cleanedOnce: Boolean,
    loginDirty: Boolean,
    hasWebViewDir: Boolean,
): Boolean = loginDirty || (!cleanedOnce && hasWebViewDir)

internal fun openLoginPageIfMarked(
    markDirty: () -> Boolean,
    load: () -> Unit,
): Boolean {
    if (!markDirty()) return false
    load()
    return true
}

@SuppressLint("ApplySharedPref")
internal fun markWebLoginDirty(
    context: Context?,
    dirty: Boolean,
): Boolean =
    context
        ?.applicationContext
        ?.getSharedPreferences(WEB_LOGIN_PREFS, Context.MODE_PRIVATE)
        ?.edit()
        ?.putBoolean(WEB_LOGIN_DIRTY, dirty)
        ?.commit() == true

internal fun clearWebLoginData(
    view: WebView?,
    context: Context? = view?.context,
    onCleared: () -> Unit = {},
) {
    val appContext = context?.applicationContext
    view?.stopLoading()
    view?.clearCache(true)
    WebStorage.getInstance().deleteAllData()
    val cookies = CookieManager.getInstance()
    cookies.removeAllCookies {
        // The removal is asynchronous. Flush only after it has finished.
        cookies.flush()
        markWebLoginDirty(appContext, dirty = false)
        onCleared()
    }
}

internal suspend fun awaitWebLoginCleanup(
    view: WebView? = null,
    context: Context? = view?.context,
): Unit = suspendCancellableCoroutine { continuation -> clearWebLoginData(view, context) { continuation.resume(Unit) } }
