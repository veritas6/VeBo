package com.weiboreopen.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable
private data class TimelinePayload(
    val statuses: JsonElement? = null,
    val list: JsonElement? = null,
    @SerialName("max_id") val maxId: JsonElement? = null,
    @SerialName("next_cursor") val nextCursor: JsonElement? = null,
) {
    val cursor: String? get() = ((maxId ?: nextCursor) as? JsonPrimitive)?.contentOrNull.normalizedCursor()
}

const val WRITE_RESULT_UNCONFIRMED = "发送结果待确认，草稿已保留"
const val DELETE_RESULT_UNCONFIRMED = "删除结果待确认，请刷新查看"

internal val writeIdKeys = listOf("idstr", "id", "mid")

internal fun Map<String, JsonElement>.createdId(): String? =
    writeIdKeys.firstNotNullOfOrNull { text(it).validCreatedId() }

// Only follow structured results. Children such as comment.user belong to the content.
private fun MutableList<Map<String, JsonElement>>.addReceiptNode(node: Map<String, JsonElement>) {
    var current: Map<String, JsonElement>? = node
    while (current != null) {
        add(current)
        current = current["result"] as? JsonObject
    }
}

internal fun writeReceiptNodes(
    payload: JsonElement,
    includePictures: Boolean = false,
    includeGroup: Boolean = false,
): List<Map<String, JsonElement>> =
    buildList {
        val envelope = payload.fields
        val data = payload.content.fields
        val businessKeys = listOfNotNull("status", "mblog", "comment", "group".takeIf { includeGroup })
        for (root in listOfNotNull(envelope, data.takeUnless { it === envelope })) {
            addReceiptNode(root)
            for (key in businessKeys) {
                (root[key] as? JsonObject)?.let(this::addReceiptNode)
            }
            if (includePictures) addPictureReceipts(root["pics"])
        }
    }

private fun MutableList<Map<String, JsonElement>>.addPictureReceipts(pictures: JsonElement?) {
    val entries =
        when (pictures) {
            is JsonObject -> {
                addReceiptNode(pictures)
                pictures.values
            }
            is JsonArray -> pictures
            else -> return
        }
    entries.filterIsInstance<JsonObject>().forEach(this::addReceiptNode)
}

private fun Map<String, JsonElement>.hasExplicitWriteError(): Boolean =
    when (val error = get("error")) {
        null, JsonNull -> false
        is JsonObject -> error.isNotEmpty()
        is JsonArray -> error.isNotEmpty()
        is JsonPrimitive -> {
            val value = error.content.trim()
            value.isNotEmpty() && !value.equals("false", ignoreCase = true) && value.toBigDecimalOrNull()?.signum() != 0
        }
    }

internal fun Map<String, JsonElement>.rejectsWrite(strictResultFlag: Boolean = false): Boolean {
    val checkResult = strictResultFlag || get("result") !is JsonObject
    return hasWriteErrorCode() ||
        hasExplicitWriteError() ||
        listOf("ok", "success").any { it in this && flag(it) != true } ||
        (checkResult && "result" in this && flag("result") != true)
}

internal fun List<Map<String, JsonElement>>.acknowledgesWrite(): Boolean =
    any { it.flag("ok") == true || it.flag("success") == true }

internal fun List<Map<String, JsonElement>>.writeFailureReason(): String? =
    firstNotNullOfOrNull { node ->
        val error = node["error"].fields
        error.text("msg") ?: error.text("message") ?: node.text("error")?.takeIf { node.hasExplicitWriteError() }
    } ?: firstNotNullOfOrNull { it.text("msg") ?: it.text("message") }

internal fun String?.validCreatedId(): String? =
    this?.takeIf { value -> value.isNotEmpty() && value.all { it in '0'..'9' } && value.any { it != '0' } }

internal fun WeiboPayloads.profileFirstPage(payload: JsonElement): FeedPage {
    val page = parseFeed(payload, ::profileStatus)
    val (pins, ordinary) = page.posts.partition { it.details.isPinned }
    return page.copy(posts = (pins + ordinary).distinctBy { it.id })
}

