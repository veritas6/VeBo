package com.weiboreopen.app.design

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.weiboreopen.app.MainActivity

@Composable
fun SyncDialogSystemBars(
    darkBackground: Boolean,
    immersiveFullscreen: Boolean = false,
) {
    val view = LocalView.current
    val activity = view.context.findActivity()
    val dialogWindow = (view.parent as? DialogWindowProvider)?.window
    val window = dialogWindow ?: activity?.window
    val mainWindowHost = if (dialogWindow == null) activity as? MainActivity else null
    DisposableEffect(window, view, darkBackground, immersiveFullscreen) {
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val oldStatus = controller?.isAppearanceLightStatusBars
        val oldNavigation = controller?.isAppearanceLightNavigationBars
        val oldBehavior = controller?.systemBarsBehavior
        mainWindowHost?.setSystemBarsOverlay(darkBackground)
        controller?.apply {
            if (mainWindowHost == null) {
                isAppearanceLightStatusBars = !darkBackground
                isAppearanceLightNavigationBars = !darkBackground
            }
            if (immersiveFullscreen) {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            } else {
                show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            controller?.apply {
                show(WindowInsetsCompat.Type.systemBars())
                if (mainWindowHost == null) {
                    oldStatus?.let { isAppearanceLightStatusBars = it }
                    oldNavigation?.let { isAppearanceLightNavigationBars = it }
                }
                oldBehavior?.let { systemBarsBehavior = it }
            }
            mainWindowHost?.setSystemBarsOverlay(null)
        }
    }
}

tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
