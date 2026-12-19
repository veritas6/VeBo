package com.weiboreopen.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.runtime.Immutable
import com.weiboreopen.core.LinkPreview
import com.weiboreopen.core.LinkPreviewKind
import com.weiboreopen.core.LongImageMediaMode
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

@Immutable
data class LongImageDocument(
    val authorName: String,
    val metaLine: String,
    val bodyText: String,
    val quoteAuthor: String? = null,
    val quoteText: String? = null,
    val footer: String = "",
    val articleTitle: String? = null,
    val quoteArticleTitle: String? = null,
    val articleSource: String? = null,
    val quoteArticleSource: String? = null,
)

fun buildLongImageDocument(
    item: StatusCardItem,
    maxChars: Int = 2400,
): LongImageDocument {
    val quote = (item.quote as? StatusQuote.Visible)?.status
    return LongImageDocument(
        authorName = item.author.name,
        metaLine =
            listOfNotNull(
                item.timeLabel,
                item.ipLocation,
                item.source,
                item.editLabel,
            ).filter(String::isNotBlank).joinToString(" · "),
        bodyText = checkedLongImageText(item.visibleSpans.joinToString("") { it.text }, maxChars),
        articleTitle = item.article?.title ?: item.linkPreview?.title,
        quoteArticleTitle = quote?.article?.title ?: quote?.linkPreview?.title,
        articleSource = item.linkPreview?.exportPrefix(),
        quoteArticleSource = quote?.linkPreview?.exportPrefix(),
        quoteAuthor = quote?.author?.name,
        quoteText = quote?.let { checkedLongImageText(it.visibleSpans.joinToString("") { s -> s.text }, maxChars) },
    )
}

private fun LinkPreview.exportPrefix(): String {
    val base = if (kind == LinkPreviewKind.Webpage) "网页" else "文章"
    return displayHost?.let { "$base · $it" } ?: base
}

private fun checkedLongImageText(
    text: String,
    maxChars: Int,
): String {
    require(text.codePointCount(0, text.length) <= maxChars)
    return text
}

data class TileRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val centerCrop: Boolean = false,
)

internal const val MAX_LONG_IMAGE_MEDIA = 18
internal const val LONG_IMAGE_CONTENT_WIDTH = 952
internal const val LONG_IMAGE_QUOTE_CONTENT_WIDTH = 896
internal const val LONG_IMAGE_SINGLE_MAX_HEIGHT = 1280
internal const val LONG_IMAGE_EXPANDED_MAX_HEIGHT = 2800

private const val TWO_COLUMN_FOUR_COUNT = 4
private const val GRID_THREE_COLUMNS = 3
private const val SINGLE_TILE_WIDTH_RATIO = 16
private const val SINGLE_TILE_HEIGHT_RATIO = 10
private const val GRID_TILE_GAP = 6 // 2 dp at the 1080 px export's 3× scale.
private const val EXPANDED_IMAGE_GAP = 16

fun computeImageTileRects(
    imageCount: Int,
    contentWidth: Int,
    startTop: Int,
    gap: Int = GRID_TILE_GAP,
    mode: LongImageMediaMode = LongImageMediaMode.Thumbnail,
    imageDimensions: List<Pair<Int, Int>> = emptyList(),
): List<TileRect> {
    if (imageCount <= 0 || contentWidth <= 0) return emptyList()
    val count = imageCount.coerceAtMost(MAX_LONG_IMAGE_MEDIA)
    return when {
        mode == LongImageMediaMode.Expanded ->
            computeExpandedRects(count, contentWidth, startTop, gap, imageDimensions)
        count == 1 ->
            listOf(computeSingleThumbnailRect(contentWidth, startTop, imageDimensions.firstOrNull()))
        else -> {
            val columns = if (count == 2 || count == TWO_COLUMN_FOUR_COUNT) 2 else GRID_THREE_COLUMNS
            val spacing = gap.coerceIn(0, (contentWidth - columns) / (columns - 1).coerceAtLeast(1))
            val tileWidth = ((contentWidth - spacing * (columns - 1)) / columns).coerceAtLeast(1)
            List(count) { index ->
                val left = (index % columns) * (tileWidth + spacing)
                val top = startTop + (index / columns) * (tileWidth + spacing)
                TileRect(left, top, left + tileWidth, top + tileWidth, centerCrop = true)
            }
        }
    }
}