private fun WeiboPayloads.profileStatus(value: JsonElement): Status? {
    val post = feedStatus(value) ?: return null
    val fields = value.fields
    val wrapped = fields["mblog"] as? JsonObject ?: fields["status"] as? JsonObject
    return if (fields.hasPin() || wrapped?.hasPin() == true) post.pinned() else post
}

private fun Status.pinned(): Status {
    // Only the ambiguous type is superseded. Keep all independent promotion signals.
    val ads = details.ads
    val signals = if (ads.type == 2) ads.copy(type = null) else ads
    return copy(details = details.copy(isPinned = true, ads = signals))
}

private fun Status.withWrapperAdSignals(wrapper: Map<String, JsonElement>): Status {
    val cur = details.ads
    val merged =
        cur.copy(
            promotion = cur.promotion || wrapper["promotion"].fields.isNotEmpty() || wrapper.flag("promotion") == true,
            type = cur.type ?: wrapper.text("mblogtype")?.toIntOrNull(),
            state = cur.state ?: wrapper.text("ad_state")?.toIntOrNull(),
            title = cur.title ?: (wrapper["title"].fields.text("text") ?: wrapper.text("title")),
            paid = cur.paid || wrapper.flag("is_paid") == true,
            marked = cur.marked || wrapper.flag("ad_marked") == true,
        )
    return if (merged == cur) this else copy(details = details.copy(ads = merged))
}

private fun Map<String, JsonElement>.hasPin(): Boolean =
    flag("isTop") == true ||
        flag("is_top") == true ||
        (get("title").fields.text("text") ?: text("title"))?.trim() == "置顶"

private fun parseFeed(
    payload: JsonElement,
    decode: (JsonElement) -> Status?,
): FeedPage {
    val data = payload.content
    val wire = (data as? JsonObject)?.let { WeiboJson.decodeFromJsonElement<TimelinePayload>(it) }
    val posts = (wire?.statuses ?: wire?.list ?: data).rows.mapNotNull(decode)
    return FeedPage(posts, wire?.cursor ?: cursor(payload.fields), nextPage(data.fields))
}

