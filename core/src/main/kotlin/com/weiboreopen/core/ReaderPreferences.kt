package com.weiboreopen.core

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.Immutable
import com.weiboreopen.core.engine.normalizedAlbumName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val DEFAULT_MEDIA_ALBUM = "VeBo"
internal const val LEGACY_MEDIA_ALBUM = "WeiboReopen"

private const val SMALL_FONT_SCALE = 0.90f
private const val LARGE_FONT_SCALE = 1.12f
private const val EXTRA_LARGE_FONT_SCALE = 1.24f
private const val COMPACT_LINE_SPACING = 0.92f
private const val RELAXED_LINE_SPACING = 1.18f

@Immutable
@Serializable
enum class FontScale(
    val multiplier: Float,
    val label: String,
) {
    Small(SMALL_FONT_SCALE, "小"),
    Normal(1.0f, "标准"),
    Large(LARGE_FONT_SCALE, "大"),
    ExtraLarge(EXTRA_LARGE_FONT_SCALE, "特大"),
}

@Immutable
@Serializable
enum class LineSpacing(
    val multiplier: Float,
    val label: String,
) {
    Compact(COMPACT_LINE_SPACING, "紧凑"),
    Normal(1.0f, "标准"),
    Relaxed(RELAXED_LINE_SPACING, "宽松"),
}

@Immutable
@Serializable
enum class VideoQualityPreference(
    val label: String,
) {
    Adaptive("网络自适应"),
    Clear("优先清晰"),
    DataSaver("优先省流"),
}

@Immutable
@Serializable
enum class AvatarShape(
    val label: String,
) {
    Square("方形"),
    RoundedSquare("圆角方形"),
    Circle("圆形"),
}

@Immutable
@Serializable
enum class LongImageMediaMode(
    val label: String,
) {
    Thumbnail("缩略图"),
    Expanded("展开图片"),
}

@Immutable
@Serializable
data class MediaReadingPreferences(
    val videoFullscreen: Boolean = false,
    val closeVideoOnEnd: Boolean = false,
    val videoGestures: Boolean = true,
    val videoQuality: VideoQualityPreference = VideoQualityPreference.Adaptive,
    val showCommentPictures: Boolean = true,
    val showAvatars: Boolean = true,
    val showReplyPreviews: Boolean = true,
    val directMessageEnterSends: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val pictures: PictureReadingPreferences = PictureReadingPreferences(),
    val videoSaveSound: Boolean = true,
    val avatarShape: AvatarShape = AvatarShape.Circle,
)

@Immutable
@Serializable
data class PictureReadingPreferences(
    val preferSmallImages: Boolean = false,
    val saveOriginal: Boolean = true,
    val pictureAlbum: String = DEFAULT_MEDIA_ALBUM,
    val videoAlbum: String = DEFAULT_MEDIA_ALBUM,
    val compressJpegUploads: Boolean = false,
    val animateFeedImages: Boolean = false,
    val loadImagesWhenIdle: Boolean = false,
    val longImageMediaMode: LongImageMediaMode = LongImageMediaMode.Thumbnail,
    val viewOriginal: Boolean = true,
)

@Immutable
@Serializable
enum class SwipeBackMode(
    val label: String,
) {
    Off("关闭"),
    Left("左滑返回"),
    Right("右滑返回"),
    Both("左右滑动均可返回"),
    ;

    fun accepts(dx: Float): Boolean =
        when (this) {
            Off -> false
            Left -> dx < 0f
            Right -> dx > 0f
            Both -> dx != 0f
        }
}

@Immutable
@Serializable
data class FeedReadingPreferences(
    val hideRecentLikes: Boolean = true,
    val showEngagement: Boolean = true,
    val showFavorite: Boolean = true,
    val preRead: Boolean = false,
    val unreadBadges: UnreadBadgePreferences = UnreadBadgePreferences(),
    val fastScroll: Boolean = false,
    val swipeDetailTabs: Boolean = false,
    val showVerified: Boolean = true,
    val hotCommentPreview: Boolean = false,
    val refreshOnGroupSwitch: Boolean = false,
    val refreshOnStartup: Boolean = false,
    val expandFullText: Boolean = false,
    val swipeBack: SwipeBackMode = SwipeBackMode.Both,
)

@Immutable
@Serializable
data class UnreadBadgePreferences(
    val comments: Boolean = true,
    val mentions: Boolean = true,
    val likes: Boolean = true,
    val directMessages: Boolean = true,
    val followers: Boolean = true,
) {
    fun apply(summary: UnreadSummary): UnreadSummary =
        UnreadSummary(
            comments = summary.comments.takeIf { comments } ?: 0,
            mentions = summary.mentions.takeIf { mentions } ?: 0,
            likes = summary.likes.takeIf { likes } ?: 0,
            followers = summary.followers.takeIf { followers } ?: 0,
            directMessages = summary.directMessages.takeIf { directMessages } ?: 0,
        )
}

@Immutable
@Serializable
data class ReaderPreferences(
    val fontScale: FontScale = FontScale.Normal,
    val lineSpacing: LineSpacing = LineSpacing.Normal,
    val fabOnLeft: Boolean = false,
    val longPressToLike: Boolean = false,
    val hideSubscriptionMessages: Boolean = false,
    val hideComposeButton: Boolean = false,
    val hideHotTab: Boolean = false,
    val mediaReading: MediaReadingPreferences = MediaReadingPreferences(),
    val hideSearchHotTopics: Boolean = false,
    val recordSearchHistory: Boolean = true,
    val keepDockVisible: Boolean = false,
    val latestCommentsByDefault: Boolean = false,
    val feedReading: FeedReadingPreferences = FeedReadingPreferences(),
    val useCustomTabs: Boolean = true,
    val drawerCoverId: String? = null,
)

