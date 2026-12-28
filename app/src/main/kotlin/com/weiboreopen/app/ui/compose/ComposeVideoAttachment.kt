package com.weiboreopen.app.ui.compose

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.app.design.WeiboRadius
import com.weiboreopen.app.design.WeiboSpacing
import com.weiboreopen.app.design.WeiboTypography
import com.weiboreopen.app.ui.components.SocialGlyph
import com.weiboreopen.app.ui.components.SocialIcon
import com.weiboreopen.app.ui.components.SocialIconButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

private const val PREVIEW_WIDTH = 288
private const val PREVIEW_HEIGHT = 192
private const val MILLIS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L

private data class DraftVideoPreview(
    val frame: Bitmap? = null,
    val duration: String? = null,
)

@Composable
internal fun ComposeVideoAttachment(
    uri: String,
    displayName: String?,
    frozen: Boolean,
    onRemove: () -> Unit,
) {
    val preview = rememberDraftVideoPreview(uri)
    val shape = RoundedCornerShape(8.dp)
    val colors = LocalWeiboColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = WeiboSpacing.large, vertical = WeiboSpacing.small)
            .background(colors.surfaceElevated, shape)
            .padding(WeiboSpacing.xSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeiboSpacing.small),
    ) {
        DraftVideoThumbnail(preview, Modifier.size(width = 96.dp, height = 64.dp))
        Column(Modifier.weight(1f)) {
            Text(
                displayName ?: "已选视频",
                color = colors.textPrimary,
                style = WeiboTypography.bodyPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            preview?.duration?.takeIf(String::isNotBlank)?.let { duration ->
                Text(duration, color = colors.textSecondary, style = WeiboTypography.tabularCaption)
            }
        }
        SocialIconButton(SocialGlyph.Close, onRemove, label = "移除视频", enabled = !frozen)
    }
}

@Composable
private fun rememberDraftVideoPreview(uri: String): DraftVideoPreview? =
    key(uri) {
        val preview by produceState<DraftVideoPreview?>(null) {
            value = withContext(Dispatchers.IO) { readDraftVideoPreview(uri) }
        }
        preview
    }

@Composable
internal fun DraftVideoThumbnail(
    uri: String,
    modifier: Modifier = Modifier,
) {
    DraftVideoThumbnail(rememberDraftVideoPreview(uri), modifier)
}

@Composable
private fun DraftVideoThumbnail(
    preview: DraftVideoPreview?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    Box(
        modifier.clip(WeiboRadius.thumbnailShape).background(colors.surfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        val frame = preview?.frame
        if (frame != null) {
            Image(frame.asImageBitmap(), "视频预览", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            SocialIcon(SocialGlyph.Video, colors.textSecondary)
        }
    }
}

private fun readDraftVideoPreview(rawUri: String): DraftVideoPreview {
    val uri = rawUri.toUri()
    val path = uri.path?.takeIf { uri.scheme == "file" } ?: return DraftVideoPreview()
    return try {
        MediaMetadataRetriever().use { media ->
            media.setDataSource(path)
            val duration = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            DraftVideoPreview(readFrame(media), duration?.takeIf { it >= 0 }?.let(::formatVideoDuration))
        }
    } catch (_: RuntimeException) {
        DraftVideoPreview()
    } catch (_: IOException) {
        DraftVideoPreview()
    }
}

private fun readFrame(media: MediaMetadataRetriever): Bitmap? =
    try {
        media.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PREVIEW_WIDTH, PREVIEW_HEIGHT)
    } catch (_: RuntimeException) {
        null
    }

private fun formatVideoDuration(milliseconds: Long): String {
    val seconds = milliseconds / MILLIS_PER_SECOND
    return String.format(Locale.ROOT, "%d:%02d", seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
}
