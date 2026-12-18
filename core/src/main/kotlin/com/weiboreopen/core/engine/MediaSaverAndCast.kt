package com.weiboreopen.core.engine

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import com.weiboreopen.core.DEFAULT_MEDIA_ALBUM
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.LEGACY_MEDIA_ALBUM
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.SinaRefererInterceptor
import com.weiboreopen.core.isLivePhotoWrapper
import com.weiboreopen.core.mediaUrl
import com.weiboreopen.core.parseLivePhotoWrapper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.io.OutputStream

@Immutable
sealed interface SaveProgress {
    /** Null indicates an indeterminate length. */
    data class Downloading(
        val percent: Int?,
    ) : SaveProgress

    @Immutable
    data class Saved(
        val uri: Uri,
        val displayName: String,
        val alreadyExisted: Boolean = false,
    ) : SaveProgress

    data class Failed(
        val reason: String,
    ) : SaveProgress
}

/** Collect each cold flow once per save action. Batch saves emit one terminal result per picture in order. */
class MediaStoreSaver(
    context: Context,
    userAgent: String = DESKTOP_USER_AGENT,
    loopbackOrigin: String? = null,
    private val picturePreferences: () -> PictureReadingPreferences = { PictureReadingPreferences() },
) {
    private val resolver = context.contentResolver
    private val transfer = MediaTransfer(userAgent, loopbackOrigin)

    fun saveImage(
        picture: PostMedia.Picture,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress> =
        saveImage(picture.preferredUrl(!picturePreferences().saveOriginal), displayName, preventDuplicate)

    fun saveImage(
        imageUrl: String,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress> = save(imageUrl, MediaKind.Image, displayName, preventDuplicate)

    fun saveImages(
        pictures: List<PostMedia.Picture>,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress> =
        flow {
            for (picture in pictures) emitAll(saveImage(picture, preventDuplicate = preventDuplicate))
        }

    fun saveVideo(
        video: PostMedia.Video,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress> {
        val directVideo = video.variants.firstOrNull { !it.url.isHlsPlaylist() }
        return save(directVideo?.url, MediaKind.Video, displayName, preventDuplicate)
    }

    fun saveVideo(
        videoUrl: String,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress> = save(videoUrl, MediaKind.Video, displayName, preventDuplicate)

    fun saveLivePhoto(
        picture: PostMedia.Picture,
        displayName: String? = null,
        preventDuplicate: Boolean = false,
    ): Flow<SaveProgress> = save(picture.livePhoto, MediaKind.Video, displayName, preventDuplicate)

    fun saveImageBytes(
        bytes: ByteArray,
        displayName: String,
        mimeType: String = "image/png",
    ): Flow<SaveProgress> =
        flow {
            val (uri, name) =
                transfer.saveImageBytes(
                    bytes,
                    displayName,
                    mimeType,
                    { resolver.createPendingMedia(it, albumName(MediaKind.Image)) },
                ) {
                    emit(SaveProgress.Downloading(it))
                }
            emit(SaveProgress.Saved(uri, name))
        }.saveFailures()

    private fun save(
        rawUrl: String?,
        kind: MediaKind,
        displayName: String?,
        preventDuplicate: Boolean,
    ): Flow<SaveProgress> =
        flow {
            val album = albumName(kind)
            val existing: ((MediaKind, List<String>) -> Pair<Uri, String>?)? =
                if (preventDuplicate) ({ type, names -> resolver.findExistingMedia(type, names, album) }) else null
            val saved =
                transfer.saveWithDedup(
                    rawUrl,
                    kind,
                    displayName,
                    { resolver.createPendingMedia(it, album) },
                    existing,
                ) {
                    emit(SaveProgress.Downloading(it))
                }
            emit(SaveProgress.Saved(saved.uri, saved.displayName, saved.alreadyExisted))
        }.saveFailures()

    private fun albumName(kind: MediaKind): String {
        val prefs = picturePreferences()
        return normalizedAlbumName(if (kind == MediaKind.Image) prefs.pictureAlbum else prefs.videoAlbum)
    }

    private fun Flow<SaveProgress>.saveFailures(): Flow<SaveProgress> =
        catch { error ->
            when (error) {
                is MediaSaveException -> emit(SaveProgress.Failed(error.message.orEmpty()))
                is IOException -> emit(SaveProgress.Failed("媒体下载或写入失败"))
                is SecurityException -> emit(SaveProgress.Failed("无法写入系统相册"))
                else -> throw error
            }
        }.flowOn(Dispatchers.IO)
}

/** Opens a normalized remote video in a system or third-party video player. */
fun buildSystemCastIntent(videoUrl: String): Intent {
    val normalized = requireNotNull(mediaUrl(videoUrl)) { "不支持此视频地址" }
    return Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(normalized), "video/*")
}

internal enum class MediaKind(
    val defaultMimeType: String,
) {
    Image("image/jpeg"),
    Video("video/mp4"),
}

internal data class MediaFile(
    val kind: MediaKind,
    val displayName: String,
    val mimeType: String,
)

internal interface PendingMedia<T> {
    fun open(): OutputStream

    fun publish(): T

    fun discard()
}

internal class MediaTransfer(
    userAgent: String = DESKTOP_USER_AGENT,
    private val loopbackOrigin: String? = null,
) {
    private val client =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(SinaRefererInterceptor({ userAgent }, loopbackOrigin, followMediaRedirects = true))
            .build()

    suspend fun <T> saveWithDedup(
        rawUrl: String?,
        kind: MediaKind,
        displayName: String?,
        createPending: (MediaFile) -> PendingMedia<T>,
        findExisting: ((MediaKind, List<String>) -> Pair<T, String>?)?,
        onProgress: suspend (Int?) -> Unit,
    ): SavedMedia<T> {
        val target = resolveSaveTarget(rawUrl)
        val stem = if (findExisting != null) deterministicMediaStem(target.identityUrl) else null
        if (stem != null) {
            val existing = findExisting?.invoke(kind, mediaNames(stem, kind))
            if (existing != null) return SavedMedia(existing.first, existing.second, true)
        }
        // A trailing dot preserves stems containing dots when mediaFile removes the input suffix.
        val (uri, name) = save(target.requestUrl, kind, stem?.let { "$it." } ?: displayName, createPending, onProgress)
        return SavedMedia(uri, name)
    }

    suspend fun <T> saveImageBytes(
        bytes: ByteArray,
        displayName: String,
        mimeType: String,
        createPending: (MediaFile) -> PendingMedia<T>,
        onProgress: suspend (Int?) -> Unit,
    ): Pair<T, String> {
        bytes.toResponseBody(mimeType.toMediaType()).use { body ->
            val file = mediaFile(MediaKind.Image, body, displayName, displayName)
            return writePending(createPending(file), body, onProgress) to file.displayName
        }
    }

    suspend fun <T> save(
        rawUrl: String?,
        kind: MediaKind,
        displayName: String?,
        createPending: (MediaFile) -> PendingMedia<T>,
        onProgress: suspend (Int?) -> Unit,
    ): Pair<T, String> {
        val target = resolveSaveTarget(rawUrl)
        val request = Request.Builder().url(target.requestUrl).build()
        return client.newCall(request).useResponse { response ->
            val body = response.fullMediaBody()
            val responseUrl = response.request.url
            val pathName =
                if (responseUrl.isLivePhotoWrapper()) {
                    target.identityUrl
                        .toHttpUrl()
                        .pathSegments
                        .last()
                } else {
                    responseUrl.pathSegments.last().ifBlank {
                        target.identityUrl
                            .toHttpUrl()
                            .pathSegments
                            .last()
                    }
                }
            val file = mediaFile(kind, body, pathName, displayName)
            currentCoroutineContext().ensureActive()
            writePending(createPending(file), body, onProgress) to file.displayName
        }
    }

    private fun resolveSaveTarget(rawUrl: String?): SaveTarget {
        val target =
            mediaUrl(rawUrl, loopbackOrigin)?.let { url ->
                if (url.toHttpUrl().isLivePhotoWrapper()) {
                    parseLivePhotoWrapper(url)?.let { SaveTarget(it.requestUrl, it.mediaUrl) }
                } else {
                    SaveTarget(url, url)
                }
            } ?: throw MediaSaveException("没有可保存的媒体地址")
        if (target.requestUrl.isHlsPlaylist() || target.identityUrl.isHlsPlaylist()) {
            throw MediaSaveException("当前视频格式暂不支持保存")
        }
        return target
    }
}

private data class SaveTarget(
    val requestUrl: String,
    val identityUrl: String,
)

private class MediaSaveException(
    message: String,
) : IOException(message)

private fun String.isHlsPlaylist(): Boolean =
    substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true)

private const val PARTIAL_CONTENT = 206
private const val PERCENT_COMPLETE = 100
internal const val MAX_FILE_STEM_LENGTH = 70
internal val unsafeFilename = Regex("[^\\p{L}\\p{N}._-]")
internal val extensionMimeTypes =
    mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "avif" to "image/avif",
        "heic" to "image/heic",
        "mp4" to "video/mp4",
        "mov" to "video/quicktime",
        "webm" to "video/webm",
    )

private fun Response.fullMediaBody(): ResponseBody {
    if (!isSuccessful || code == PARTIAL_CONTENT) throw MediaSaveException("文件下载不完整，请重试")
    return body ?: throw MediaSaveException("未获取到文件内容")
}

private fun mediaFile(
    kind: MediaKind,
    body: ResponseBody,
    pathName: String,
    displayName: String?,
): MediaFile {
    val contentType = body.contentType()?.let { "${it.type}/${it.subtype}" }
    val expectedType = kind.defaultMimeType.substringBefore('/') + "/"
    val mime =
        when {
            contentType == null || contentType == "application/octet-stream" ->
                extensionMimeTypes[pathName.substringAfterLast('.', "").lowercase()]
                    ?.takeIf { it.startsWith(expectedType) } ?: kind.defaultMimeType
            contentType.startsWith(expectedType) -> contentType
            else -> throw MediaSaveException("不支持保存此文件格式")
        }
    val extension = extensionMimeTypes.entries.firstOrNull { it.value == mime }?.key ?: mime.substringAfter('/')
    val stem =
        (displayName ?: pathName)
            .substringBeforeLast('.')
            .replace(unsafeFilename, "_")
            .trim('.')
            .take(MAX_FILE_STEM_LENGTH)
            .takeIf { it.any(Char::isLetterOrDigit) }
            ?: "VeBo_${System.currentTimeMillis()}"
    val safeExtension = extension.replace(unsafeFilename, "_")
    return MediaFile(kind, "$stem.$safeExtension", mime)
}

private suspend fun <T> writePending(
    pending: PendingMedia<T>,
    body: ResponseBody,
    onProgress: suspend (Int?) -> Unit,
): T =
    runCatching {
        pending.open().use { output -> body.copyMediaTo(output, onProgress) }
        currentCoroutineContext().ensureActive()
        pending.publish()
    }.onFailure { error ->
        runCatching(pending::discard).exceptionOrNull()?.let(error::addSuppressed)
    }.getOrThrow()

private suspend fun ResponseBody.copyMediaTo(
    output: OutputStream,
    onProgress: suspend (Int?) -> Unit,
) {
    val length = contentLength()
    val input = byteStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    var percent = 0
    onProgress(percent.takeIf { length > 0 })
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        output.write(buffer, 0, count)
        total += count
        if (length > 0) {
            val nextPercent = (total.toDouble() / length * PERCENT_COMPLETE).toInt().coerceAtMost(PERCENT_COMPLETE)
            if (nextPercent > percent) {
                percent = nextPercent
                onProgress(percent)
            }
        }
    }
    if (total == 0L || (length > 0 && total != length)) throw MediaSaveException("媒体文件为空或不完整")
}

private fun MediaKind.album(): Pair<Uri, String> =
    when (this) {
        MediaKind.Image -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
        MediaKind.Video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
    }

internal fun mediaLookupAlbums(album: String): List<String> =
    if (album == DEFAULT_MEDIA_ALBUM) listOf(album, LEGACY_MEDIA_ALBUM) else listOf(album)

private fun ContentResolver.findExistingMedia(
    kind: MediaKind,
    names: List<String>,
    album: String,
): Pair<Uri, String>? {
    val (collection, directory) = kind.album()
    val placeholders = names.joinToString(",") { "?" }
    val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
    val selection =
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND " +
            "${MediaStore.MediaColumns.DISPLAY_NAME} IN ($placeholders)"
    return mediaLookupAlbums(album).firstNotNullOfOrNull { candidate ->
        val args = (listOf("$directory/$candidate/") + names).toTypedArray()
        query(collection, columns, selection, args, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                ContentUris.withAppendedId(collection, cursor.getLong(0)) to cursor.getString(1)
            } else {
                null
            }
        }
    }
}

