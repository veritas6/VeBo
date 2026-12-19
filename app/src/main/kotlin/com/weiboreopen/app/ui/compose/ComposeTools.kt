package com.weiboreopen.app.ui.compose

import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.WeiboButton
import com.weiboreopen.app.design.WeiboButtonVariant
import com.weiboreopen.app.design.WeiboHairlineDivider
import com.weiboreopen.app.design.WeiboHapticType
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.design.rememberReducedMotion
import com.weiboreopen.app.design.rememberWeiboHaptics
import com.weiboreopen.app.media.MediaGridGap
import com.weiboreopen.app.ui.components.CompactSearchField
import com.weiboreopen.app.ui.components.SearchFieldStyle
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import com.weiboreopen.core.Emoji

@Immutable
internal data class ComposeTools(
    val onPick: () -> Unit,
    val onEmoji: () -> Unit,
    val onTopic: () -> Unit,
    val onMention: () -> Unit = {},
    val onVideo: () -> Unit,
)

@Composable
internal fun ComposeToolBar(
    state: ComposeUiState,
    frozen: Boolean,
    emojiOpen: Boolean,
    actions: ComposeTools,
) {
    val colors = LocalWeiboColors.current
    WeiboHairlineDivider()
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.mode == ComposeMode.NewPost || state.mode is ComposeMode.Comment) {
            SocialIconButton(SocialGlyph.Photo, actions.onPick, enabled = state.canAddImages && !frozen)
        }
        if (state.mode == ComposeMode.NewPost) {
            SocialIconButton(SocialGlyph.Video, actions.onVideo, label = "选择视频", enabled = state.canAddVideo && !frozen)
        }
        SocialIconButton(
            SocialGlyph.Emoji,
            actions.onEmoji,
            label = if (emojiOpen) "关闭表情" else "选择表情",
            enabled = !frozen,
            tint = if (emojiOpen) colors.accent else colors.textSecondary,
        )
        SocialIconButton(SocialGlyph.Topic, actions.onTopic, enabled = !frozen)
        SocialIconButton(SocialGlyph.At, actions.onMention, label = "提及用户", enabled = !frozen)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (state.characterCount > 0) {
                Text(
                    "${state.characterCount} 字",
                    Modifier.padding(end = WeiboSpacing.small),
                    color = colors.textSecondary,
                    style = WeiboTypography.tabularCaption,
                    maxLines = 1,
                )
            }
        }
    }
}

@Immutable
internal data class SlotGridGeometry(
    val tileW: Float,
    val tileH: Float,
    val gapPx: Float,
    val columns: Int = StaticSlotDragMath.COLUMNS,
)

/**
 * Pure static-slot geometry for flicker-free drag-to-reorder photo grids.
 *
 * Invariant: Hit-testing always evaluates against immutable slot coordinates captured at layout time,
 * never against mid-animation visual rects — mathematically eliminating back-and-forth swap oscillation.
 */
internal object StaticSlotDragMath {
    const val COLUMNS = 3

    fun slotOrigin(
        slot: Int,
        geometry: SlotGridGeometry,
    ): Offset {
        val col = slot % geometry.columns
        val row = slot / geometry.columns
        return Offset(col * (geometry.tileW + geometry.gapPx), row * (geometry.tileH + geometry.gapPx))
    }

    fun hitTestSlot(
        centerX: Float,
        centerY: Float,
        count: Int,
        geometry: SlotGridGeometry,
    ): Int {
        if (count <= 0 || geometry.tileW <= 0f || geometry.tileH <= 0f) return -1
        return (0 until count).firstOrNull { slot ->
            val origin = slotOrigin(slot, geometry)
            centerX in origin.x..(origin.x + geometry.tileW) &&
                centerY in origin.y..(origin.y + geometry.tileH)
        } ?: -1
    }

    fun moveSlot(
        order: List<Int>,
        fromSlot: Int,
        toSlot: Int,
    ): List<Int> {
        if (fromSlot !in order.indices || toSlot !in order.indices || fromSlot == toSlot) return order
        val next = order.toMutableList()
        val moved = next.removeAt(fromSlot)
        next.add(toSlot, moved)
        return next
    }
}

private const val DRAG_LIFT_SCALE = 1.06f
private const val DRAG_Z_INDEX = 10f
private const val INDEX_BADGE_ALPHA = 0.58f
private val PhotoTileHeight = 82.dp

