package com.weiboreopen.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.app.design.LocalWeiboColors
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.AvatarShape
import com.weiboreopen.core.avatarRequest

private const val ROUNDED_AVATAR_CORNER_PERCENT = 20

internal fun AvatarShape.clipShape(): Shape =
    when (this) {
        AvatarShape.Square -> RectangleShape
        AvatarShape.RoundedSquare -> RoundedCornerShape(ROUNDED_AVATAR_CORNER_PERCENT)
        AvatarShape.Circle -> CircleShape
    }

@Composable
internal fun currentAvatarShape(): Shape =
    LocalReaderStyle.current.mediaReading.avatarShape
        .clipShape()

@Composable
internal fun rememberAvatarRequest(url: String?): ImageRequest? {
    if (url.isNullOrBlank()) return null
    val context = LocalContext.current
    return remember(context, url) { avatarRequest(context, url) }
}

@Composable
internal fun AccountAvatar(
    account: AccountSummary,
    highlightActive: Boolean,
    initialStyle: TextStyle,
    modifier: Modifier = Modifier,
) {
    val colors = LocalWeiboColors.current
    val highlighted = highlightActive && account.active
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (highlighted) colors.accentSurface else colors.surfaceElevated),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            account.displayName.take(1).ifBlank { "?" },
            style = initialStyle,
            color = if (highlighted) colors.accent else colors.textSecondary,
        )
        if (!account.avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = rememberAvatarRequest(account.avatarUrl),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}
