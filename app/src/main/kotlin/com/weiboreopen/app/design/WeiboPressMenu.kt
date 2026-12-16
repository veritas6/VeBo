package com.weiboreopen.app.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.WeiboPressMenu(
    state: PressMenuState,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val anchor = state.localAnchor
    val width = 1.dp
    val height = 16.dp
    // Pointer coordinates are physical even in RTL.
    val position =
        if (anchor.isSpecified) {
            Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset {
                IntOffset(
                    (anchor.x - width.toPx() / 2).roundToInt(),
                    (anchor.y - height.toPx() / 2).roundToInt(),
                )
            }
        } else {
            Modifier.align(Alignment.Center)
        }
    val tag = if (state.expanded) Modifier.testTag("pressMenuAnchor") else Modifier
    Box(modifier.then(position).size(width, height).then(tag)) {
        if (!state.expanded) return@Box
        Popup(
            popupPositionProvider = PressMenuPosition,
            onDismissRequest = state::dismiss,
            properties = PopupProperties(focusable = true),
        ) {
            Row(
                Modifier
                    .padding(6.dp)
                    .shadow(3.dp, CircleShape)
                    .background(LocalWeiboColors.current.surfaceElevated)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

private object PressMenuPosition : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = anchorBounds.center.x - popupContentSize.width / 2
        val above = anchorBounds.top - popupContentSize.height
        val y = if (above >= 0) above else anchorBounds.bottom
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

@Composable
internal fun RowScope.PressMenuAction(
    label: String,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (destructive) colors.danger else colors.textPrimary,
            style = WeiboTypography.controlLabel,
        )
    }
}
