package com.weiboreopen.core

import androidx.compose.runtime.Immutable
import com.weiboreopen.core.engine.FeedSortOrder
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val JsonElement?.fields: Map<String, JsonElement> get() = (this as? JsonObject).orEmpty()
internal val JsonElement?.rows: List<JsonElement> get() = (this as? JsonArray).orEmpty()

internal fun Map<String, JsonElement>.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)

internal fun Map<String, JsonElement>.flag(key: String): Boolean? =
    when (text(key)) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    }

internal val JsonElement?.content: JsonElement? get() = fields["data"] ?: this

@Immutable
@Serializable
data class Author(
    val id: String,
    val name: String,
    val avatar: String?,
    val verified: Boolean = false,
    val verificationType: Int? = null,
    val following: Boolean? = null,
    val followMe: Boolean? = null,
    val verificationTypeExt: Int? = null,
    val specialFollow: Boolean? = null,
) {
    val isMutualFollow: Boolean get() = following == true && followMe == true
}

@Immutable
@Serializable
data class Playback(
    val url: String,
    val quality: String?,
    val width: Int?,
    val height: Int?,
    val platformLabel: String? = null,
)

@Immutable
@Serializable
data class PictureFocus(
    val x: Float?,
    val y: Float?,
    val width: Float? = null,
    val height: Float? = null,
)

@Immutable
@Serializable
sealed interface PostMedia {
    @Immutable
    @Serializable
    data class Picture(
        val url: String,
        val livePhoto: String?,
        val focus: PictureFocus?,
        val thumbnailUrl: String? = null,
    ) : PostMedia {
        fun preferredUrl(small: Boolean): String = if (small) thumbnailUrl ?: url else url
    }

    @Immutable
    @Serializable
    data class Video(
        val cover: String?,
        val variants: List<Playback>,
        val objectId: String? = null,
        val shortUrl: String? = null,
    ) : PostMedia {
        val preferredUrl: String? get() = variants.firstOrNull()?.url
    }
}

@Immutable
@Serializable
data class AdSignals(
    val promotion: Boolean,
    val type: Int?,
    val state: Int?,
    val title: String?,
    val paid: Boolean,
    val marked: Boolean,
) {
    val isAd: Boolean get() = promotion || type == 2 || (state ?: 0) > 0 || paid || marked || title in adTitles

    private companion object {
        val adTitles = setOf("广告", "推广", "商业推广", "赞助")
    }
}

@Immutable
@Serializable
data class PostDetails(
    val isLongText: Boolean,
    val ads: AdSignals,
    val favorited: Boolean?,
    val liked: Boolean?,
    val isLongTextExpanded: Boolean = false,
    val isPinned: Boolean = false,
)

@Immutable
@Serializable
data class Status(
    val id: String,
    val mblogId: String,
    val author: Author,
    val text: String,
    @Serializable(with = InstantStringSerializer::class) val createdAt: Instant?,
    val details: PostDetails,
    val media: List<PostMedia>,
    val repost: Status?,
    val repostsCount: Int = 0,
    val commentsCount: Int = 0,
    val attitudesCount: Int = 0,
    val regionName: String? = null,
    val sourceLabel: String? = null,
    val editCount: Int = 0,
    val urlCards: List<UrlCard> = emptyList(),
    val mediaMeta: List<MediaMeta> = emptyList(),
    val isDeleted: Boolean = false,
    val textIsRaw: Boolean = false,
    val article: ArticlePreview? = null,
    val pictureLinks: Map<String, List<String>> = emptyMap(),
    val linkPreview: LinkPreview? = null,
) {
    val displayText: String
        get() = text.withoutMediaLinks(resolvedMediaLinks(), !textIsRaw)

    val rawLinkCount: Int
        get() = RichText.linksIn(RichText.plainText(text, textIsRaw)).size

    val videos: List<PostMedia.Video> get() = media.filterIsInstance<PostMedia.Video>()
}

@Immutable
data class FeedPage(
    val posts: List<Status>,
    val nextCursor: String?,
    val nextPage: Int? = null,
    val continuationFailure: WeiboResult.Failure? = null,
) {
    val visiblePosts: List<Status> get() =
        posts.filterNot {
            it.details.ads.isAd ||
                it.repost
                    ?.details
                    ?.ads
                    ?.isAd == true
        }
    val filteredCount: Int get() = posts.size - visiblePosts.size
}

@Immutable
data class Comment(
    val id: String,
    val author: Author,
    val text: String,
    val replies: List<Comment>,
    val createdAt: Instant? = null,
    val likesCount: Int = 0,
    val liked: Boolean = false,
    val floorNumber: Int? = null,
    val regionName: String? = null,
    val picUrl: String? = null,
    val totalReplies: Int = 0,
    val isLikedByAuthor: Boolean = false,
    val replyToAuthor: String? = null,
    val textIsRaw: Boolean = false,
    val pictureUrls: List<String> = listOfNotNull(picUrl),
)

@Immutable
data class CommentPage(
    val comments: List<Comment>,
    val nextCursor: String?,
)

