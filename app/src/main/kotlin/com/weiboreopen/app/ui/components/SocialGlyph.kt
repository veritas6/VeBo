package com.weiboreopen.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.logFixtureImage
import com.weiboreopen.app.observedFixtureImage
import com.weiboreopen.core.Author

internal enum class SocialGlyph(
    val label: String,
    val path: String,
    val dots: String = "",
) {
    Menu("打开侧栏", "M4 6.5h16M4 12h16M4 17.5h16"),
    Home("主页", "M3 10l9-7 9 7v9a2 2 0 0 1-2 2h-4v-6H9v6H5a2 2 0 0 1-2-2Z"),
    Filter("筛选", "M3 5h18l-7 8v5l-4 2v-7Z"),
    Sort("阅读顺序", "M7 20V4m-3.5 3.5L7 4l3.5 3.5M17 4v16m-3.5-3.5L17 20l3.5-3.5"),
    Folder("分组", "M3 6h7l2 2h9v12H3Z"),
    Hot(
        "热门",
        "M12 22a7 7 0 0 1-7-7c0-3 1.5-5 3.5-7 .3 2 1.2 3 2 3.5" +
            "C12 9 13 6 13 2c4 3.5 6 8 6 13a7 7 0 0 1-7 7Z",
    ),
    History("历史", "M12 7v5l3 2M3 12a9 9 0 1 0 3-7M3 4v5h5"),
    Edit(
        "编辑",
        "M4 20l1.2-5.1L16.5 3.6a2 2 0 0 1 2.8 0l1.1 1.1a2 2 0 0 1 0 2.8L9.1 18.8 4 20ZM14.5 5.6l3.9 3.9",
    ),
    Drag("拖动排序", "M5 8h14M5 12h14M5 16h14"),
    ReadAll("一键已读（本机）", "M3 12l4 4L17 6M11 16l3 3L22 9"),
    Trash(
        "删除",
        "M4 6h16M9 6V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2" +
            "M6 6l1 13a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-13M10 10v7M14 10v7",
    ),
    Settings("设置", "M4 6h4m4 0h8M4 12h10m4 0h2M4 18h2m4 0h10M10 4v4m6 2v4M8 16v4"),
    At("@我", "M16 8v5.5a2.5 2.5 0 0 0 5 0V12a9 9 0 1 0-4.5 7.8M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0"),
    Expand("完整评论", "M8 4H4v4M16 20h4v-4M4 4l6 6M20 20l-6-6"),
    Search("搜索", "M16 16l4.5 4.5M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0"),
    Back("返回", "M11 5l-7 7 7 7M4 12h16"),
    ChevronRight("前往", "M9 6l6 6-6 6"),
    ChevronDown("展开操作", "M6 9l6 6 6-6"),
    Mail("私信", "M3 5h18v14H3ZM3 6l9 7 9-7"),
    LocationPin("所在地", "M20 10q0 5-8 12Q4 15 4 10a8 8 0 1 1 16 0ZM15 10a3 3 0 1 1-6 0 3 3 0 1 1 6 0"),
    GenderMale("男", "M15 14a6 6 0 1 1-12 0 6 6 0 1 1 12 0m-1-5 7-7m-7 0h7v7"),
    GenderFemale("女", "M18 8a6 6 0 1 1-12 0 6 6 0 1 1 12 0m-6 6v8m-4-4h8"),
    Add("新增", "M12 4.5v15M4.5 12h15"),
    Check("已选中", "M5 12l4.5 4.5L19 7"),
    Refresh("刷新", "M20 4v5.5h-5.5M20 9.5A8.5 8.5 0 1 0 20 15"),
    Previous("上一条", "M5 6v12m14-12L8 12l11 6Z"),
    Play("播放", "M7 4l13 8-13 8Z"),
    Pause("暂停", "M8 5v14m8-14v14"),
    Next("下一条", "M19 6v12M5 6l11 6-11 6Z"),
    More(
        "更多",
        "",
        "M5.75 12a1.25 1.25 0 1 1 2.5 0 1.25 1.25 0 1 1-2.5 0" +
            "M10.75 12a1.25 1.25 0 1 1 2.5 0 1.25 1.25 0 1 1-2.5 0" +
            "M15.75 12a1.25 1.25 0 1 1 2.5 0 1.25 1.25 0 1 1-2.5 0",
    ),
    Repost("转发", "M16.5 3.5 21 8l-4.5 4.5M21 8H7a4 4 0 0 0-4 4M7.5 20.5 3 16l4.5-4.5M3 16h14a4 4 0 0 0 4-4"),
    Comment("评论", "M7 4h10a4 4 0 0 1 4 4v5a4 4 0 0 1-4 4H9l-6 3V8a4 4 0 0 1 4-4Z"),
    Like("点赞", "M12 20.5 4.7 13.4a5.2 5.2 0 0 1 7.3-7.4 5.2 5.2 0 0 1 7.3 7.4Z"),
    Favorite("收藏", "M12 3.2l2.8 5.7 6.3.9-4.6 4.4 1.1 6.2-5.6-2.9-5.6 2.9 1.1-6.2-4.6-4.4 6.3-.9Z"),
    Copy(
        "复制",
        "M10 8h9a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2v-9a2 2 0 0 1 2-2Z" +
            "M5 16a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2",
    ),
    Share(
        "分享",
        "M12 15V3m-4 4 4-4 4 4M8 10H6a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-7a2 2 0 0 0-2-2h-2",
    ),
    Link(
        "复制链接",
        "M10 13a5 5 0 0 0 7.1 0l2.8-2.8a5 5 0 0 0-7.1-7.1L11.2 4.7" +
            "M14 11a5 5 0 0 0-7.1 0L4.1 13.8a5 5 0 0 0 7.1 7.1l1.6-1.6",
    ),
    ExternalLink("打开网页", "M13 5h6v6m0-6-8 8m-2-8H6a1 1 0 0 0-1 1v12a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-3"),
    Visibility(
        "可见范围",
        "M2.5 12s3.5-6 9.5-6 9.5 6 9.5 6-3.5 6-9.5 6-9.5-6-9.5-6ZM15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0",
    ),
    Hidden(
        "隐藏",
        "M3 3l18 18M10 6.2a12 12 0 0 1 2-.2c6 0 9.5 6 9.5 6a14.7 14.7 0 0 1-3.2 3.7" +
            "M15.4 17.4a9.5 9.5 0 0 1-3.4.6c-6 0-9.5-6-9.5-6a15 15 0 0 1 4-4.2M9.9 9.9a3 3 0 0 0 4.2 4.2",
    ),
    User("作者", "M5 21v-2a4 4 0 0 1 4-4h6a4 4 0 0 1 4 4v2M16 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0"),
    Block("屏蔽", "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0ZM5.6 5.6l12.8 12.8"),
    Photo("选图", "M3 4h18v16H3ZM3 17l5-5 4 4 4-6 5 5", "M8 8m-1 0a1 1 0 1 0 2 0 1 1 0 1 0-2 0"),
    Video("视频", "M3 5h12v14H3ZM15 10l6-4v12l-6-4"),
    Emoji(
        "表情",
        "M21 12a9 9 0 1 0-18 0 9 9 0 1 0 18 0ZM8 14q4 5 8 0",
        "M9 10m-1 0a1 1 0 1 0 2 0 1 1 0 1 0-2 0" +
            "M15 10m-1 0a1 1 0 1 0 2 0 1 1 0 1 0-2 0",
    ),
    Topic("插入话题", "M10 4L7 20M17 4l-3 16M4 9h17M3 15h17"),
    Close("移除", "M6.5 6.5l11 11m0-11-11 11"),
    PictureInPicture("画中画", "M3 4h18v16H3zM12 11h6v6h-6z"),
    Cast("投屏", "M3 8V4h18v15h-7M3 10q9 0 9 9M3 14q5 0 5 5", "M3 19m-1 0a1 1 0 1 0 2 0 1 1 0 1 0-2 0"),
    Fullscreen("全屏", "M8 3H5a2 2 0 0 0-2 2v3m18 0V5a2 2 0 0 0-2-2h-3m0 18h3a2 2 0 0 0 2-2v-3M3 16v3a2 2 0 0 0 2 2h3"),
    FullscreenExit("退出全屏", "M4 14h4v4m12-4h-4v4M8 6v4H4m12-4v4h4"),
    VolumeOn("静音播放", "M11 5L6 9H2v6h4l5 4V5ZM15 8a6 6 0 0 1 0 8M18 5a10 10 0 0 1 0 14"),
    VolumeOff("静音", "M11 5L6 9H2v6h4l5 4V5ZM23 9l-6 6M17 9l6 6"),
    Download("保存", "M12 4v11m-4.5-4.5L12 15l4.5-4.5M5 19h14"),
    Bookmark("收藏", "M6 4h12a1 1 0 0 1 1 1v15.5l-7-4.5-7 4.5V5a1 1 0 0 1 1-1Z"),
    Bell("通知", "M18 8a6 6 0 1 0-12 0c0 7-3 8.5-3 8.5h18s-3-1.5-3-8.5M10 20a2.2 2.2 0 0 0 4 0"),
    Shield("安全", "M12 3l7.5 3v5.5c0 4.6-3.2 8.2-7.5 9.5-4.3-1.3-7.5-4.9-7.5-9.5V6L12 3Z"),
    Sun(
        "浅色模式",
        "M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8ZM12 2.5v2M12 19.5v2M4.5 12h-2M21.5 12h-2" +
            "M5.6 5.6l1.4 1.4M17 17l1.4 1.4M18.4 5.6L17 7M7 17l-1.4 1.4",
    ),
    Moon("深色模式", "M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5Z"),
    MoreVertCircle(
        "切换账号",
        "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Z",
        "M12 8m-1.1 0a1.1 1.1 0 1 0 2.2 0 1.1 1.1 0 1 0-2.2 0" +
            "M12 12m-1.1 0a1.1 1.1 0 1 0 2.2 0 1.1 1.1 0 1 0-2.2 0" +
            "M12 16m-1.1 0a1.1 1.1 0 1 0 2.2 0 1.1 1.1 0 1 0-2.2 0",
    ),
}