private fun computeSingleThumbnailRect(
    contentWidth: Int,
    startTop: Int,
    size: Pair<Int, Int>?,
): TileRect {
    val height =
        if (size != null && size.first > 0 && size.second > 0) {
            (contentWidth.toDouble() * size.second / size.first)
                .roundToInt()
                .coerceIn(1, LONG_IMAGE_SINGLE_MAX_HEIGHT)
        } else {
            contentWidth * SINGLE_TILE_HEIGHT_RATIO / SINGLE_TILE_WIDTH_RATIO
        }
    return TileRect(0, startTop, contentWidth, startTop + height, centerCrop = false)
}

private fun computeExpandedRects(
    count: Int,
    contentWidth: Int,
    startTop: Int,
    gap: Int,
    imageDimensions: List<Pair<Int, Int>>,
): List<TileRect> {
    val spacing = gap.coerceAtLeast(0)
    var top = startTop
    return List(count) { index ->
        val dim = imageDimensions.getOrNull(index)
        val (rectWidth, rectHeight) =
            if (dim != null && dim.first > 0 && dim.second > 0) {
                val naturalHeight = contentWidth.toDouble() * dim.second / dim.first
                if (naturalHeight <= LONG_IMAGE_EXPANDED_MAX_HEIGHT) {
                    contentWidth to naturalHeight.roundToInt().coerceAtLeast(1)
                } else {
                    val scaledW =
                        (LONG_IMAGE_EXPANDED_MAX_HEIGHT.toDouble() * dim.first / dim.second)
                            .roundToInt()
                            .coerceIn(1, contentWidth)
                    scaledW to LONG_IMAGE_EXPANDED_MAX_HEIGHT
                }
            } else {
                contentWidth to (contentWidth * SINGLE_TILE_HEIGHT_RATIO / SINGLE_TILE_WIDTH_RATIO)
            }
        val left = (contentWidth - rectWidth) / 2
        val rect = TileRect(left, top, left + rectWidth, top + rectHeight, centerCrop = false)
        top = rect.bottom + spacing
        rect
    }
}

private const val IMAGE_WIDTH = 1080
private const val MAX_HEIGHT = 32_768
private const val MARGIN = 64
private const val HEADER_GAP = 8
private const val SECTION_GAP = 32
private const val QUOTE_MEDIA_GAP = 24
private const val FOOTER_GAP = 24
private const val CONTENT_WIDTH = IMAGE_WIDTH - 2 * MARGIN
private const val QUOTE_PADDING = 28
private const val QUOTE_RADIUS = 20f
private const val TILE_RADIUS = 14f
private const val AUTHOR_SIZE = 46f
private const val BODY_SIZE = 38f
private const val META_SIZE = 29f
private const val FOOTER_SIZE = 26f
private const val LINE_SPACING = 4f
private const val AUTHOR_LINES = 2
private const val META_LINES = 2
private const val BODY_LINES = 72
private const val QUOTE_LINES = 44

private data class ExportPalette(
    val background: Int,
    val primary: Int,
    val secondary: Int,
    val border: Int,
    val quoteSurface: Int,
)

private const val DARK_BACKGROUND = 0xFF111317.toInt()
private const val DARK_TEXT = 0xFFDCE0E5.toInt()
private const val LIGHT_TEXT = 0xFF14171A.toInt()
private const val DARK_QUOTE_SURFACE = 0xFF1A1E24.toInt()
private const val LIGHT_QUOTE_SURFACE = 0xFFF4F6F8.toInt()
private const val PNG_QUALITY = 100

