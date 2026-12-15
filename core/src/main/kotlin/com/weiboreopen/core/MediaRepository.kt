package com.weiboreopen.core

import com.weiboreopen.core.engine.DlnaCastEngine
import com.weiboreopen.core.engine.DlnaDevice
import com.weiboreopen.core.engine.MediaStoreSaver
import com.weiboreopen.core.engine.SaveProgress
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface WeiboMedia {
    suspend fun refreshVideoUrls(mblogId: String): WeiboResult<List<String>>

    suspend fun refreshLivePhotoUrl(
        mblogId: String,
        picture: PostMedia.Picture,
    ): WeiboResult<String?> = WeiboResult.Success(null)

    fun playVideos(
        manager: SingleExoPlayerManager,
        post: Status,
        clip: Int = 0,
        selected: Playback? = null,
    )

    fun saveImage(
        picture: PostMedia.Picture,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress>

    fun saveVideo(
        video: PostMedia.Video,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress>

    fun saveImages(
        pictures: List<PostMedia.Picture>,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress>

    fun saveLivePhoto(
        picture: PostMedia.Picture,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress>

    fun saveImageBytes(
        bytes: ByteArray,
        displayName: String,
        mimeType: String = "image/png",
    ): Flow<SaveProgress>

    suspend fun discoverCastDevices(): List<DlnaDevice>

    suspend fun castVideo(
        device: DlnaDevice,
        videoUrl: String,
    ): Result<Unit>
}

internal class MediaRepository(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val saver: Lazy<MediaStoreSaver>?,
    private val cast: DlnaCastEngine,
) : WeiboMedia {
    override suspend fun refreshVideoUrls(mblogId: String): WeiboResult<List<String>> =
        api.refreshVideoUrls(mblogId).parse { payloads.status(it)?.videoUrls().orEmpty() }

    override suspend fun refreshLivePhotoUrl(
        mblogId: String,
        picture: PostMedia.Picture,
    ): WeiboResult<String?> =
        api.refreshVideoUrls(mblogId).parse { payload ->
            val cover = picture.url.substringBefore('?')
            payloads
                .status(payload)
                ?.media
                ?.filterIsInstance<PostMedia.Picture>()
                ?.singleOrNull { it.url.substringBefore('?') == cover }
                ?.livePhoto
        }

    override fun playVideos(
        manager: SingleExoPlayerManager,
        post: Status,
        clip: Int,
        selected: Playback?,
    ) {
        manager.play(post.videoUrls(clip, selected), clip) {
            val fresh = api.refreshVideoUrls(post.mblogId).parse(payloads::status)
            val updated = (fresh as? WeiboResult.Success)?.value
            updated?.videoUrls(clip, selected, refresh = true).orEmpty()
        }
    }

    override fun saveImage(
        picture: PostMedia.Picture,
        displayName: String?,
        preventDuplicate: Boolean,
    ): Flow<SaveProgress> = saver?.value?.saveImage(picture, displayName, preventDuplicate) ?: noMediaSaver

    override fun saveVideo(
        video: PostMedia.Video,
        displayName: String?,
        preventDuplicate: Boolean,
    ): Flow<SaveProgress> = saver?.value?.saveVideo(video, displayName, preventDuplicate) ?: noMediaSaver

    override fun saveImages(
        pictures: List<PostMedia.Picture>,
        preventDuplicate: Boolean,
    ): Flow<SaveProgress> = saver?.value?.saveImages(pictures, preventDuplicate) ?: noMediaSaver

    override fun saveLivePhoto(
        picture: PostMedia.Picture,
        displayName: String?,
        preventDuplicate: Boolean,
    ): Flow<SaveProgress> = saver?.value?.saveLivePhoto(picture, displayName, preventDuplicate) ?: noMediaSaver

    override fun saveImageBytes(
        bytes: ByteArray,
        displayName: String,
        mimeType: String,
    ): Flow<SaveProgress> = saver?.value?.saveImageBytes(bytes, displayName, mimeType) ?: noMediaSaver

    override suspend fun discoverCastDevices(): List<DlnaDevice> = cast.discover()

    override suspend fun castVideo(
        device: DlnaDevice,
        videoUrl: String,
    ): Result<Unit> = cast.cast(device, videoUrl)

    private companion object {
        val noMediaSaver = flowOf(SaveProgress.Failed("系统相册未配置"))
    }
}

private fun Status.videoUrls(
    selectedClip: Int = -1,
    selected: Playback? = null,
    refresh: Boolean = false,
): List<String> =
    videos.filter { it.preferredUrl != null }.mapIndexedNotNull { index, video ->
        if (index != selectedClip || selected == null) {
            video.preferredUrl
        } else if (refresh) {
            video.variants.firstOrNull { it.quality == selected.quality && it.height == selected.height }?.url
                ?: video.preferredUrl
        } else {
            selected.url
        }
    }
