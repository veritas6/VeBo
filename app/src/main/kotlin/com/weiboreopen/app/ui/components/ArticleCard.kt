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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.weiboreopen.core.ArticlePreview
import com.weiboreopen.core.LinkPreview
import com.weiboreopen.core.LinkPreviewKind
import com.weiboreopen.core.PostMedia

private const val COVER_ASPECT = 16f / 9f
private const val HEADLINE_EXTRA_SP = 4f
private const val LARGE_FONT = 1.3f
private const val TITLE_LINE_HEIGHT_MULTIPLIER = 1.36f
private const val NEWSPAPER_LINE_HEIGHT_MULTIPLIER = 1.38f
private const val COVER_RETRY_EXHAUSTED = 2
private val MIN_COVER_WIDTH = 180.dp
private val MIN_LARGE_FONT_COMPACT_WIDTH = 220.dp
private val MIN_WIDE_WIDTH = 240.dp
private val BADGE_MAX_WIDTH = 180.dp
private val titleShade =
    Brush.verticalGradient(
        0f to Color.Transparent,
        0.28f to Color.Black.copy(alpha = 0.48f),
        0.62f to Color.Black.copy(alpha = 0.68f),
        1f to Color.Black.copy(alpha = 0.78f),
    )

private data class PreviewCardSpec(
    val key: String,
    val title: String,
    val url: String,
    val primaryCover: String?,
    val fallbackCover: String?,
    val badgeLabel: String,
    val mastheadLabel: String,
    val clickLabel: String,
    val isWebpage: Boolean,
)

private fun orderedCovers(
    cover: String?,
    thumbnail: String?,
    preferSmall: Boolean,
): Pair<String?, String?> {
    val primary = if (preferSmall) thumbnail ?: cover else cover ?: thumbnail
    val secondary = if (preferSmall) cover else thumbnail
    return primary to secondary?.takeUnless { it == primary }
}

private fun ArticlePreview.toSpec(preferSmall: Boolean): PreviewCardSpec {
    val (primary, fallback) = orderedCovers(cover, thumbnail, preferSmall)
    return PreviewCardSpec(
        key = "article:$id",
        title = title,
        url = url,
        primaryCover = primary,
        fallbackCover = fallback,
        badgeLabel = "文章",
        mastheadLabel = "微博文章",
        clickLabel = "打开文章",
        isWebpage = false,
    )
}

private fun LinkPreview.toSpec(preferSmall: Boolean): PreviewCardSpec {
    val (primary, fallback) = orderedCovers(cover, thumbnail, preferSmall)
    val host = displayHost
    val isWebpage = kind == LinkPreviewKind.Webpage
    val badge =
        when {
            isWebpage -> host ?: "网页"
            host != null -> "文章 · $host"
            else -> "文章"
        }
    return PreviewCardSpec(
        key = "link:$kind:${id ?: url}",
        title = title,
        url = url,
        primaryCover = primary,
        fallbackCover = fallback,
        badgeLabel = badge,
        mastheadLabel = badge,
        clickLabel = if (isWebpage) "打开网页" else "打开文章",
        isWebpage = isWebpage,
    )
}

private fun StatusCardItem.previewSpec(preferSmall: Boolean): PreviewCardSpec? =
    article?.toSpec(preferSmall) ?: linkPreview?.toSpec(preferSmall)

private enum class PreviewLayoutMode { Newspaper, TextWebpage, Compact, Wide }

private data class PreviewLayoutMetrics(
    val mode: PreviewLayoutMode,
    val titleSize: TextUnit,
    val inset: Dp,
    val width: Dp,
)

private fun resolvePreviewMode(
    spec: PreviewCardSpec,
    hasCover: Boolean,
    width: Dp,
    fontScale: Float,
    hasPictures: Boolean,
): PreviewLayoutMode {
    val tightLargeFont = width < MIN_LARGE_FONT_COMPACT_WIDTH && fontScale >= LARGE_FONT
    val textFallback = !hasCover || width < MIN_COVER_WIDTH || tightLargeFont
    val compact = width < MIN_WIDE_WIDTH || fontScale >= LARGE_FONT || hasPictures
    return when {
        !spec.isWebpage && textFallback -> PreviewLayoutMode.Newspaper
        spec.isWebpage && textFallback -> PreviewLayoutMode.TextWebpage
        spec.isWebpage || compact -> PreviewLayoutMode.Compact
        else -> PreviewLayoutMode.Wide
    }
}

