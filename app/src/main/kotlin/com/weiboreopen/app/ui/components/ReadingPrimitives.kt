package com.weiboreopen.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboLoadingSkeleton
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSheetDragHandle
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography

@Composable
internal fun WeiboSingleLineText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Text(text, modifier, color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WeiboGlassSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.glassSheet,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = WeiboRadius.sheet, topEnd = WeiboRadius.sheet),
        dragHandle = { WeiboSheetDragHandle() },
    ) { content() }
}

/** Reserve space for the action while the next page is pending. */
@Composable
internal fun PagingFeedback(
    loading: Boolean,
    error: String?,
    retry: () -> Unit,
    loadingLabel: String = "正在加载",
    content: @Composable () -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = WeiboSpacing.minTouchTarget + WeiboSpacing.large * 2),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> WeiboLoadingSkeleton(label = loadingLabel)
            error != null ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = WeiboSpacing.large),
                    horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        error,
                        Modifier.weight(1f),
                        style = WeiboTypography.bodySecondary,
                        color = LocalWeiboColors.current.textSecondary,
                    )
                    WeiboButton("重试", retry, variant = WeiboButtonVariant.Tonal)
                }
            else -> content()
        }
    }
}
