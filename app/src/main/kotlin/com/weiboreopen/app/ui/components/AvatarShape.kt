package com.weiboreopen.app.ui.components

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import com.weiboreopen.app.design.LocalReaderStyle
import com.weiboreopen.core.AvatarShape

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