class WeiboPayloads(
    internal val loopbackOrigin: String? = null,
) {
    internal val postMedia = PostMediaPayloads(loopbackOrigin)

    fun feed(payload: JsonElement): FeedPage = parseFeed(payload, ::feedStatus)

    internal fun feedStatus(value: JsonElement): Status? {
        val fields = value.fields
        val wrapped = (fields["mblog"] as? JsonObject) ?: (fields["status"] as? JsonObject)
        val post = status(wrapped ?: value, repostAllowed = true) ?: return null
        return if (wrapped != null) post.withWrapperAdSignals(fields) else post
    }

    fun status(payload: JsonElement): Status? = feedStatus(payload.content ?: payload)

    private fun original(
        value: JsonElement?,
        inheritedUrlStruct: List<JsonElement> = emptyList(),
    ): Status? {
        if (value == null || value is JsonNull) return null
        return status(value, repostAllowed = false, inheritedUrlStruct = inheritedUrlStruct)
            ?: status(JsonObject(mapOf("deleted" to JsonPrimitive(true))), repostAllowed = false)
    }

    private fun status(
        value: JsonElement?,
        repostAllowed: Boolean,
        inheritedUrlStruct: List<JsonElement> = emptyList(),
    ): Status? {
        val fields = value.fields
        val deleted = fields.text("deleted")?.toIntOrNull()?.let { it > 0 } == true || fields.flag("deleted") == true
        val id =
            fields.text("idstr") ?: fields.text("id") ?: fields.text("mid") ?: "deleted".takeIf { deleted }
                ?: return null
        val text = fields.text("text_raw") ?: fields.text("text").orEmpty()
        val htmlText = fields.text("text")
        val anchors = parseHtmlAnchors(htmlText)
        val ownUrlStruct = (fields["url_struct"] ?: fields["urlStruct"]).rows
        val repost = if (repostAllowed) original(fields["retweeted_status"], ownUrlStruct) else null
        val effectiveUrlStruct = mergeUrlStruct(ownUrlStruct, inheritedUrlStruct, text, htmlText, anchors)
        val excluded = repostOnlyShortUrls(ownUrlStruct, text, htmlText, anchors, repost)
        val hints = htmlMediaHints(fields, loopbackOrigin, anchors)
        val media = postMedia.media(fields, null, effectiveUrlStruct, excluded, hints)
        val allCards =
            (cards(effectiveUrlStruct) + hints.videoCards)
                .distinctBy { it.shortUrl ?: it.url }
        val mediaItems = media.items.map(ParsedMedium::media)
        val article = fields.articlePreview(loopbackOrigin, effectiveUrlStruct)
        val linkPreview =
            statusLinkPreview(fields, article, media, excluded, mediaItems, effectiveUrlStruct)
        return Status(
            id = id,
            article = article,
            linkPreview = linkPreview,
            mblogId = fields.text("mblogid") ?: fields.text("bid") ?: id,
            author = parseAuthor(fields["user"], loopbackOrigin),
            text = text,
            createdAt = parseCreatedAt(fields.text("created_at")),
            details = details(fields),
            media = mediaItems,
            pictureLinks = media.links,
            repost = repost,
            repostsCount = fields.count("reposts_count"),
            commentsCount = fields.count("comments_count"),
            attitudesCount = fields.count("attitudes_count"),
            regionName = fields.text("region_name"),
            sourceLabel = sourceLabel(fields),
            editCount = fields.count("edit_count"),
            urlCards = allCards,
            mediaMeta = media.items.map(ParsedMedium::meta),
            isDeleted = deleted,
            textIsRaw = fields.text("text_raw") != null,
        ).withOwnedMedia()
    }

    private fun statusLinkPreview(
        fields: Map<String, JsonElement>,
        article: ArticlePreview?,
        media: ParsedAttachments,
        excluded: Set<String>,
        mediaItems: List<PostMedia>,
        urlStructEntries: List<JsonElement>,
    ): LinkPreview? =
        if (article == null) {
            fields.linkPreview(
                origin = loopbackOrigin,
                excludedShortCodes = (media.links.keys + excluded).shortCodes(),
                hasVideo = mediaItems.any { it is PostMedia.Video },
                urlStructEntries = urlStructEntries,
            )
        } else {
            null
        }

    private fun sourceLabel(fields: Map<String, JsonElement>): String? =
        fields
            .text("source")
            ?.let(RichText::plainText)
            ?.trim()
            ?.takeIf(String::isNotEmpty)

    private fun repostOnlyShortUrls(
        ownUrlStruct: List<JsonElement>,
        text: String,
        htmlText: String?,
        anchors: List<ParsedHtmlAnchor>,
        repost: Status?,
    ): Set<String> {
        val quoted = repost?.takeUnless { it.isDeleted }
        return if (quoted == null || ownUrlStruct.isEmpty()) {
            emptySet()
        } else {
            val ownShortUrls = extractShortUrls(text, htmlText, anchors)
            val quotedShortUrls = extractShortUrls(quoted.text, null, null)
            ownUrlStruct
                .mapNotNull { it.fields.text("short_url")?.mediaShortUrl() }
                .filter { shortKey -> shortKey !in ownShortUrls && shortKey in quotedShortUrls }
                .toSet()
        }
    }

    private fun mergeUrlStruct(
        own: List<JsonElement>,
        inherited: List<JsonElement>,
        primaryText: String,
        htmlText: String?,
        anchors: List<ParsedHtmlAnchor>,
    ): List<JsonElement> {
        if (inherited.isEmpty()) return own
        val existingShorts = own.mapNotNull { it.fields.text("short_url")?.mediaShortUrl() }.toSet()
        val textShorts = extractShortUrls(primaryText, htmlText, anchors)
        val extra =
            inherited.filter { entry ->
                val shortKey = entry.fields.text("short_url")?.mediaShortUrl() ?: return@filter false
                shortKey !in existingShorts && shortKey in textShorts
            }
        return if (extra.isEmpty()) own else own + extra
    }

    private fun details(fields: Map<String, JsonElement>): PostDetails {
        val promotion = fields["promotion"]
        val title = fields["title"].fields.text("text") ?: fields.text("title")
        return PostDetails(
            fields.flag("isLongText") == true || fields.flag("truncated") == true,
            AdSignals(
                promotion.fields.isNotEmpty() || fields.flag("promotion") == true,
                fields.text("mblogtype")?.toIntOrNull(),
                fields.text("ad_state")?.toIntOrNull(),
                title,
                fields.flag("is_paid") == true,
                fields.flag("ad_marked") == true,
            ),
            fields.flag("favorited") ?: fields.flag("is_favorited"),
            fields.flag("liked") ?: fields.flag("attitudes_status") ?: fields.flag("like_status"),
        )
    }

    fun groups(payload: JsonElement): List<FeedGroup> = groupsOrNull(payload, loopbackOrigin != null).orEmpty()

    fun longText(payload: JsonElement): String? =
        payload.content.fields.let { it.text("longTextContent") ?: it.text("text_raw") ?: it.text("text") }

    fun expandLongText(
        post: Status,
        payload: JsonElement,
    ): Status {
        val fields = payload.content.fields
        val hints = htmlMediaHints(fields, loopbackOrigin)
        val media = postMedia.media(fields, post, precomputedHints = hints)
        val cards = cards(fields["url_struct"] ?: fields["urlStruct"]) + hints.videoCards
        val expanded = longText(payload)
        val expandedIsRaw = fields.text("longTextContent") == null && fields.text("text_raw") != null
        val mediaItems = media.items.map(ParsedMedium::media)
        val mergedArticle = fields.articlePreview(loopbackOrigin).mergeArticle(post.article)
        val mergedLinkPreview =
            if (mergedArticle == null) {
                fields
                    .linkPreview(
                        origin = loopbackOrigin,
                        excludedShortCodes = media.links.keys.shortCodes(),
                        hasVideo = mediaItems.any { it is PostMedia.Video },
                    ).mergeLinkPreview(post.linkPreview)
            } else {
                null
            }
        return post
            .copy(
                details = post.details.copy(isLongTextExpanded = expanded != null),
                text = expanded ?: post.text,
                textIsRaw = if (expanded == null) post.textIsRaw else expandedIsRaw,
                media = mediaItems,
                mediaMeta = media.items.map(ParsedMedium::meta),
                pictureLinks = media.links,
                urlCards = (cards + post.urlCards).distinctBy { it.shortUrl ?: it.url },
                article = mergedArticle,
                linkPreview = mergedLinkPreview,
                repost = original(fields["retweeted_status"])?.withPreviousArticle(post.repost) ?: post.repost,
            ).withLinkedPictures(post)
            .withOwnedMedia()
    }

    private fun cards(value: JsonElement?): List<UrlCard> = cards(value.rows)

    private fun cards(entries: List<JsonElement>): List<UrlCard> =
        entries.mapNotNull { urlCard(it.fields, loopbackOrigin) }

    fun writeResult(
        result: ApiResult,
        upload: Boolean = false,
    ): WeiboWriteResult =
        when (result) {
            is ApiResult.Success -> writeSuccess(result.payload, upload)
            is ApiResult.Failure -> WeiboWriteResult(false, reason = result.reason)
            is ApiResult.SessionChallenge -> WeiboWriteResult(false, reason = "需要重新登录", sessionChallenge = true)
        }

    private fun writeSuccess(
        payload: JsonElement,
        upload: Boolean,
    ): WeiboWriteResult {
        val checkedNodes = writeReceiptNodes(payload, includePictures = upload)
        if (checkedNodes.any { it.rejectsWrite() }) {
            return WeiboWriteResult(false, reason = checkedNodes.writeFailureReason() ?: WRITE_RESULT_UNCONFIRMED)
        }
        return if (upload) {
            writeId(payload.content.fields)?.let { WeiboWriteResult(true, it) }
                ?: WeiboWriteResult(false, reason = WRITE_RESULT_UNCONFIRMED)
        } else {
            createdWriteResult(payload)
        }
    }

    private fun createdWriteResult(payload: JsonElement): WeiboWriteResult {
        val envelope = payload.fields
        val data = payload.content.fields
        val status = (data["status"] ?: data["mblog"] ?: payload.content.takeIf { "mblogid" in data })?.let(::status)
        val comment =
            (data["comment"] ?: payload.content.takeIf { "rootid" in data || "floor_number" in data })?.let {
                parseComment(it, loopbackOrigin, postMedia)
            }
        val id = data.createdId() ?: envelope.createdId() ?: status?.id.validCreatedId() ?: comment?.id.validCreatedId()
        val acknowledged = listOf(envelope, data).acknowledgesWrite()
        return if (acknowledged || id != null) {
            WeiboWriteResult(true, id, status = status, comment = comment)
        } else {
            WeiboWriteResult(false, reason = WRITE_RESULT_UNCONFIRMED)
        }
    }

    fun comments(payload: JsonElement): CommentPage =
        parseCommentPage(payload, loopbackOrigin, postMedia, CommentMediaContext())

    fun emojis(payload: JsonElement): Map<String, Emoji> {
        val data = payload.content
        return emojiTree(data.fields["emoticon"] ?: data).associateBy(Emoji::shortcode)
    }

    fun inlineEmojis(payload: JsonElement): Map<String, Emoji> {
        val out = LinkedHashMap<String, Emoji>()
        collectInlineEmojis(payload.content, loopbackOrigin, out)
        return out
    }

    private fun emojiTree(
        value: JsonElement?,
        alias: String? = null,
    ): List<Emoji> {
        val fields = value.fields
        val phrase = fields.text("phrase") ?: fields.text("value") ?: fields.text("code") ?: alias
        val source = fields.text("url") ?: fields.text("icon") ?: (value as? JsonPrimitive)?.contentOrNull
        val url = mediaUrl(source, loopbackOrigin)
        return when {
            phrase != null && url != null -> listOf(Emoji(if (phrase.startsWith('[')) phrase else "[$phrase]", url))
            value is JsonObject -> fields.flatMap { (key, item) -> emojiTree(item, key.takeIf { it.startsWith('[') }) }
            else -> value.rows.flatMap { emojiTree(it) }
        }
    }
}

