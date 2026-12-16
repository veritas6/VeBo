package com.weiboreopen.app.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.decode.BitmapFactoryDecoder
import coil3.request.ImageRequest
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.logFixtureImage
import com.weiboreopen.app.observedFixtureImage
import com.weiboreopen.core.PostMedia

private val GridGap = 3.dp
private val CellShape = RoundedCornerShape(12.dp)
private const val WIDESCREEN = 16f / 9f
private const val SINGLE_MAX_WIDTH_DP = 360f
private const val SINGLE_PORTRAIT_MAX_HEIGHT_DP = 196f
private const val SINGLE_REGULAR_MAX_HEIGHT_DP = 224f

internal fun singleMediaPreviewWidth(
    maxWidthDp: Float,
    aspect: Float,
): Float {
    val maxHeight = if (aspect < 1f) SINGLE_PORTRAIT_MAX_HEIGHT_DP else SINGLE_REGULAR_MAX_HEIGHT_DP
    return minOf(maxWidthDp, maxHeight * aspect)
}

internal val LocalTimelineImageMotion = compositionLocalOf<(() -> Boolean)?> { null }

private fun singleTileWidth(media: PostMedia?): Modifier =
    if (media != null) Modifier.widthIn(max = SINGLE_MAX_WIDTH_DP.dp) else Modifier

private fun Modifier.previewSize(
    single: Boolean,
    aspect: Float,
): Modifier =
    if (single) {
        wrapContentWidth(Alignment.Start).widthIn(max = singleMediaPreviewWidth(SINGLE_MAX_WIDTH_DP, aspect).dp)
    } else {
        this
    }

private const val PLAY_MARK_LEFT = 0.41f
private const val PLAY_MARK_TOP = 0.32f
private const val PLAY_MARK_RIGHT = 0.68f

/**
 * Renders [media] in feed order. [onOpenImage] receives the index in the picture-only list
 * (including LivePhotos). [onOpenVideo] and [previewMetadata] use indices in the mixed list.
 */
