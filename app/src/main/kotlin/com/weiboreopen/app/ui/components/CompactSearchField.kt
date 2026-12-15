package com.weiboreopen.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboColors
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography

private const val MIN_OUTLINE_CONTRAST = 3f
private const val CONTRAST_OFFSET = 0.05f

internal fun searchOutlineColor(colors: WeiboColors): Color =
    colors.borderStrong.takeIf { contrastRatio(it, colors.surfaceElevated) >= MIN_OUTLINE_CONTRAST }
        ?: colors.textSecondary

internal fun contrastRatio(
    first: Color,
    second: Color,
): Float {
    val a = first.luminance()
    val b = second.luminance()
    return (maxOf(a, b) + CONTRAST_OFFSET) / (minOf(a, b) + CONTRAST_OFFSET)
}

/** One shared search control: one field, one clear icon, no competing submit button. */
@Composable
internal fun CompactSearchField(
    query: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    onSubmit: () -> Unit = {},
    embedded: Boolean = false,
) {
    val colors = LocalWeiboColors.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    var focused by remember { mutableStateOf(false) }
    val pillBg = colors.surfaceElevated
    val focusModifier =
        if (focused) {
            Modifier.border(
                1.25.dp,
                colors.accent.takeIf { contrastRatio(it, pillBg) >= MIN_OUTLINE_CONTRAST }
                    ?: searchOutlineColor(colors),
                shape,
            )
        } else {
            Modifier
        }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (embedded) 44.dp else 48.dp)
            .background(pillBg, shape)
            .then(focusModifier)
            .padding(start = if (embedded) 12.dp else WeiboSpacing.large, end = WeiboSpacing.xSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
    ) {
        SocialIcon(SocialGlyph.Search, if (focused) colors.accent else colors.textTertiary, Modifier.size(18.dp))
        BasicTextField(
            value = query,
            onValueChange = onChange,
            modifier =
                Modifier.weight(1f).onFocusChanged { focused = it.isFocused }.semantics {
                    contentDescription =
                        hint
                },
            singleLine = true,
            textStyle = WeiboTypography.bodyPrimary.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(onSearch = {
                    onSubmit()
                    keyboard?.hide()
                }),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                    if (query.isEmpty()) Text(hint, style = WeiboTypography.bodyPrimary, color = colors.textSecondary)
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) SocialIconButton(SocialGlyph.Close, { onChange("") }, label = "清空搜索")
    }
}