private class PhotoDragState(
    initialCount: Int,
) {
    var draggingHomeIndex by mutableIntStateOf(-1)
    var currentSlot by mutableIntStateOf(-1)
    var previewOrder by mutableStateOf((0 until initialCount).toList())
    var dragDelta by mutableStateOf(Offset.Zero)

    fun start(
        homeIndex: Int,
        count: Int,
    ) {
        draggingHomeIndex = homeIndex
        currentSlot = homeIndex
        previewOrder = (0 until count).toList()
        dragDelta = Offset.Zero
    }

    fun dragBy(
        homeIndex: Int,
        amount: Offset,
        count: Int,
        geometry: SlotGridGeometry,
    ): Boolean {
        dragDelta += amount
        val origin = StaticSlotDragMath.slotOrigin(homeIndex, geometry) + dragDelta
        val hit =
            StaticSlotDragMath.hitTestSlot(
                centerX = origin.x + geometry.tileW / 2f,
                centerY = origin.y + geometry.tileH / 2f,
                count = count,
                geometry = geometry,
            )
        if (hit < 0 || hit == currentSlot) return false
        previewOrder = StaticSlotDragMath.moveSlot(previewOrder, currentSlot, hit)
        currentSlot = hit
        return true
    }

    fun finish(): Pair<Int, Int>? {
        val start = draggingHomeIndex
        val end = currentSlot
        draggingHomeIndex = -1
        currentSlot = -1
        dragDelta = Offset.Zero
        return (start to end).takeIf { start >= 0 && end >= 0 && start != end }
    }

    fun cancel(count: Int) {
        draggingHomeIndex = -1
        currentSlot = -1
        previewOrder = (0 until count).toList()
        dragDelta = Offset.Zero
    }
}