class ReaderPreferencesStore private constructor(
    openStorage: () -> SharedPreferences,
) {
    internal constructor(storage: SharedPreferences) : this({ storage })

    constructor(
        context: Context,
        name: String = "reader_preferences",
    ) : this({ context.getSharedPreferences(name, Context.MODE_PRIVATE) })

    private val storage by lazy(openStorage)
    private val state = MutableStateFlow(ReaderPreferences())
    val preferences: StateFlow<ReaderPreferences> = state.asStateFlow()

    private var pending: MutableList<(ReaderPreferences) -> ReaderPreferences>? = mutableListOf()
    private val initialization =
        CoroutineScope(Dispatchers.IO).async {
            val loaded = load()
            val migrated = migrateAlbums(loaded)
            synchronized(this@ReaderPreferencesStore) {
                val edits = checkNotNull(pending)
                val initial = edits.fold(migrated) { value, edit -> edit(value) }
                if (edits.isNotEmpty() || migrated != loaded) persist(initial)
                state.value = initial
                pending = null
            }
        }

    suspend fun hydrate() = initialization.await()

    @Synchronized
    fun update(transform: (ReaderPreferences) -> ReaderPreferences) {
        pending?.let {
            it.add(transform)
            return
        }
        val updated = transform(state.value)
        persist(updated)
        state.value = updated
    }

    private fun migrateAlbums(loaded: ReaderPreferences): ReaderPreferences {
        val media = loaded.mediaReading
        val pictures = media.pictures
        if (pictures.pictureAlbum == DEFAULT_MEDIA_ALBUM && pictures.videoAlbum == DEFAULT_MEDIA_ALBUM) return loaded
        val legacy = storage.getString(ALBUM_DEFAULT_KEY, null) == null

        fun album(name: String): String =
            if (legacy && name == LEGACY_MEDIA_ALBUM) DEFAULT_MEDIA_ALBUM else normalizedAlbumName(name)

        val migrated =
            pictures.copy(
                pictureAlbum = album(pictures.pictureAlbum),
                videoAlbum = album(pictures.videoAlbum),
            )
        return loaded.copy(mediaReading = media.copy(pictures = migrated))
    }

    private fun persist(updated: ReaderPreferences) {
        // Write both albums and their default together, including the first edit on a fresh install.
        storage
            .edit()
            .putString(KEY, json.encodeToString(updated))
            .putString(ALBUM_DEFAULT_KEY, DEFAULT_MEDIA_ALBUM)
            .apply()
    }

    private fun load(): ReaderPreferences =
        runCatching { storage.getString(KEY, null)?.let { json.decodeFromString<ReaderPreferences>(it) } }
            .getOrNull() ?: ReaderPreferences()

    private companion object {
        const val KEY = "preferences"
        const val ALBUM_DEFAULT_KEY = "media_album_default"
        val json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                coerceInputValues = true
            }
    }
}

object NetworkQualityAdvisor {
    private const val BALANCED_HEIGHT = 720
    private const val STANDARD_HEIGHT = 480
    private val qualityResolution = Regex("(?:^|_)([0-9]{3,4})p(?:_|$)", RegexOption.IGNORE_CASE)

    // The host app may opt into ACCESS_NETWORK_STATE; this library also works without it.
    // Lint checks the library manifest, but the explicit permission check below guards both calls.
    @android.annotation.SuppressLint("MissingPermission")
    fun isUnmeteredWifi(context: Context): Boolean {
        if (context.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            manager
                ?.getNetworkCapabilities(manager.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        } catch (_: SecurityException) {
            false
        }
    }

    /** Prefer real variant dimensions, then supplied quality labels. Unknown variants retain their original order. */
    fun choosePreferredVideoIndex(
        variants: List<Playback>,
        unmetered: Boolean,
        preference: VideoQualityPreference = VideoQualityPreference.Adaptive,
    ): Int {
        if (variants.isEmpty()) return 0
        val resolutions = variants.map(::resolution)
        val known = variants.indices.filter { resolutions[it] > 0 }
        val balanced = known.filter { resolutions[it] <= BALANCED_HEIGHT }
        return when {
            known.isEmpty() -> 0
            preference == VideoQualityPreference.DataSaver -> known.minBy { resolutions[it] }
            preference == VideoQualityPreference.Clear || unmetered -> known.maxBy { resolutions[it] }
            balanced.isNotEmpty() -> balanced.maxBy { resolutions[it] }
            else -> known.minBy { resolutions[it] }
        }
    }

    private fun resolution(playback: Playback): Int {
        val dimensions = listOfNotNull(playback.width, playback.height).filter { it > 0 }
        if (dimensions.size == 2) return dimensions.min()
        val label =
            playback.quality
                .orEmpty()
                .trim()
                .lowercase()
                .replace(' ', '_')
        return qualityResolution
            .find(label)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()
            ?: when (label) {
                "hd", "高清" -> BALANCED_HEIGHT
                "sd", "标清", "ld" -> STANDARD_HEIGHT
                else -> dimensions.firstOrNull() ?: 0
            }
    }
}