private fun exportPalette(dark: Boolean): ExportPalette =
    if (dark) {
        ExportPalette(DARK_BACKGROUND, DARK_TEXT, Color.LTGRAY, Color.DKGRAY, DARK_QUOTE_SURFACE)
    } else {
        ExportPalette(Color.WHITE, LIGHT_TEXT, Color.DKGRAY, Color.LTGRAY, LIGHT_QUOTE_SURFACE)
    }

private fun textLayout(
    text: String,
    width: Int,
    size: Float,
    color: Int,
    lines: Int,
    bold: Boolean = false,
): StaticLayout {
    val paint =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    val layout =
        StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(LINE_SPACING, 1f)
            .setMaxLines(lines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    require((0 until layout.lineCount).none { layout.getEllipsisCount(it) > 0 })
    require(layout.getLineEnd(layout.lineCount - 1) == text.length)
    return layout
}

data class ArticleCovers(
    val post: Bitmap? = null,
    val quote: Bitmap? = null,
)

private class ExportArticle(
    title: String,
    sourcePrefix: String?,
    val cover: Bitmap?,
    width: Int,
    top: Int,
    color: Int,
) {
    private val start = top + SECTION_GAP
    private val tile = TileRect(0, start, width, start + width * COVER_HEIGHT / SINGLE_TILE_WIDTH_RATIO, true)
    private val prefix = sourcePrefix?.takeIf(String::isNotBlank) ?: "文章"
    private val caption = textLayout("$prefix · $title", width, BODY_SIZE, color, QUOTE_LINES, true)
    private val captionTop = if (cover == null) start else tile.bottom + HEADER_GAP
    val bottom = captionTop + caption.height

    fun draw(
        canvas: Canvas,
        left: Int,
    ) {
        cover?.let {
            canvas.drawCenterCroppedTile(tile, it, left, Paint(Paint.FILTER_BITMAP_FLAG), rounded = true)
        }
        canvas.drawLayout(caption, left, captionTop)
    }
}

private const val COVER_HEIGHT = 9

private class ExportLayout(
    document: LongImageDocument,
    palette: ExportPalette,
    mediaMode: LongImageMediaMode,
    images: List<Bitmap>,
    quoteImages: List<Bitmap>,
    covers: ArticleCovers,
) {
    val expanded = mediaMode == LongImageMediaMode.Expanded
    private val imageGap = if (expanded) EXPANDED_IMAGE_GAP else GRID_TILE_GAP
    val author = textLayout(document.authorName, CONTENT_WIDTH, AUTHOR_SIZE, palette.primary, AUTHOR_LINES, true)
    val meta = textLayout(document.metaLine, CONTENT_WIDTH, META_SIZE, palette.secondary, META_LINES)
    val footer =
        document.footer.takeIf(String::isNotBlank)?.let {
            textLayout(it, CONTENT_WIDTH, FOOTER_SIZE, palette.secondary, 1)
        }
    val body = textLayout(document.bodyText, CONTENT_WIDTH, BODY_SIZE, palette.primary, BODY_LINES)
    val metaTop = MARGIN + author.height + HEADER_GAP
    val bodyTop = metaTop + meta.height + SECTION_GAP
    private val bodyBottom = bodyTop + body.height
    val tiles =
        computeImageTileRects(
            imageCount = images.size,
            contentWidth = CONTENT_WIDTH,
            startTop = bodyBottom + SECTION_GAP,
            gap = imageGap,
            mode = mediaMode,
            imageDimensions = images.map { it.width to it.height },
        )
    private val mediaEnd = tiles.lastOrNull()?.bottom ?: bodyBottom
    val article =
        document.articleTitle?.let {
            ExportArticle(it, document.articleSource, covers.post, CONTENT_WIDTH, mediaEnd, palette.primary)
        }
    private val postMediaBottom = article?.bottom ?: mediaEnd
    val quote =
        document.quoteAuthor?.let {
            textLayout(
                "@$it\n${document.quoteText.orEmpty()}",
                CONTENT_WIDTH - 2 * QUOTE_PADDING,
                BODY_SIZE,
                palette.primary,
                QUOTE_LINES,
            )
        }
    val quoteTop = postMediaBottom + SECTION_GAP
    val quoteTiles =
        if (quote != null && quoteImages.isNotEmpty()) {
            computeImageTileRects(
                imageCount = quoteImages.size,
                contentWidth = CONTENT_WIDTH - 2 * QUOTE_PADDING,
                startTop = quoteTop + QUOTE_PADDING + quote.height + QUOTE_MEDIA_GAP,
                gap = imageGap,
                mode = mediaMode,
                imageDimensions = quoteImages.map { it.width to it.height },
            )
        } else {
            emptyList()
        }
    private val quoteEnd = quoteTiles.lastOrNull()?.bottom ?: (quoteTop + QUOTE_PADDING + (quote?.height ?: 0))
    val quoteArticle =
        document.quoteArticleTitle?.let {
            ExportArticle(
                it,
                document.quoteArticleSource,
                covers.quote,
                LONG_IMAGE_QUOTE_CONTENT_WIDTH,
                quoteEnd,
                palette.primary,
            )
        }
    val quoteBottom = quote?.let { (quoteArticle?.bottom ?: quoteEnd) + QUOTE_PADDING }
    private val contentBottom = quoteBottom ?: postMediaBottom
    val dividerTop = contentBottom + SECTION_GAP
    val footerTop = dividerTop + FOOTER_GAP
    val height = (footer?.let { footerTop + it.height } ?: contentBottom) + MARGIN
}

/** Caller owns the supplied bitmaps; only the output bitmap is recycled here. */
fun renderStatusLongImagePng(
    document: LongImageDocument,
    darkTheme: Boolean,
    bitmaps: List<Bitmap> = emptyList(),
    maxHeight: Int = MAX_HEIGHT,
    mediaMode: LongImageMediaMode = LongImageMediaMode.Thumbnail,
    quoteBitmaps: List<Bitmap> = emptyList(),
): ByteArray =
    ArticleCovers().renderStatusLongImagePng(document, darkTheme, bitmaps, maxHeight, mediaMode, quoteBitmaps)

internal fun ArticleCovers.renderStatusLongImagePng(
    document: LongImageDocument,
    darkTheme: Boolean,
    bitmaps: List<Bitmap> = emptyList(),
    maxHeight: Int = MAX_HEIGHT,
    mediaMode: LongImageMediaMode = LongImageMediaMode.Thumbnail,
    quoteBitmaps: List<Bitmap> = emptyList(),
): ByteArray {
    val palette = exportPalette(darkTheme)
    val images = bitmaps.filterNot(Bitmap::isRecycled).take(MAX_LONG_IMAGE_MEDIA)
    val quoteImages = quoteBitmaps.filterNot(Bitmap::isRecycled).take(MAX_LONG_IMAGE_MEDIA)
    val layout = ExportLayout(document, palette, mediaMode, images, quoteImages, this)
    require(layout.height <= maxHeight.coerceAtMost(MAX_HEIGHT))
    val bitmap = Bitmap.createBitmap(IMAGE_WIDTH, layout.height, Bitmap.Config.ARGB_8888)
    return try {
        drawExport(Canvas(bitmap), layout, palette, images, quoteImages)
        ByteArrayOutputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, stream))
            stream.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

private fun drawExport(
    canvas: Canvas,
    layout: ExportLayout,
    palette: ExportPalette,
    images: List<Bitmap>,
    quoteImages: List<Bitmap>,
) {
    canvas.drawColor(palette.background)
    canvas.drawLayout(layout.author, MARGIN, MARGIN)
    canvas.drawLayout(layout.meta, MARGIN, layout.metaTop)
    canvas.drawLayout(layout.body, MARGIN, layout.bodyTop)
    canvas.drawExportImages(layout.tiles, images, MARGIN, layout.expanded)
    layout.article?.draw(canvas, MARGIN)
    layout.quote?.let { quote ->
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.quoteSurface }
        canvas.drawRoundRect(
            MARGIN.toFloat(),
            layout.quoteTop.toFloat(),
            (IMAGE_WIDTH - MARGIN).toFloat(),
            requireNotNull(layout.quoteBottom).toFloat(),
            QUOTE_RADIUS,
            QUOTE_RADIUS,
            paint,
        )
        canvas.drawLayout(quote, MARGIN + QUOTE_PADDING, layout.quoteTop + QUOTE_PADDING)
        layout.quoteArticle?.draw(canvas, MARGIN + QUOTE_PADDING)
        canvas.drawExportImages(layout.quoteTiles, quoteImages, MARGIN + QUOTE_PADDING, layout.expanded)
    }
    val footer = layout.footer ?: return
    val divider = Paint().apply { color = palette.border }
    canvas.drawRect(
        MARGIN.toFloat(),
        layout.dividerTop.toFloat(),
        (IMAGE_WIDTH - MARGIN).toFloat(),
        layout.dividerTop + 1f,
        divider,
    )
    canvas.drawLayout(footer, MARGIN, layout.footerTop)
}