@Composable
fun MediaGrid(
    media: List<PostMedia>,
    onOpenImage: (Int) -> Unit,
    onOpenVideo: (Int) -> Unit,
    modifier: Modifier = Modifier,
    previewMetadata: Map<Int, MediaPreviewMetadata> = emptyMap(),
) {
    val grid = remember(media) { ThumbnailGrid() }
    val geometry = LocalMediaGeometryCache.current
    val tiles = remember(media) { mediaTiles(media) }
    if (tiles.isEmpty()) return
    val columns = mediaGridLayout(tiles.size).columns
    val rows = remember(tiles) { tiles.chunked(columns) }

    Column(
        modifier = modifier.then(singleTileWidth(tiles.singleOrNull()?.media)),
        verticalArrangement = Arrangement.spacedBy(GridGap),
    ) {
        for (row in rows) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GridGap)) {
                for (tile in row) {
                    key(tile.mediaIndex, tile.media) {
                        MediaGridTile(
                            tile = tile,
                            grid = grid,
                            metadata = previewMetadata[tile.mediaIndex],
                            single = tiles.size == 1,
                            onClick = {
                                if (tile.media is PostMedia.Picture) geometry?.sourceGrid = grid
                                tile.open(onOpenImage, onOpenVideo)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun MediaGridTile(
    tile: MediaTile,
    grid: ThumbnailGrid,
    metadata: MediaPreviewMetadata?,
    single: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val picture = tile.media as? PostMedia.Picture
    val video = tile.media as? PostMedia.Video
    val preferences = LocalReaderStyle.current.mediaReading.pictures
    val source = picture?.preferredUrl(preferences.preferSmallImages) ?: video?.cover
    val geometry = LocalMediaGeometryCache.current
    var loadedAspect by remember(geometry, source) { mutableStateOf(geometry?.aspect(source)) }
    val admission = rememberPreviewAdmission(source, preferences.loadImagesWhenIdle)
    val request = previewRequest(source, preferences.animateFeedImages && video == null, load = admission.allowed)
    val asset = observedFixtureImage(request?.data as? String)
    val scrolling by observedTimelineScrolling(asset)
    val sourceAspect = tile.sourceAspect(metadata, loadedAspect)
    val aspect = if (single) mediaGridLayout(1, sourceAspect ?: tile.placeholderAspect).cellAspect else 1f
    val bias = focusBias(picture?.focus, sourceAspect ?: aspect, aspect, metadata?.alreadyCropped == true)
    val horizontalBias = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -bias.x else bias.x
    val badge = tile.badge(metadata, sourceAspect)
    val thumbnail = rememberThumbnail(grid, tile.pictureIndex, picture?.url, bias, sourceAspect)

    Box(
        modifier =
            modifier
                .previewSize(single, aspect)
                .aspectRatio(aspect)
                .then(admission.modifier)
                .thumbnailBounds(thumbnail)
                .clip(CellShape)
                .border(0.5.dp, LocalWeiboColors.current.borderSubtle, CellShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClickLabel = tile.actionLabel, role = Role.Button, onClick = onClick),
    ) {
        AsyncImage(
            model = request,
            contentDescription = tile.actionLabel,
            modifier = Modifier.fillMaxSize(),
            alignment = BiasAlignment(horizontalBias, bias.y),
            contentScale = ContentScale.Crop,
            onLoading = { logFixtureImage(asset, "started") { "scrolling=$scrolling" } },
            onSuccess = { state ->
                logFixtureImage(asset, "completed") { "source=${state.result.dataSource}" }
                val image = state.result.image
                thumbnail?.previewKey = state.result.memoryCacheKey
                val measured = mediaAspect(image.width, image.height)
                thumbnail?.aspect = measured
                if (loadedAspect == null && measured != null) {
                    geometry?.record(source, measured)
                    loadedAspect = measured
                }
            },
        )
        if (video != null) PlayMark(Modifier.align(Alignment.Center))
        if (badge != null) {
            val corner = if (video == null) Alignment.BottomEnd else Alignment.TopEnd
            TileBadge(badge, Modifier.align(corner).padding(6.dp))
        }
    }
}

internal class PreviewAdmission(
    val allowed: Boolean,
    val modifier: Modifier,
)

private val PreviewAllowed = PreviewAdmission(true, Modifier)

private class DeferredPreview {
    var visible by mutableStateOf(false)
    var started by mutableStateOf(false)
    val admission = PreviewAdmission(false, Modifier.onGloballyPositioned { visible = !it.boundsInRoot().isEmpty })
}

@Composable
internal fun rememberPreviewAdmission(
    source: String?,
    defer: Boolean,
): PreviewAdmission {
    val motion = LocalTimelineImageMotion.current
    if (source == null || motion == null) return PreviewAllowed
    val preview = remember(source, motion) { DeferredPreview() }
    if (!preview.started) {
        if (!defer) {
            SideEffect { preview.started = true }
        } else if (preview.visible && !motion()) {
            SideEffect {
                if (preview.visible && !motion()) preview.started = true
            }
        }
    }
    return if (preview.started || !defer) PreviewAllowed else preview.admission
}

@Composable
private fun observedTimelineScrolling(asset: String?) =
    rememberUpdatedState(asset != null && LocalTimelineImageMotion.current?.invoke() == true)

@Composable
internal fun previewRequest(
    source: String?,
    animate: Boolean,
    load: Boolean,
): ImageRequest? {
    if (!load || source == null) return null
    val context = LocalContext.current
    return remember(context, source, animate) {
        ImageRequest
            .Builder(context)
            .data(source)
            .apply {
                if (!animate) {
                    decoderFactory(BitmapFactoryDecoder.Factory())
                    memoryCacheKeyExtra("animated", "false")
                }
            }.build()
    }
}

@Composable
private fun PlayMark(modifier: Modifier = Modifier) {
    Canvas(modifier.size(36.dp).background(Color.Black.copy(alpha = 0.64f), CircleShape)) {
        val left = size.width * PLAY_MARK_LEFT
        val top = size.height * PLAY_MARK_TOP
        val triangle =
            Path().apply {
                moveTo(left, top)
                lineTo(size.width * PLAY_MARK_RIGHT, center.y)
                lineTo(left, size.height - top)
                close()
            }
        drawPath(triangle, Color.White)
    }
}

@Composable
private fun TileBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier =
            modifier
                .background(Color.Black.copy(alpha = 0.76f), CircleShape)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
    )
}

private data class MediaTile(
    val media: PostMedia,
    val mediaIndex: Int,
    val pictureIndex: Int,
    val videoLabel: String,
) {
    val actionLabel: String
        get() =
            when (media) {
                is PostMedia.Picture -> if (media.livePhoto == null) "查看图片 ${pictureIndex + 1}" else "播放动态照片"
                is PostMedia.Video -> "播放$videoLabel"
            }

    private val videoAspect: Float?
        get() =
            (media as? PostMedia.Video)?.let { video ->
                val playback = video.variants.firstOrNull()
                mediaAspect(playback?.width, playback?.height)
            }

    val placeholderAspect: Float? get() = WIDESCREEN.takeIf { media is PostMedia.Video }

    fun sourceAspect(
        metadata: MediaPreviewMetadata?,
        cachedAspect: Float?,
    ): Float? = metadata?.let { mediaAspect(it.width, it.height) } ?: videoAspect ?: cachedAspect

    fun open(
        onOpenImage: (Int) -> Unit,
        onOpenVideo: (Int) -> Unit,
    ) {
        if (media is PostMedia.Picture && media.livePhoto == null) {
            onOpenImage(pictureIndex)
        } else {
            onOpenVideo(mediaIndex)
        }
    }

    fun badge(
        metadata: MediaPreviewMetadata?,
        aspect: Float?,
    ): String? =
        when (media) {
            is PostMedia.Video -> videoBadge(metadata)
            is PostMedia.Picture ->
                when {
                    media.livePhoto != null -> "LIVE"
                    metadata?.isGif == true || media.url.isGifUrl() -> "GIF"
                    isLongPicture(aspect) -> "长图"
                    else -> null
                }
        }

    private fun videoBadge(metadata: MediaPreviewMetadata?): String {
        val duration = metadata?.durationMs?.takeIf { it > 0 }?.let(::mediaTime)
        val ordinal = videoLabel.substringAfter(' ', "").takeIf(String::isNotEmpty)
        return listOfNotNull(ordinal, duration).joinToString(" · ").ifEmpty { videoLabel }
    }
}

private fun String.isGifUrl(): Boolean = substringBefore('?').substringBefore('#').endsWith(".gif", ignoreCase = true)

private fun mediaTiles(media: List<PostMedia>): List<MediaTile> {
    val videoCount = media.count { it is PostMedia.Video }
    var pictureIndex = 0
    var videoNumber = 0
    return media.mapIndexed { index, item ->
        when (item) {
            is PostMedia.Picture -> MediaTile(item, index, pictureIndex++, "")
            is PostMedia.Video -> {
                videoNumber++
                val label = if (videoCount > 1) "视频 $videoNumber/$videoCount" else "视频"
                MediaTile(item, index, -1, label)
            }
        }
    }
}