fun WeiboPayloads.replies(
    payload: JsonElement,
    rootPictureUrls: List<String> = emptyList(),
): CommentPage {
    val data = payload.content
    val embeddedRoot =
        postMedia.directReferencePictures(payload.fields["rootComment"].fields) +
            postMedia.directReferencePictures(data.fields["rootComment"].fields)
    val knownRoot = rootPictureUrls.map { PostMedia.Picture(it, null, null) }
    return parseCommentPage(
        payload,
        loopbackOrigin,
        postMedia,
        CommentMediaContext(isReply = true, parentPictures = knownRoot + embeddedRoot),
    )
}

private fun parseCommentPage(
    payload: JsonElement,
    loopbackOrigin: String?,
    postMedia: PostMediaPayloads,
    context: CommentMediaContext,
): CommentPage {
    val data = payload.content
    val items = data.fields["comments"] ?: data.fields["list"] ?: data
    return CommentPage(
        items.rows.mapNotNull { parseComment(it, loopbackOrigin, postMedia, context) },
        cursor(payload.fields) ?: cursor(data.fields),
    )
}

private fun parseComment(
    value: JsonElement,
    loopbackOrigin: String?,
    postMedia: PostMediaPayloads,
    context: CommentMediaContext = CommentMediaContext(),
): Comment? {
    val fields = value.fields
    val id = fields.text("idstr") ?: fields.text("id") ?: return null
    val body = postMedia.commentBody(fields, context)
    val childContext =
        CommentMediaContext(
            isReply = true,
            parentPictures = context.parentPictures + body.pictures.map { PostMedia.Picture(it, null, null) },
        )
    val replies = fields["comments"].rows.mapNotNull { parseComment(it, loopbackOrigin, postMedia, childContext) }
    val replyUser = fields["reply_comment"].fields["user"].fields
    return Comment(
        id = id,
        author = parseAuthor(fields["user"], loopbackOrigin),
        text = body.text,
        replies = replies,
        createdAt = parseCreatedAt(fields.text("created_at")),
        likesCount = fields.count("like_counts", "like_count"),
        liked = fields.flag("liked") == true || fields.flag("like_status") == true,
        floorNumber = fields.text("floor_number")?.toIntOrNull()?.takeIf { it > 0 },
        regionName = fields.text("region_name"),
        picUrl = body.pictures.firstOrNull(),
        totalReplies = maxOf(replies.size, fields.count("total_number", "total_replies")),
        isLikedByAuthor =
            fields.flag("isLikedByMblogAuthor") == true || fields.flag("is_liked_by_mblog_author") == true,
        replyToAuthor = replyUser.text("screen_name") ?: replyUser.text("name"),
        textIsRaw = fields.text("text_raw") != null,
        pictureUrls = body.pictures,
    )
}

