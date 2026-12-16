package com.weiboreopen.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import com.weiboreopen.core.avatarRequest

@Composable
internal fun rememberAvatarRequest(url: String?): ImageRequest? {
    if (url.isNullOrBlank()) return null
    val context = LocalContext.current
    return remember(context, url) { avatarRequest(context, url) }
}