private fun Canvas.drawExportImages(
    tiles: List<TileRect>,
    images: List<Bitmap>,
    offsetLeft: Int,
    expanded: Boolean,
) {
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    tiles.zip(images).forEach { (tile, image) ->
        if (tile.centerCrop) {
            drawCenterCroppedTile(tile, image, offsetLeft, paint, rounded = false)
        } else {
            drawFittedTile(tile, image, offsetLeft, paint, rounded = expanded)
        }
    }
}

private fun Canvas.drawCenterCroppedTile(
    tile: TileRect,
    image: Bitmap,
    offsetLeft: Int,
    paint: Paint,
    rounded: Boolean,
) {
    val dst = Rect(offsetLeft + tile.left, tile.top, offsetLeft + tile.right, tile.bottom)
    val dstAspect = dst.width().toFloat() / dst.height().coerceAtLeast(1)
    val srcAspect = image.width.toFloat() / image.height.coerceAtLeast(1)
    val src =
        if (srcAspect > dstAspect) {
            val cropW = (image.height * dstAspect).roundToInt().coerceIn(1, image.width)
            val left = (image.width - cropW) / 2
            Rect(left, 0, left + cropW, image.height)
        } else {
            val cropH = (image.width / dstAspect).roundToInt().coerceIn(1, image.height)
            val top = (image.height - cropH) / 2
            Rect(0, top, image.width, top + cropH)
        }
    drawTileBitmap(image, src, dst, paint, rounded)
}

