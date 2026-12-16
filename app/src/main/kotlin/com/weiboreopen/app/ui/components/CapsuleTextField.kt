package com.weiboreopen.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography

// Keep the first and last lines inside the curved ends as a draft grows.
internal fun capsuleInputShape(multiline: Boolean): RoundedCornerShape =
    RoundedCornerShape(if (multiline) WeiboSpacing.minTouchTarget / 2 else WeiboRadius.capsule)

internal fun capsuleOutlineColor(
    colors: WeiboColors,
    focused: Boolean,
    isError: Boolean,
): Color? =
    when {
        isError -> colors.danger
        focused ->
            colors.accent.takeIf { contrastRatio(it, colors.surfaceElevated) >= MIN_OUTLINE_CONTRAST }
                ?: searchOutlineColor(colors)
        else -> null
    }

internal fun Modifier.capsuleInputSurface(
    colors: WeiboColors,
    focused: Boolean,
    multiline: Boolean = false,
    isError: Boolean = false,
): Modifier {
    val shape = capsuleInputShape(multiline)
    val outline = capsuleOutlineColor(colors, focused, isError)
    val surface = background(colors.surfaceElevated, shape)
    return if (outline == null) surface else surface.border(1.25.dp, outline, shape)
}

@Composable
internal fun CapsuleInputDecoration(
    interaction: InteractionSource,
    placeholder: String?,
    modifier: Modifier = Modifier,
    multiline: Boolean = true,
    isError: Boolean = false,
    field: @Composable () -> Unit,
) {
    val colors = LocalWeiboColors.current
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier
            .fillMaxWidth()
            .wrapContentHeight(Alignment.Top)
            .heightIn(min = WeiboSpacing.minTouchTarget)
            .capsuleInputSurface(colors, focused, multiline, isError)
            .padding(horizontal = WeiboSpacing.large, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (placeholder != null) {
            Text(
                placeholder,
                style = WeiboTypography.bodyPrimary,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        field()
    }
}

@Composable
internal fun CapsuleTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    errorMessage: String? = null,
    lines: IntRange = 1..1,
) {
    val colors = LocalWeiboColors.current
    val interaction = remember { MutableInteractionSource() }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier =
            modifier.semantics {
                contentDescription = label
                if (errorMessage != null) error(errorMessage)
            },
        singleLine = lines.last == 1,
        minLines = lines.first,
        maxLines = lines.last,
        interactionSource = interaction,
        textStyle = WeiboTypography.bodyPrimary.copy(color = colors.textPrimary),
        cursorBrush = SolidColor(colors.accent),
        decorationBox = { field ->
            CapsuleInputDecoration(
                interaction,
                label.takeIf { value.isEmpty() },
                multiline = lines.last > 1,
                isError = errorMessage != null,
                field = field,
            )
        },
    )
}
