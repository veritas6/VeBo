package com.weiboreopen.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography

internal const val MIN_OUTLINE_CONTRAST = 3f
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

internal class SearchFieldStyle(
    val embedded: Boolean = false,
    val onBack: (() -> Unit)? = null,
)

/** One shared search control: one field, one clear icon, no competing submit button. */
@Composable
internal fun CompactSearchField(
    query: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    onSubmit: () -> Unit = {},
    style: SearchFieldStyle = SearchFieldStyle(),
) {
    val embedded = style.embedded
    val onBack = style.onBack
    val inset = if (embedded) 12.dp else WeiboSpacing.large
    val colors = LocalWeiboColors.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (embedded) 44.dp else 48.dp)
            .capsuleInputSurface(colors, focused)
            .padding(start = if (onBack != null) 0.dp else inset, end = WeiboSpacing.xSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
    ) {
        if (onBack == null) {
            SocialIcon(SocialGlyph.Search, if (focused) colors.accent else colors.textTertiary, Modifier.size(18.dp))
        } else {
            SocialIconButton(SocialGlyph.Back, onBack, tint = colors.textPrimary)
        }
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