private fun parseAuthor(
    value: JsonElement?,
    loopbackOrigin: String?,
): Author {
    val fields = value.fields
    return buildAuthor(fields.text("idstr") ?: fields.text("id").orEmpty(), fields, loopbackOrigin)
}

fun WeiboPayloads.likedPage(payload: JsonElement): FeedPage? {
    val data = payload.content.fields
    val items = (data["list"] as? JsonArray) ?: (data["statuses"] as? JsonArray)
    val posts = items?.mapComplete { feedStatus(it)?.takeIf { post -> post.id.isNotBlank() } } ?: return null
    val pagination = payload.fields + data
    return if (pagination.flag("has_more") == false) {
        FeedPage(posts, null)
    } else {
        val nextCursor = (pagination.text("next_cursor") ?: pagination.text("max_id")).normalizedCursor()
        FeedPage(posts, nextCursor, nextPage(pagination))
    }
}

internal fun groupsOrNull(
    payload: JsonElement,
    fixture: Boolean = false,
): List<FeedGroup>? {
    val data = payload.content
    val rows = (data as? JsonArray) ?: (data.fields["groups"] as? JsonArray) ?: return null
    val (friends, legacy) = groupTree(rows).partition { validGroupId(it.fields.text("gid")) }
    val preferred = friends.mapNotNull { group(it.fields, "gid", fixture, it.section) }
    val fallback = legacy.mapNotNull { group(it.fields, "list_id", fixture, it.section) }
    return (preferred + fallback).distinctBy(FeedGroup::id)
}

