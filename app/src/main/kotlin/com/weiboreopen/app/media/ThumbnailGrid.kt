package com.weiboreopen.app.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil3.memory.MemoryCache
import com.weiboreopen.app.design.ScreenTransition
import com.weiboreopen.app.design.WeiboRadius

private const val CHROME_START = 0.5f

// Each mounted grid owns its own indices, even if a quote or detail repeats the same URLs.
internal class ThumbnailGrid {
    private val tiles = mutableMapOf<Int, ThumbnailTile>()

    fun register(
        index: Int,
        tile: ThumbnailTile,
    ) {
        tiles[index] = tile
    }

    fun remove(
        index: Int,
        tile: ThumbnailTile,
    ) {
        tiles.remove(index, tile)
    }

    fun find(
        index: Int,
        url: String,
        viewport: IntSize,
        reduced: Boolean,
    ): ThumbnailTile? = if (reduced) null else tiles[index]?.takeIf { it.url == url && it.visibleIn(viewport) }
}

internal class ThumbnailTile(
    val url: String,
) {
    var bounds = Rect.Zero
        private set
    private var root = IntSize.Zero
    var coordinates: LayoutCoordinates? = null
    var aspect: Float? = null
    var bias = MediaOffset(0f, 0f)
    var previewKey: MemoryCache.Key? = null
    var covered by mutableStateOf(false)

    fun place(
        rect: Rect,
        viewport: IntSize,
    ) {
        bounds = rect
        root = viewport
    }

    fun visibleIn(viewport: IntSize): Boolean {
        // Resolve only the requested tile, including any movement of its scrolling ancestors.
        coordinates?.let {
            if (!it.isAttached) return false
            place(it.boundsInRoot(), it.findRootCoordinates().size)
        }
        return root == viewport &&
            !bounds.isEmpty &&
            bounds.overlaps(Rect(0f, 0f, viewport.width.toFloat(), viewport.height.toFloat()))
    }

    fun frame(
        size: Size,
        aspect: Float,
        progress: Float,
        zoom: Float = 1f,
        drag: ImageDrag = ImageDrag(),
    ): ImageFrame {
        val p = progress.coerceIn(0f, 1f)
        val fit = fitMediaSize(MediaSize(size.width, size.height), aspect)
        val widthScale = size.width / fit.width
        val crop = maxOf(bounds.width / fit.width, bounds.height / fit.height)
        val shift =
            Offset(
                (bounds.width - fit.width * crop) * bias.x / 2f,
                (bounds.height - fit.height * crop) * bias.y / 2f,
            )
        val center = Offset(size.width / 2f, size.height / 2f)
        val height = if (zoom > 1f) size.height else minOf(size.height, fit.height * widthScale)
        val extent = Offset(size.width, height) * (drag.scale / 2f)
        val destination = Rect(center + drag.offset - extent, center + drag.offset + extent)
        return ImageFrame(
            clip = lerp(bounds, destination, p),
            scale = lerp(crop, zoom * widthScale * drag.scale, p),
            translation = (bounds.center + shift - center) * (1f - p) + drag.offset * p,
            cornerDp = lerp(WeiboRadius.thumbnail.value, drag.cornerDp, p),
        )
    }
}

internal data class ImageDrag(
    val offset: Offset = Offset.Zero,
    val scale: Float = 1f,
    val cornerDp: Float = 0f,
)

internal data class ImageFrame(
    val clip: Rect,
    val scale: Float,
    val translation: Offset,
    val cornerDp: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline = Outline.Rounded(RoundRect(clip, CornerRadius(with(density) { cornerDp.dp.toPx() })))
}

@Composable
internal fun rememberThumbnail(
    grid: ThumbnailGrid,
    index: Int,
    url: String?,
    bias: MediaOffset,
    aspect: Float?,
): ThumbnailTile? {
    if (url == null) return null
    val tile = remember(grid, index, url) { ThumbnailTile(url) }
    SideEffect {
        tile.bias = bias
        if (aspect != null) tile.aspect = aspect
    }
    DisposableEffect(grid, index, tile) {
        grid.register(index, tile)
        onDispose { grid.remove(index, tile) }
    }
    return tile
}

internal fun Modifier.thumbnailBounds(tile: ThumbnailTile?) =
    if (tile == null) {
        this
    } else {
        onPlaced { tile.coordinates = it }.graphicsLayer { alpha = if (tile.covered) 0f else 1f }
    }

internal class ImageWindow {
    var size by mutableStateOf(IntSize.Zero)
        private set
    val height get() = size.height.toFloat().coerceAtLeast(1f)
    var changed by mutableStateOf(false)
        private set

    fun resize(next: IntSize) {
        if (size != IntSize.Zero && size != next) changed = true
        size = next
    }
}

@Composable
internal fun rememberImageFlight(
    transition: ScreenTransition,
    index: Int,
    url: String,
    reduced: Boolean,
    revealSource: Boolean,
): ImageFlight {
    val cache = LocalMediaGeometryCache.current
    val grid = remember(cache) { cache?.sourceGrid }
    val window = remember { ImageWindow() }
    val orientation = LocalConfiguration.current.orientation
    val original = remember { orientation }
    val flight = ImageFlight(transition, grid, index, url, reduced || orientation != original, window)
    DisposableEffect(cache, grid) {
        onDispose { if (cache?.sourceGrid === grid) cache?.sourceGrid = null }
    }
    val thumbnail = flight.tile.takeUnless { revealSource }
    DisposableEffect(thumbnail) {
        thumbnail?.covered = true
        onDispose { thumbnail?.covered = false }
    }
    return flight
}

internal class ImageFlight(
    private val transition: ScreenTransition,
    private val grid: ThumbnailGrid?,
    private val index: Int,
    private val url: String,
    private val reduced: Boolean,
    val window: ImageWindow,
) {
    val tile get() = if (window.changed) null else grid?.find(index, url, window.size, reduced)
    val progress get() = if (tile != null) transition.visibility else 1f
    val chrome get() = ((progress - CHROME_START) / (1f - CHROME_START)).coerceIn(0f, 1f)

    fun frame(
        size: Size,
        zoom: ImageZoom,
        drag: ImageDrag,
    ): ImageFrame? {
        val p = progress
        return if (p < 1f || drag.offset != Offset.Zero) tile?.frame(size, zoom.aspect, p, zoom.scale, drag) else null
    }
}
