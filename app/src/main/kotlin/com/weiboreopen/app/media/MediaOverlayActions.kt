package com.weiboreopen.app.media

import androidx.compose.runtime.Stable
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostMedia

@Stable
data class ImageViewerActions(
    val onClose: () -> Unit,
    val onSaveOriginal: (PostMedia.Picture) -> Unit,
    val onShare: (PostMedia.Picture) -> Unit,
    val onSaveAllImages: ((List<PostMedia.Picture>) -> Unit)? = null,
    val onOfficialLogin: (() -> Unit)? = null,
)

/** Save and cast receive the active stream. Refresh resolves the original clip within its owning post. */
@Stable
data class VideoPlayerActions(
    val onClose: () -> Unit,
    val onSaveVideo: (Playback) -> Unit,
    val onCastVideo: (Playback) -> Unit,
    val onRefreshExpiredUrl: suspend (PostMedia.Video) -> PostMedia.Video?,
    val onPlayClip: ((Int, Playback) -> Unit)? = null,
    val onOfficialLogin: (() -> Unit)? = null,
    val resumeScope: String? = null,
)