@Immutable
data class FeedGroup(
    val id: String,
    val name: String,
    val type: String? = null,
    val apiPath: String? = null,
    val containerId: String? = null,
    val canRename: Boolean? = null,
    val canDelete: Boolean? = null,
    val isCustom: Boolean = type == "20",
)

@Immutable
data class Emoji(
    val shortcode: String,
    val url: String,
)

@Immutable
@Serializable
data class UrlCard(
    val title: String,
    val url: String,
    val shortUrl: String? = null,
    val iconUrl: String? = null,
    val type: String? = null,
    val objectId: String? = null,
)

@Immutable
@Serializable
data class MediaMeta(
    val cutType: Int? = null,
    val isLongPic: Boolean = false,
    val isGif: Boolean = false,
    val durationSeconds: Int? = null,
    val width: Int? = null,
    val height: Int? = null,
)

@Immutable
data class HotSearchItem(
    val rank: Int,
    val word: String,
    val rawNum: Long = 0,
    val labelName: String? = null,
    val isAd: Boolean = false,
)

@Immutable
enum class UserGender {
    Male,
    Female,
    Unknown,
}

@Immutable
data class UserProfile(
    val id: String,
    val name: String,
    val avatar: String? = null,
    val coverUrl: String? = null,
    val description: String = "",
    val verifiedReason: String? = null,
    val followersCount: Long? = null,
    val friendsCount: Int = 0,
    val statusesCount: Int = 0,
    val following: Boolean? = null,
    val followMe: Boolean? = null,
    val location: String? = null,
    val verified: Boolean = false,
    val verificationType: Int? = null,
    val gender: UserGender = UserGender.Unknown,
    val remark: String? = null,
    val specialFollow: Boolean? = null,
    val blocked: Boolean? = null,
)

@Immutable
data class UserProfileDetail(
    val uid: String,
    val gender: UserGender = UserGender.Unknown,
    val birthday: String? = null,
    val createdAt: String? = null,
    val ipLocation: String? = null,
    val location: String? = null,
    val description: String? = null,
    val verifiedReason: String? = null,
    val education: String? = null,
    val career: String? = null,
    val website: String? = null,
) {
    val hasExtendedInfo: Boolean
        get() =
            !createdAt.isNullOrBlank() ||
                !birthday.isNullOrBlank() ||
                !ipLocation.isNullOrBlank() ||
                !education.isNullOrBlank() ||
                !career.isNullOrBlank() ||
                !website.isNullOrBlank()
}

@Immutable
enum class DraftMode { Publish, Comment, Reply, Repost }

@Immutable
enum class ContentDeclaration {
    Unselected,
    NoLabel,
    Reposted,
    AiGenerated,
    Fictional,
    PersonalOpinion,
    Marketing,
    Unrecognized,
}

@Immutable
data class DraftPost(
    val id: String,
    val mode: DraftMode,
    val targetStatusId: String? = null,
    val targetCommentId: String? = null,
    val text: String = "",
    val updatedAtMs: Long = 0,
    val imageUris: List<String> = emptyList(),
    val alsoRepost: Boolean = false,
    val alsoComment: Boolean = false,
    val visibility: PostVisibility? = PostVisibility.Public,
    val videoUri: String? = null,
    val declaration: ContentDeclaration = ContentDeclaration.Unselected,
    val videoDisplayName: String? = null,
    val repostTargetSummary: String? = null,
    val contentWarning: Boolean = false,
)

@Immutable
data class FeedPreferences(
    val sortOrder: FeedSortOrder = FeedSortOrder.NewestFirst,
    val filterAds: Boolean = true,
)

@Immutable
data class WeiboWriteResult(
    val success: Boolean,
    val id: String? = null,
    val reason: String? = null,
    val sessionChallenge: Boolean = false,
    val status: Status? = null,
    val comment: Comment? = null,
)

enum class CommentOrder(
    internal val flow: String,
) {
    Hot("0"),
    Latest("1"),
}

internal fun buildAuthor(
    id: String,
    fields: Map<String, JsonElement>,
    loopbackOrigin: String?,
): Author =
    Author(
        id,
        fields.text("screen_name") ?: fields.text("name") ?: "微博用户",
        mediaUrl(fields.text("avatar_hd") ?: fields.text("profile_image_url"), loopbackOrigin),
        verified = fields.flag("verified") == true,
        verificationType = fields.text("verified_type")?.toIntOrNull(),
        following = fields.flag("following"),
        followMe = fields.flag("follow_me"),
        verificationTypeExt = fields.text("verified_type_ext")?.toIntOrNull(),
        specialFollow = fields.flag("is_special_attention") ?: fields.flag("special_follow"),
    )

internal fun String?.normalizedCursor(): String? = this?.trim()?.takeIf { it.isNotEmpty() && it != "0" }

internal fun cursor(fields: Map<String, JsonElement>): String? =
    (fields.text("max_id") ?: fields.text("next_cursor")).normalizedCursor()

internal val weiboDate: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH)