@Composable
internal fun ComposeImageGrid(
    uris: List<String>,
    frozen: Boolean,
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit,
) {
    if (uris.isEmpty()) return
    val density = LocalDensity.current
    val drag = remember(uris) { PhotoDragState(uris.size) }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.xSmall),
        verticalArrangement = Arrangement.spacedBy(WeiboSpacing.xSmall),
    ) {
        if (uris.size > 1) ComposeImageGridHeader(uris.size)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cols = StaticSlotDragMath.COLUMNS
            val rows = (uris.size + cols - 1) / cols
            val tileW = (maxWidth - MediaGridGap * (cols - 1)) / cols
            val geometry =
                SlotGridGeometry(
                    tileW = with(density) { tileW.toPx() },
                    tileH = with(density) { PhotoTileHeight.toPx() },
                    gapPx = with(density) { MediaGridGap.toPx() },
                    columns = cols,
                )
            val gridHeight = PhotoTileHeight * rows + MediaGridGap * (rows - 1).coerceAtLeast(0)
            Box(Modifier.fillMaxWidth().height(gridHeight)) {
                uris.forEachIndexed { homeIndex, uri ->
                    DraggablePhotoTile(
                        uri = uri,
                        homeIndex = homeIndex,
                        count = uris.size,
                        tileWidth = tileW,
                        geometry = geometry,
                        frozen = frozen,
                        drag = drag,
                        onMove = onMove,
                        onRemove = { onRemove(uri) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposeImageGridHeader(count: Int) {
    val colors = LocalWeiboColors.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$count/$MAX_POST_IMAGES", style = WeiboTypography.caption, color = colors.textTertiary)
        Text("长按拖动排序", style = WeiboTypography.caption, color = colors.accent)
    }
}

@Suppress("LongParameterList") // Renders one draggable tile bound to shared static-slot geometry.
@Composable
private fun DraggablePhotoTile(
    uri: String,
    homeIndex: Int,
    count: Int,
    tileWidth: androidx.compose.ui.unit.Dp,
    geometry: SlotGridGeometry,
    frozen: Boolean,
    drag: PhotoDragState,
    onMove: (Int, Int) -> Unit,
    onRemove: () -> Unit,
) {
    val reduced = rememberReducedMotion()
    val haptics = rememberWeiboHaptics()
    val latestOnMove by rememberUpdatedState(onMove)
    val isDragged = drag.draggingHomeIndex == homeIndex
    val targetSlot = drag.previewOrder.indexOf(homeIndex).coerceAtLeast(0)
    val targetOrigin = StaticSlotDragMath.slotOrigin(targetSlot, geometry)
    val animatedOrigin by animateOffsetAsState(
        targetValue = targetOrigin,
        animationSpec = Motion.springOrSnap(Motion.Snappy, reduced),
        label = "PhotoSlot-$homeIndex",
    )
    val visualOrigin =
        if (isDragged) {
            StaticSlotDragMath.slotOrigin(homeIndex, geometry) + drag.dragDelta
        } else {
            animatedOrigin
        }
    val canReorder = !frozen && count > 1
    Box(
        Modifier
            .width(tileWidth)
            .height(PhotoTileHeight)
            .zIndex(if (isDragged) DRAG_Z_INDEX else 0f)
            .graphicsLayer {
                translationX = visualOrigin.x
                translationY = visualOrigin.y
                val scale = if (isDragged && !reduced) DRAG_LIFT_SCALE else 1f
                scaleX = scale
                scaleY = scale
                shadowElevation = if (isDragged) 12.dp.toPx() else 0f
            }.photoReorderSemantics(canReorder, homeIndex, count, onMove)
            .photoDragGesture(canReorder, homeIndex, count, geometry, drag, haptics) { from, to ->
                latestOnMove(from, to)
            },
    ) {
        ComposeImageThumbnail(
            uri = uri,
            position = targetSlot + 1,
            numbered = count > 1,
            frozen = frozen,
            onRemove = onRemove,
        )
    }
}

private fun Modifier.photoReorderSemantics(
    enabled: Boolean,
    homeIndex: Int,
    count: Int,
    onMove: (Int, Int) -> Unit,
): Modifier {
    if (!enabled) return this
    return semantics {
        customActions =
            buildList {
                if (homeIndex > 0) {
                    add(
                        CustomAccessibilityAction("向左移动第 ${homeIndex + 1} 张图片") {
                            onMove(homeIndex, homeIndex - 1)
                            true
                        },
                    )
                }
                if (homeIndex < count - 1) {
                    add(
                        CustomAccessibilityAction("向右移动第 ${homeIndex + 1} 张图片") {
                            onMove(homeIndex, homeIndex + 1)
                            true
                        },
                    )
                }
            }
    }
}

@Suppress("LongParameterList")
private fun Modifier.photoDragGesture(
    enabled: Boolean,
    homeIndex: Int,
    count: Int,
    geometry: SlotGridGeometry,
    drag: PhotoDragState,
    haptics: com.weiboreopen.app.design.WeiboHaptics,
    onCommitMove: (Int, Int) -> Unit,
): Modifier {
    if (!enabled) return this
    return pointerInput(homeIndex, count, geometry, drag) {
        detectDragGesturesAfterLongPress(
            onDragStart = {
                haptics.perform(WeiboHapticType.SegmentSnap)
                drag.start(homeIndex, count)
            },
            onDragEnd = {
                drag.finish()?.let { (start, end) -> onCommitMove(start, end) }
            },
            onDragCancel = { drag.cancel(count) },
            onDrag = { change, amount ->
                change.consume()
                if (drag.dragBy(homeIndex, amount, count, geometry)) {
                    haptics.perform(WeiboHapticType.SegmentSnap)
                }
            },
        )
    }
}

@Composable
private fun ComposeImageThumbnail(
    uri: String,
    position: Int,
    numbered: Boolean,
    frozen: Boolean,
    onRemove: () -> Unit,
) {
    val colors = LocalWeiboColors.current
    Box(
        Modifier
            .fillMaxSize()
            .clip(RectangleShape)
            .background(colors.surfaceElevated),
    ) {
        AsyncImage(uri, "已选图片 $position", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (numbered) {
            Text(
                position.toString(),
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = INDEX_BADGE_ALPHA), CircleShape)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                color = Color.White,
                style = WeiboTypography.tabularCaption,
            )
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(WeiboSpacing.minTouchTarget)
                .semantics { contentDescription = "移除这张图片" }
                .clickable(enabled = !frozen, role = Role.Button, onClick = onRemove),
            contentAlignment = Alignment.TopEnd,
        ) {
            Box(
                Modifier
                    .padding(4.dp)
                    .size(22.dp)
                    .background(Color.Black.copy(alpha = INDEX_BADGE_ALPHA), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                SocialIcon(
                    SocialGlyph.Close,
                    if (frozen) Color.White.copy(alpha = 0.5f) else Color.White,
                    Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
internal fun ComposeOptionChip(
    label: String,
    frozen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val shape = RoundedCornerShape(WeiboRadius.capsule)
    val tint = if (frozen) colors.textTertiary else colors.accent
    Box(
        modifier
            .heightIn(min = WeiboSpacing.minTouchTarget)
            .clip(shape)
            .clickable(enabled = !frozen, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .background(if (frozen) colors.surfaceElevated else colors.accentSurface, shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.weight(1f, fill = false),
                color = tint,
                style = WeiboTypography.labelMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Canvas(Modifier.size(12.dp)) {
                val dx = 3.dp.toPx()
                val dy = 1.5.dp.toPx()
                val tip = center + Offset(0f, dy)
                drawLine(tint, center + Offset(-dx, -dy), tip, 1.25.dp.toPx(), StrokeCap.Round)
                drawLine(tint, tip, center + Offset(dx, -dy), 1.25.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

@Composable
internal fun ComposeMentionStrip(
    suggestions: List<String>,
    frozen: Boolean,
    onSelect: (String) -> Unit,
) {
    val names =
        remember(suggestions) { suggestions.map { it.trim().removePrefix("@") }.filter(String::isNotBlank).distinct() }
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = WeiboSpacing.large),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
    ) {
        items(items = names, key = { it }, contentType = { "mention" }) { name ->
            WeiboButton("@$name", { onSelect(name) }, variant = WeiboButtonVariant.Ghost, enabled = !frozen)
        }
    }
}

@Composable
internal fun ComposePostingOption(
    state: ComposeUiState,
    frozen: Boolean,
    onChange: (ComposeUiState) -> Unit,
) {
    val option =
        when (state.mode) {
            is ComposeMode.Comment -> "同时转发" to state.alsoRepost
            is ComposeMode.Repost -> "同时评论" to state.alsoComment
            else -> return
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = WeiboSpacing.minTouchTarget)
                .toggleable(
                    value = option.second,
                    enabled = !frozen,
                    role = Role.Checkbox,
                    onValueChange = { checked ->
                        val updated =
                            if (state.mode is ComposeMode.Comment) {
                                state.setAlsoRepost(
                                    checked,
                                )
                            } else {
                                state.setAlsoComment(checked)
                            }
                        onChange(updated)
                    },
                ).padding(horizontal = WeiboSpacing.large),
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = option.second, onCheckedChange = null, enabled = !frozen)
        Text(option.first, color = LocalWeiboColors.current.textSecondary, style = WeiboTypography.labelMedium)
    }
}

@Composable
internal fun ComposeEmojiPanel(
    catalog: List<Emoji>,
    recent: List<String>,
    frozen: Boolean,
    onSelect: (String) -> Unit,
) {
    val colors = LocalWeiboColors.current
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(catalog, recent, query) { filterEmoji(catalog, recent, query) }
    Column(Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = WeiboSpacing.large)) {
        CompactSearchField(
            query = query,
            onChange = { if (!frozen) query = it },
            hint = "搜索表情",
            modifier = Modifier.padding(top = WeiboSpacing.small),
            style = SearchFieldStyle(embedded = true),
        )
        if (filtered.isEmpty()) {
            Text(
                if (catalog.isEmpty()) "表情暂未加载" else "没有找到表情",
                modifier = Modifier.padding(vertical = WeiboSpacing.large),
                color = colors.textSecondary,
                style = WeiboTypography.bodySecondary,
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(WeiboSpacing.minTouchTarget),
                modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp),
                contentPadding = PaddingValues(vertical = WeiboSpacing.small),
            ) {
                items(items = filtered, key = { it.shortcode }, contentType = { "emoji" }) { emoji ->
                    Box(
                        modifier =
                            Modifier
                                .heightIn(min = WeiboSpacing.minTouchTarget)
                                .semantics { contentDescription = emoji.shortcode }
                                .clickable(enabled = !frozen, role = Role.Button) { onSelect(emoji.shortcode) },
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(emoji.url, null, Modifier.size(26.dp))
                    }
                }
            }
        }
    }
}

internal fun filterEmoji(
    catalog: List<Emoji>,
    recent: List<String>,
    query: String,
): List<Emoji> {
    val byCode = catalog.associateBy(Emoji::shortcode)
    val search = query.trim()
    return if (search.isBlank()) {
        (recent.mapNotNull(byCode::get) + byCode.values).distinctBy(Emoji::shortcode)
    } else {
        byCode.values.filter { it.shortcode.contains(search, ignoreCase = true) }
    }
}