private data class GroupNode(
    val fields: Map<String, JsonElement>,
    val section: String?,
)

private fun groupTree(
    value: JsonElement?,
    section: String? = null,
): Sequence<GroupNode> =
    when (value) {
        is JsonObject -> {
            val nestedSection =
                if (value["group"] != null || value["groups"] != null) {
                    value.text("title") ?: section
                } else {
                    section
                }
            sequenceOf(GroupNode(value, section)) +
                groupTree(value["group"], nestedSection) +
                groupTree(value["groups"], nestedSection)
        }
        else -> value.rows.asSequence().flatMap { groupTree(it, section) }
    }

private const val GROUP_PREFIX_LENGTH = 5
private val systemGroupPrefixes = setOf("10001", "10002", "10009", "11000", "11001", "11002")

private fun isCustomGroup(
    id: String,
    type: String?,
    section: String?,
): Boolean =
    when {
        section == "默认分组" || id.take(GROUP_PREFIX_LENGTH) in systemGroupPrefixes -> false
        section == "我的分组" || section == "自定义分组" -> true
        else -> type == "20"
    }

private fun group(
    fields: Map<String, JsonElement>,
    idKey: String,
    fixture: Boolean,
    section: String?,
): FeedGroup? {
    val id = fields.text(idKey)?.takeIf(::validGroupId)
    val name = fields.text("title") ?: fields.text("name")
    val type = fields.text("type")
    return if (id != null && name != null) {
        FeedGroup(
            id,
            name,
            type,
            fields.text("apipath") ?: fields.text("api_path"),
            (fields.text("containerid") ?: fields.text("container_id"))?.takeUnless(String::isBlank),
            canRename = if (fixture) fields.flag("fixture_can_rename") else null,
            canDelete = if (fixture) fields.flag("fixture_can_delete") else null,
            isCustom = isCustomGroup(id, type, section),
        )
    } else {
        null
    }
}

private fun validGroupId(id: String?): Boolean = (id?.toLongOrNull() ?: 0) > 0