@Composable
internal fun ArticleCard(
    item: StatusCardItem,
    actions: RichTextActions,
    enabled: Boolean,
    detail: Boolean = false,
    quoted: Boolean = false,
) {
    val preferences = LocalReaderStyle.current.mediaReading.pictures
    val spec = item.previewSpec(preferences.preferSmallImages) ?: return
    var coverAttempt by remember(spec.key, spec.primaryCover, spec.fallbackCover) { mutableIntStateOf(0) }
    val source =
        when (coverAttempt) {
            0 -> spec.primaryCover
            1 -> spec.fallbackCover
            else -> null
        }
    val onCoverFailure = {
        coverAttempt = if (coverAttempt == 0 && spec.fallbackCover != null) 1 else COVER_RETRY_EXHAUSTED
    }
    val admission = rememberPreviewAdmission(source, preferences.loadImagesWhenIdle)
    val request = previewRequest(source, animate = false, load = admission.allowed)
    val inset = if (quoted) 8.dp else 12.dp
    val touches = remember { RichLinkTouchGate() }
    val size = articleTitleSize(quoted, detail)
    val fontScale = LocalDensity.current.fontScale
    val hasPictures = item.media.any { it is PostMedia.Picture }
    BoxWithConstraints(Modifier.fillMaxWidth().then(admission.modifier)) {
        val width = maxWidth
        val mode = resolvePreviewMode(spec, source != null, width, fontScale, hasPictures)
        val surface = if (mode == PreviewLayoutMode.Newspaper) Modifier else coverSurface(inset, quoted)
        Box(
            surface
                .observeLinkTouches(touches, selectable = false)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = spec.clickLabel,
                    onClick = { if (touches.allowsClick) actions.onUrlClick(spec.url) },
                ),
        ) {
            PreviewCardBody(PreviewLayoutMetrics(mode, size, inset, width), spec, request, onCoverFailure)
        }
    }
}

@Composable
private fun PreviewCardBody(
    metrics: PreviewLayoutMetrics,
    spec: PreviewCardSpec,
    request: ImageRequest?,
    onFailure: () -> Unit,
) {
    when (metrics.mode) {
        PreviewLayoutMode.Newspaper ->
            NewspaperArticle(spec.title, spec.mastheadLabel, metrics.titleSize, metrics.inset)
        PreviewLayoutMode.TextWebpage ->
            TextWebpageCard(spec.title, spec.badgeLabel, metrics.titleSize, metrics.inset)
        PreviewLayoutMode.Compact ->
            CompactArticle(spec.title, spec.badgeLabel, metrics.titleSize, metrics.inset, request, onFailure)
        PreviewLayoutMode.Wide ->
            WideArticle(
                spec,
                metrics.titleSize,
                metrics.inset,
                metrics.width / COVER_ASPECT / 2,
                request,
                onFailure,
            )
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
    masthead: String,
    size: TextUnit,
    inset: Dp,
) {
    val colors = LocalWeiboColors.current
    val headlineSize = (size.value + HEADLINE_EXTRA_SP).sp
    val label = WeiboTypography.caption.copy(fontSize = 12.sp, letterSpacing = 1.5.sp)
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 0.5.dp, color = colors.textSecondary)
        Row(
            Modifier.fillMaxWidth().padding(top = inset, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                masthead,
                color = colors.textSecondary,
                style = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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
                    lineHeight = headlineSize * NEWSPAPER_LINE_HEIGHT_MULTIPLIER,
                ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider(thickness = 0.5.dp, color = colors.textSecondary)
    }
}

@Composable
private fun TextWebpageCard(
    title: String,
    label: String,
    size: TextUnit,
    inset: Dp,
) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            ArticleTitle(title, colors.textPrimary, size)
            ArticleLabel(label, colors.textSecondary)
        }
        Text("↗", color = colors.textSecondary, style = WeiboTypography.bodySecondary)
    }
}

@Composable
private fun CompactArticle(
    title: String,
    label: String,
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
            ArticleLabel(label, colors.textSecondary)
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
    spec: PreviewCardSpec,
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
            ArticleTitle(spec.title, Color.White, size)
        }
        ArticleLabel(
            spec.badgeLabel,
            Color.White,
            Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .widthIn(max = BADGE_MAX_WIDTH)
                .background(Color.Black.copy(alpha = 0.58f), RoundedCornerShape(6.dp))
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
        style = WeiboTypography.bodyPrimary.copy(fontSize = size, lineHeight = size * TITLE_LINE_HEIGHT_MULTIPLIER),
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ArticleLabel(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_article), null, Modifier.size(12.dp), tint = color)
        Text(
            label,
            color = color,
            style = WeiboTypography.caption.copy(fontSize = 12.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