@Composable
internal fun AuthorAvatar(
    author: Author,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val shape = currentAvatarShape()
    Box(
        modifier =
            modifier
                .size(size)
                .border(0.5.dp, colors.borderSubtle, shape)
                .clip(shape)
                .background(colors.surfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        Text(author.name.take(1), color = colors.textSecondary, style = WeiboTypography.labelMedium)
        if (LocalReaderStyle.current.mediaReading.showAvatars && !author.avatar.isNullOrBlank()) {
            val asset = observedFixtureImage(author.avatar)
            AsyncImage(
                model = rememberAvatarRequest(author.avatar),
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
                onLoading = { logFixtureImage(asset, "started") { "surface=avatar" } },
                onSuccess = { state ->
                    logFixtureImage(asset, "completed") { "source=${state.result.dataSource}" }
                },
            )
        }
    }
}

@Composable
internal fun SocialIconButton(
    glyph: SocialGlyph,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = glyph.label,
    enabled: Boolean = true,
    tint: Color = LocalWeiboColors.current.textSecondary,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.size(WeiboSpacing.minTouchTarget).semantics { contentDescription = label },
        enabled = enabled,
    ) {
        SocialIcon(glyph, if (enabled) tint else tint.copy(alpha = 0.38f))
    }
}

private const val ICON_VIEWPORT = 24f
private val IconStrokeWidth = 1.75.dp

@Composable
internal fun SocialIcon(
    glyph: SocialGlyph,
    color: Color,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
) {
    val outline = remember(glyph) { PathParser().parsePathString(glyph.path).toPath() }
    val dots = remember(glyph) { PathParser().parsePathString(glyph.dots).toPath() }
    val directional = glyph == SocialGlyph.Back || glyph == SocialGlyph.ChevronRight
    val mirror = directional && LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(20.dp)) {
        val factor = size.width / ICON_VIEWPORT
        if (factor == 0f) return@Canvas
        val stroke = Stroke(width = IconStrokeWidth.toPx() / factor, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val pivot = if (mirror) Offset(size.width / 2, 0f) else Offset.Zero
        scale(if (mirror) -1f else 1f, 1f, pivot) {
            scale(factor, factor, Offset.Zero) {
                if (filled) drawPath(outline, color)
                drawPath(outline, color, style = stroke)
                drawPath(dots, color)
            }
        }
    }
}
