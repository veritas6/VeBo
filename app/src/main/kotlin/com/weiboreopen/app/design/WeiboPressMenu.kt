package com.weiboreopen.app.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.WeiboPressMenu(
    state: PressMenuState,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val anchor = state.localAnchor
    val width = 1.dp
    val height = 16.dp
    // Pointer coordinates are physical even in RTL. Material handles window edges using this small parent.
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
        WeiboDropdownMenu(state.expanded, state::dismiss, content = content)
    }
}