private const val MAX_ALBUM_NAME_LENGTH = 48

fun normalizedAlbumName(name: String): String =
    name.trim().takeIf {
        it.isNotEmpty() &&
            it.length <= MAX_ALBUM_NAME_LENGTH &&
            it != "." &&
            it != ".." &&
            it.none { c -> c in "/\\:*?\"<>|" || c.isISOControl() }
    } ?: DEFAULT_MEDIA_ALBUM

private fun ContentResolver.createPendingMedia(
    file: MediaFile,
    album: String,
): PendingMedia<Uri> {
    val (collection, directory) = file.kind.album()
    val values =
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, file.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$directory/$album")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    val uri = insert(collection, values) ?: throw MediaSaveException("无法创建相册文件")
    return object : PendingMedia<Uri> {
        override fun open(): OutputStream = openOutputStream(uri) ?: throw MediaSaveException("无法打开相册文件")

        override fun publish(): Uri {
            val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (update(uri, published, null, null) != 1) throw MediaSaveException("无法保存到系统相册")
            return uri
        }

        override fun discard() {
            delete(uri, null, null)
        }
    }
}

/** Cancels the underlying call even while the coroutine is blocked reading its response body. */
internal suspend fun <T> Call.useResponse(block: suspend (Response) -> T): T =
    coroutineScope {
        val cancellation =
            launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    this@useResponse.cancel()
                }
            }
        try {
            execute().use { block(it) }
        } finally {
            cancellation.cancel()
        }
    }