private fun Canvas.drawFittedTile(
    tile: TileRect,
    image: Bitmap,
    offsetLeft: Int,
    paint: Paint,
    rounded: Boolean,
) {
    val scale =
        minOf(
            (tile.right - tile.left).toFloat() / image.width,
            (tile.bottom - tile.top).toFloat() / image.height,
        )
    val width = (image.width * scale).roundToInt().coerceAtLeast(1)
    val height = (image.height * scale).roundToInt().coerceAtLeast(1)
    val left = offsetLeft + tile.left + (tile.right - tile.left - width) / 2
    val imageTop = tile.top + (tile.bottom - tile.top - height) / 2
    drawTileBitmap(image, null, Rect(left, imageTop, left + width, imageTop + height), paint, rounded)
}

private fun Canvas.drawTileBitmap(
    image: Bitmap,
    src: Rect?,
    dst: Rect,
    paint: Paint,
    rounded: Boolean,
) {
    if (!rounded) return drawBitmap(image, src, dst, paint)
    val clip = Path().apply { addRoundRect(RectF(dst), TILE_RADIUS, TILE_RADIUS, Path.Direction.CW) }
    save()
    clipPath(clip)
    drawBitmap(image, src, dst, paint)
    restore()
}

private fun Canvas.drawLayout(
    layout: StaticLayout,
    left: Int,
    top: Int,
) {
    save()
    translate(left.toFloat(), top.toFloat())
    layout.draw(this)
    restore()
}
