package com.weiboreopen.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.weiboreopen.app.R
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.oledThumbnailDimColorFilter
import com.weiboreopen.app.media.previewRequest
import com.weiboreopen.app.media.rememberPreviewAdmission
import com.weiboreopen.core.PostMedia

private const val COVER_ASPECT = 16f / 9f
private const val HEADLINE_EXTRA_SP = 4f
private const val LARGE_FONT = 1.3f
private val titleShade =
    Brush.verticalGradient(
        0f to Color.Transparent,
        0.34f to Color.Black.copy(alpha = 0.57f),
        1f to Color.Black.copy(alpha = 0.75f),
    )

@Composable
internal fun ArticleCard(
    item: StatusCardItem,
    actions: RichTextActions,
    enabled: Boolean,
    detail: Boolean = false,
    quoted: Boolean = false,
) {
    val article = item.article ?: return
    val preferences = LocalReaderStyle.current.mediaReading.pictures
    val url =
        if (preferences.preferSmallImages) {
            article.thumbnail ?: article.cover
        } else {
            article.cover ?: article.thumbnail
        }
    var failed by remember(url, article.id) { mutableStateOf(false) }
    val source = url?.takeUnless { failed }
    val admission = rememberPreviewAdmission(source, preferences.loadImagesWhenIdle)
    val request = previewRequest(source, animate = false, load = admission.allowed)
    val inset = if (quoted) 8.dp else 12.dp
    val touches = remember { RichLinkTouchGate() }
    val size = articleTitleSize(quoted, detail)
    BoxWithConstraints(Modifier.fillMaxWidth().then(admission.modifier)) {
        val width = maxWidth
        val headline = source == null || width < 180.dp
        val surface = if (headline) Modifier else coverSurface(inset, quoted)
        Box(
            surface
                .observeLinkTouches(touches, selectable = false)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = "打开文章",
                    onClick = { if (touches.allowsClick) actions.onUrlClick(article.url) },
                ),
        ) {
            val compact =
                width < 240.dp ||
                    LocalDensity.current.fontScale >= LARGE_FONT ||
                    item.media.any { it is PostMedia.Picture }
            when {
                headline -> NewspaperArticle(article.title, size, inset)
                compact -> CompactArticle(article.title, size, inset, request) { failed = true }
                else -> WideArticle(article.title, size, inset, width / COVER_ASPECT / 2, request) { failed = true }
            }
        }
    }
}

@Composable
private fun coverSurface(
    inset: Dp,
    quoted: Boolean,
): Modifier {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(inset)
    return Modifier
        .clip(shape)
        .background(colors.surfaceElevated)
        .then(if (quoted) Modifier else Modifier.border(0.5.dp, colors.borderSubtle, shape))
}

@Composable
private fun NewspaperArticle(
    title: String,
    size: TextUnit,
    inset: Dp,
) {
    val colors = LocalWeiboColors.current
    val headlineSize = (size.value + HEADLINE_EXTRA_SP).sp
    val label = WeiboTypography.caption.copy(fontSize = 12.sp, letterSpacing = 2.sp)
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 0.5.dp, color = colors.textSecondary)
        Row(
            Modifier.fillMaxWidth().padding(top = inset, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("微博文章", color = colors.textSecondary, style = label, maxLines = 1)
            HorizontalDivider(Modifier.weight(1f), thickness = 0.5.dp, color = colors.borderSubtle)
            Text("↗", color = colors.textSecondary, style = WeiboTypography.bodySecondary)
        }
        Text(
            title,
            modifier = Modifier.padding(bottom = inset),
            color = colors.textPrimary,
            style =
                WeiboTypography.bodyPrimary.copy(
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = headlineSize,
                    lineHeight = headlineSize * 1.38f,
                ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider(thickness = 0.5.dp, color = colors.textSecondary)
    }
}

@Composable
private fun CompactArticle(
    title: String,
    size: TextUnit,
    inset: Dp,
    request: ImageRequest?,
    onFailure: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.fillMaxWidth().padding(inset),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArticleCover(request, onFailure, Modifier.size(72.dp, 54.dp).clip(RoundedCornerShape(6.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ArticleTitle(title, colors.textPrimary, size)
            ArticleLabel(colors.textSecondary)
        }
    }
}

private fun articleTitleSize(
    quoted: Boolean,
    detail: Boolean,
): TextUnit =
    when {
        quoted -> 14.5.sp
        detail -> 17.5.sp
        else -> 15.sp
    }

@Composable
private fun WideArticle(
    title: String,
    size: TextUnit,
    inset: Dp,
    half: Dp,
    request: ImageRequest?,
    onFailure: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().aspectRatio(COVER_ASPECT)) {
        ArticleCover(request, onFailure, Modifier.fillMaxSize())
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(min = half)
                .background(titleShade)
                .padding(start = inset, end = inset, bottom = inset, top = 32.dp),
            contentAlignment = Alignment.BottomStart,
        ) {
            ArticleTitle(title, Color.White, size)
        }
        ArticleLabel(
            Color.White,
            Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .background(Color.Black.copy(alpha = 0.56f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ArticleCover(
    request: ImageRequest?,
    onFailure: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Box(modifier.background(colors.borderSubtle)) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                colorFilter = oledThumbnailDimColorFilter(colors.isDark),
                onError = { onFailure() },
            )
        }
    }
}

@Composable
private fun ArticleTitle(
    title: String,
    color: Color,
    size: TextUnit,
) {
    Text(
        title,
        color = color,
        style = WeiboTypography.bodyPrimary.copy(fontSize = size, lineHeight = size * 1.3f),
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ArticleLabel(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_article), null, Modifier.size(13.dp), tint = color)
        Text("文章", color = color, style = WeiboTypography.caption.copy(fontSize = 12.sp))
    }
}
