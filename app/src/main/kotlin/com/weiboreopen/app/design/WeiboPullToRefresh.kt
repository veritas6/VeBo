package com.weiboreopen.app.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

private const val REFRESH_REARM = 0.85f

internal class RefreshThreshold {
    private var armed = true

    fun crossed(progress: Float): Boolean {
        if (progress < REFRESH_REARM) armed = true
        val fire = armed && progress >= 1f
        if (fire) armed = false
        return fire
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WeiboPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = LocalWeiboColors.current
    val refreshState = rememberPullToRefreshState()
    val haptics by rememberUpdatedState(rememberWeiboHaptics())
    val canSignal by rememberUpdatedState(enabled && !isRefreshing)
    LaunchedEffect(refreshState) {
        val threshold = RefreshThreshold()
        snapshotFlow { refreshState.distanceFraction }.collect { progress ->
            if (threshold.crossed(progress) && canSignal && !refreshState.isAnimating) {
                haptics.perform(WeiboHapticType.RefreshThreshold)
            }
        }
    }
    Box(
        modifier =
            modifier.pullToRefresh(
                isRefreshing = isRefreshing && enabled,
                state = refreshState,
                enabled = enabled,
                onRefresh = onRefresh,
            ),
    ) {
        content()
        if (enabled) {
            PullToRefreshDefaults.Indicator(
                state = refreshState,
                isRefreshing = isRefreshing,
                modifier = Modifier.align(Alignment.TopCenter),
                containerColor = if (colors.isDark) colors.surfaceElevated else colors.surface,
                color = colors.accent,
            )
        }
    }
}
