package com.weiboreopen.app

import android.graphics.Bitmap
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import com.weiboreopen.app.ui.components.ArticleCovers
import com.weiboreopen.app.ui.components.LONG_IMAGE_CONTENT_WIDTH
import com.weiboreopen.app.ui.components.LONG_IMAGE_EXPANDED_MAX_HEIGHT
import com.weiboreopen.app.ui.components.LONG_IMAGE_QUOTE_CONTENT_WIDTH
import com.weiboreopen.app.ui.components.LONG_IMAGE_SINGLE_MAX_HEIGHT
import com.weiboreopen.app.ui.components.MAX_LONG_IMAGE_MEDIA
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.buildLongImageDocument
import com.weiboreopen.app.ui.components.renderStatusLongImagePng
import com.weiboreopen.core.LongImageMediaMode
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.engine.SaveProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TWO_COLUMN_DECODE_PX = 512
private const val THREE_COLUMN_DECODE_PX = 360
private const val TWO_BY_TWO_COUNT = 4

internal fun AppWorkspace.exportLongImage(
    post: Status,
    item: StatusCardItem,
    darkTheme: Boolean,
    imageLoader: coil3.ImageLoader? = null,
) {
    val mediaMode = model.readerPreferences.value.mediaReading.pictures.longImageMediaMode
    scope.launch {
        notice("正在生成长图…")
        val full = resolveFullPostForLongImage(post)
        if (full == null) {
            notice("暂时无法获取全文，请重试")
            return@launch
        }
        val png =
            try {
                withContext(Dispatchers.Default) {
                    renderFullPostLongImage(full, post, item, darkTheme, mediaMode, imageLoader)
                }
            } catch (_: IllegalArgumentException) {
                notice("内容超出长图生成上限，未保存")
                return@launch
            }
        repository.saveImageBytes(png, "VeBo_${post.id}.png").collect { state ->
            when (state) {
                is SaveProgress.Saved -> notice("长图已保存到系统相册")
                is SaveProgress.Failed -> notice(userFailureMessage(state.reason, "长图未保存，请重试"))
                is SaveProgress.Downloading -> Unit
            }
        }
    }
}

private suspend fun AppWorkspace.resolveFullPostForLongImage(post: Status): Status? =
    if (post.details.isLongText && !post.details.isLongTextExpanded) {
        (repository.detail(post.mblogId) as? com.weiboreopen.core.WeiboResult.Success)
            ?.value
            ?.takeIf { it.details.isLongTextExpanded || !it.details.isLongText }
    } else {
        post
    }

private suspend fun AppWorkspace.renderFullPostLongImage(
    full: Status,
    original: Status,
    item: StatusCardItem,
    darkTheme: Boolean,
    mediaMode: LongImageMediaMode,
    imageLoader: coil3.ImageLoader?,
): ByteArray {
    val postPictures = full.media.filterIsInstance<PostMedia.Picture>().take(MAX_LONG_IMAGE_MEDIA)
    val quotePictures =
        full.repost
            ?.takeUnless(Status::isDeleted)
            ?.media
            ?.filterIsInstance<PostMedia.Picture>()
            .orEmpty()
            .take(MAX_LONG_IMAGE_MEDIA)
    val bitmaps = loadLongImageBitmaps(postPictures, mediaMode, LONG_IMAGE_CONTENT_WIDTH, imageLoader)
    val quoteBitmaps = loadLongImageBitmaps(quotePictures, mediaMode, LONG_IMAGE_QUOTE_CONTENT_WIDTH, imageLoader)
    val covers =
        ArticleCovers(
            loadCover(full, imageLoader),
            full.repost?.takeUnless(Status::isDeleted)?.let { loadCover(it, imageLoader) },
        )
    return try {
        val fullItem =
            if (full === original) {
                item
            } else {
                full.toCardItem(
                    model.emojis.value
                        ?.takeIf { it.source === source }
                        ?.entries
                        .orEmpty(),
                )
            }
        val document = buildLongImageDocument(fullItem)
        covers.renderStatusLongImagePng(
            document = document,
            darkTheme = darkTheme,
            bitmaps = bitmaps,
            mediaMode = mediaMode,
            quoteBitmaps = quoteBitmaps,
        )
    } finally {
        bitmaps.forEach(Bitmap::recycle)
        quoteBitmaps.forEach(Bitmap::recycle)
        covers.post?.recycle()
        covers.quote?.recycle()
    }
}

private suspend fun AppWorkspace.loadLongImageBitmaps(
    pictures: List<PostMedia.Picture>,
    mode: LongImageMediaMode,
    contentWidth: Int,
    imageLoader: coil3.ImageLoader?,
): List<Bitmap> {
    if (pictures.isEmpty()) return emptyList()
    val loader = imageLoader ?: model.images
    val useGridThumbnail = mode == LongImageMediaMode.Thumbnail && pictures.size > 1
    val (targetWidth, targetHeight) =
        when {
            mode == LongImageMediaMode.Expanded -> contentWidth to LONG_IMAGE_EXPANDED_MAX_HEIGHT
            pictures.size == 1 -> contentWidth to LONG_IMAGE_SINGLE_MAX_HEIGHT
            pictures.size == 2 || pictures.size == TWO_BY_TWO_COUNT -> TWO_COLUMN_DECODE_PX to TWO_COLUMN_DECODE_PX
            else -> THREE_COLUMN_DECODE_PX to THREE_COLUMN_DECODE_PX
        }
    return pictures.mapNotNull { picture ->
        val url = if (useGridThumbnail) picture.preferredUrl(small = true) else picture.url
        loadExportBitmap(url, targetWidth, targetHeight, loader)
    }
}

private suspend fun AppWorkspace.loadCover(
    status: Status,
    loader: coil3.ImageLoader?,
): Bitmap? {
    val url =
        status.article?.let { it.cover ?: it.thumbnail }
            ?: status.linkPreview?.let { it.cover ?: it.thumbnail }
    return url?.let {
        loadExportBitmap(it, LONG_IMAGE_CONTENT_WIDTH, LONG_IMAGE_CONTENT_WIDTH, loader ?: model.images)
    }
}

private suspend fun AppWorkspace.loadExportBitmap(
    url: String,
    targetWidth: Int,
    targetHeight: Int,
    loader: coil3.ImageLoader,
): Bitmap? =
    runCatching {
        val request =
            ImageRequest
                .Builder(context)
                .data(url)
                .size(targetWidth, targetHeight)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .allowHardware(false)
                .build()
        loader
            .execute(request)
            .image
            ?.toBitmap()
    }.getOrNull()
