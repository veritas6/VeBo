package com.weiboreopen.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ParsedMedium(
    val media: PostMedia,
    val meta: MediaMeta,
)

internal data class ParsedAttachments(
    val items: List<ParsedMedium>,
    val links: Map<String, List<String>>,
)

private val ParsedMedium.imageUrl: String? get() = (media as? PostMedia.Picture)?.url

private val pictureTypes = setOf("pic", "image", "livephoto", "live_photo", "dynamic", "gif")
private val livePictureTypes = setOf("livephoto", "live_photo", "dynamic")
private val imageSizes = listOf("largest", "mw2000", "large", "original", "bmiddle", "thumbnail")
internal val namedPlaybackHeights =
    mapOf(
        "mp4_1080p_mp4" to 1080,
        "hevc_mp4_1080p" to 1080,
        "mp4_720p_mp4" to 720,
        "mp4_hd_url" to 720,
        "hevc_mp4_hd" to 720,
        "h265_mp4_hd" to 720,
        "stream_url_hd" to 720,
        "mp4_sd_url" to 480,
        "stream_url" to 480,
        "hls_url" to null,
    )
private val scrubberLabel = Regex("scrubber(?:[_-].+)?", RegexOption.IGNORE_CASE)
private val qualityHeight = Regex("[0-9]+(?=p|$)", RegexOption.IGNORE_CASE)

internal class PostMediaPayloads(
    private val loopbackOrigin: String?,
) {
    fun media(
        fields: Map<String, JsonElement>,
        previous: Status? = null,
        urlStructEntries: List<JsonElement> = (fields["url_struct"] ?: fields["urlStruct"]).rows,
        excludedShortUrls: Set<String> = emptySet(),
    ): ParsedAttachments {
        val mixed = fields["mix_media_info"].fields["items"].rows.mapNotNull(::mixedItem)
        val base = mixed.ifEmpty { pictures(fields) + listOfNotNull(video(fields["page_info"].fields)) }
        val items =
            base.ifEmpty {
                previous
                    ?.media
                    ?.mapIndexed { index, item ->
                        ParsedMedium(item, previous.mediaMeta.getOrNull(index) ?: MediaMeta())
                    }.orEmpty()
            }
        return attachments(fields, items, urlStructEntries, excludedShortUrls)
    }

    fun commentBody(fields: Map<String, JsonElement>): CommentBody {
        val result = attachments(fields, pictures(fields))
        val raw = fields.text("text_raw")
        val text = raw ?: fields.text("text").orEmpty()
        val urls = result.items.mapNotNull { it.imageUrl }
        return CommentBody(text.withoutMediaLinks(result.links.keys, raw == null), urls)
    }

    private fun attachments(
        fields: Map<String, JsonElement>,
        base: List<ParsedMedium>,
        urlStructEntries: List<JsonElement> = (fields["url_struct"] ?: fields["urlStruct"]).rows,
        excludedShortUrls: Set<String> = emptySet(),
    ): ParsedAttachments {
        val items = base.toMutableList()
        val links = mutableMapOf<String, List<String>>()
        addUrlStructAttachments(fields, urlStructEntries, excludedShortUrls, items, links)
        addHtmlAttachments(fields, excludedShortUrls, items, links)
        return ParsedAttachments(items, links)
    }

    private fun addUrlStructAttachments(
        fields: Map<String, JsonElement>,
        urlStructEntries: List<JsonElement>,
        excludedShortUrls: Set<String>,
        items: MutableList<ParsedMedium>,
        links: MutableMap<String, List<String>>,
    ) {
        val parentInfos = fields["pic_infos"].fields
        urlStructEntries
            .map { it.fields }
            .filterNot { it.text("short_url")?.substringAfter("//") in excludedShortUrls }
            .forEach { link ->
                val images = linkPictures(link, parentInfos)
                if (images.isNotEmpty()) {
                    val urls = images.mapNotNull { appendMedium(items, it) }
                    link.text("short_url")?.let { links[it.substringAfter("//")] = urls }
                }
            }
    }

    private fun addHtmlAttachments(
        fields: Map<String, JsonElement>,
        excludedShortUrls: Set<String>,
        items: MutableList<ParsedMedium>,
        links: MutableMap<String, List<String>>,
    ) {
        htmlMediaHints(fields, loopbackOrigin)
            .pictureLinks
            .filter { (shortKey, _) -> shortKey !in links && shortKey !in excludedShortUrls }
            .forEach { (shortKey, imageUrl) ->
                val image = attachmentPicture(JsonPrimitive(imageUrl))
                val resolved = image?.let { appendMedium(items, it) }
                if (resolved != null) links[shortKey] = listOf(resolved)
            }
    }

    private fun appendMedium(
        items: MutableList<ParsedMedium>,
        candidate: ParsedMedium,
    ): String? {
        val existing = items.firstOrNull { it.media.sameMedium(candidate.media) }
        return (existing ?: candidate.also { items.add(it) }).imageUrl
    }

    private fun linkPictures(
        link: Map<String, JsonElement>,
        parent: Map<String, JsonElement>,
    ): List<ParsedMedium> =
        pictures(link, parent).ifEmpty {
            listOf("long_url", "h5_target_url", "ori_url", "url")
                .firstNotNullOfOrNull { pictureUrlFromLink(link.text(it), loopbackOrigin) }
                ?.let { listOfNotNull(attachmentPicture(JsonPrimitive(it))) }
                .orEmpty()
        }

    private fun pictures(
        fields: Map<String, JsonElement>,
        parent: Map<String, JsonElement> = emptyMap(),
    ): List<ParsedMedium> {
        val info = fields["pic_infos"].fields
        val ids =
            fields["pic_ids"].rows.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } +
                fields["pic_id"].rows.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } +
                listOfNotNull(fields.text("pic_id"), fields.text("pid"))
        val ordered =
            (ids + info.keys).distinct().mapNotNull { id ->
                val value = info[id] ?: parent[id]
                val source = value ?: pictureCdnUrl(id)?.let(::JsonPrimitive)
                source?.let(::attachmentPicture)
            }
        return ordered
            .ifEmpty { fields["pics"].rows.mapNotNull(::attachmentPicture) }
            .ifEmpty {
                listOfNotNull(fields["pic_url"], fields["pic"], fields["pic_info"]).mapNotNull(::attachmentPicture)
            }.distinctBy { it.imageUrl }
    }

    private fun attachmentPicture(value: JsonElement): ParsedMedium? =
        picture(if (value is JsonPrimitive) mapOf("url" to value) else value.fields)

    private fun mixedItem(item: JsonElement): ParsedMedium? {
        val fields = item.fields
        val data = fields["data"].fields.ifEmpty { fields }
        return if (fields.text("type") in pictureTypes) picture(fields + data) else video(fields + data)
    }

    private fun picture(fields: Map<String, JsonElement>): ParsedMedium? {
        val variant =
            imageSizes.map { fields[it].fields }.firstOrNull {
                mediaUrl(it.text("url"), loopbackOrigin) !=
                    null
            }
        val image = mediaUrl((variant ?: fields).text("url"), loopbackOrigin) ?: return null
        val live = fields["livephoto"].fields
        val sources = listOf(live.text("video_url"), live.text("url"), fields.text("video"), fields.text("livephoto"))
        val liveSource =
            sources.firstNotNullOfOrNull(::livePhotoUrl)
                ?: if (fields.text("type") in livePictureTypes) {
                    livePhotoUrl(fields.text("video_8k"))
                } else {
                    null
                }
        val focus = fields["focus_point"].fields
        val small =
            listOf("bmiddle", "thumbnail", "large").firstNotNullOfOrNull { key ->
                mediaUrl(fields[key].fields.text("url"), loopbackOrigin)
            }
        return ParsedMedium(
            PostMedia.Picture(image, liveSource, pictureFocus(focus), small),
            MediaMeta(
                cutType = (variant?.text("cut_type") ?: fields.text("cut_type"))?.toIntOrNull(),
                isLongPic =
                    fields.flag("is_long_pic") == true ||
                        fields.flag("isLongPic") == true ||
                        fields.text("type") == "longpic",
                isGif =
                    fields.flag("is_gif") == true ||
                        fields.text("type") == "gif" ||
                        image.substringBefore('?').endsWith(".gif", true),
                width = variant.positiveDimension("width") ?: fields.positiveDimension("width"),
                height = variant.positiveDimension("height") ?: fields.positiveDimension("height"),
            ),
        )
    }

    private fun livePhotoUrl(raw: String?): String? {
        val normalized = mediaUrl(raw, loopbackOrigin) ?: return null
        val wrapper = normalized.toHttpUrlOrNull()
        return if (wrapper?.isLivePhotoWrapper() == true) {
            parseLivePhotoWrapper(normalized)?.requestUrl
        } else {
            normalized
        }
    }

    private fun pictureFocus(focus: Map<String, JsonElement>): PictureFocus? =
        if (focus.isEmpty()) {
            null
        } else {
            PictureFocus(
                x = (focus.text("x") ?: focus.text("left"))?.toFloatOrNull(),
                y = (focus.text("y") ?: focus.text("top"))?.toFloatOrNull(),
                width = focus.text("width")?.toFloatOrNull(),
                height = focus.text("height")?.toFloatOrNull(),
            )
        }

    private fun video(fields: Map<String, JsonElement>): ParsedMedium? =
        if (fields.isArticlePage()) null else parseVideo(fields)

    private fun parseVideo(fields: Map<String, JsonElement>): ParsedMedium? {
        val info = fields["media_info"].fields.ifEmpty { fields }
        val explicitVideo = fields.text("object_type") == "video" || fields.text("type") == "video"
        val (previews, streams) =
            (info["playback_list"] ?: fields["playback_list"]).rows.map { it.fields }.partition(::isScrubber)
        val previewUrls = previews.flatMap { playback(it["play_info"].fields.ifEmpty { it }) }.map { it.url }.toSet()
        val fallback = playback(if (explicitVideo || info !== fields) info else info - "url")
        val variants = (streams.flatMap(::platformPlayback) + fallback).filterNot { it.url in previewUrls }
        if (variants.isEmpty()) return null
        val cover =
            fields.text("page_pic") ?: fields["page_pic"].fields.text("url")
                ?: info.text("poster") ?: fields.text("url")
        val sorted = variants.distinctBy(Playback::url).sortedByDescending(::resolution)
        return ParsedMedium(
            PostMedia.Video(
                mediaUrl(cover, loopbackOrigin),
                sorted,
                videoObjectId(fields, info),
                listOf(fields.text("short_url"), info.text("short_url"), fields.text("page_url"))
                    .firstNotNullOfOrNull { it?.mediaShortUrl() },
            ),
            MediaMeta(
                isGif = info.text("type") == "gif" || info.flag("is_gif") == true,
                durationSeconds =
                    info
                        .text("duration")
                        ?.toDoubleOrNull()
                        ?.takeIf { it.isFinite() && it >= 0 }
                        ?.toInt(),
            ),
        )
    }

    private fun videoObjectId(
        fields: Map<String, JsonElement>,
        info: Map<String, JsonElement>,
    ): String? =
        listOf(
            info.text("object_id"),
            info.text("fid"),
            fields.text("object_id"),
            fields.text("page_id"),
            fields.text("id"),
        ).firstOrNull { !it.isNullOrBlank() }
            ?.normalizedVideoId()
            ?.takeIf(String::isNotBlank)

    private fun isScrubber(item: Map<String, JsonElement>): Boolean {
        val info = item["play_info"].fields
        return sequenceOf(item, info, item["meta"].fields, info["meta"].fields).any { fields ->
            sequenceOf("quality", "quality_label", "label", "quality_desc", "type").any { key ->
                fields.text(key)?.trim()?.matches(scrubberLabel) == true
            }
        }
    }

    private fun platformPlayback(item: Map<String, JsonElement>): List<Playback> {
        val info = item["play_info"].fields.ifEmpty { item }
        val meta = item["meta"].fields + info["meta"].fields
        val fields = item + info + meta
        val hidden =
            fields.flag("is_hidden") == true || fields.flag("hidden") == true || fields.flag("is_show") == false
        val audio = fields.flag("is_audio") == true || fields.text("type") == "audio"
        if (hidden || audio || info.text("mime")?.startsWith("audio/") == true) {
            return emptyList()
        }
        val label =
            sequenceOf(meta, info, item)
                .flatMap { data -> sequenceOf("quality_label", "label", "quality_desc").map { data.text(it) } }
                .firstOrNull { !it.isNullOrBlank() }
                ?.trim()
        val name = label ?: meta.text("quality")?.takeIf { value -> value.any(Char::isLetter) }
        return playback(info).map { it.copy(platformLabel = name, quality = name ?: it.quality) }
    }

    private fun playback(fields: Map<String, JsonElement>): List<Playback> {
        val label = fields.text("quality_label") ?: fields.text("label") ?: fields.text("quality")
        val inline =
            mediaUrl(fields.text("url"), loopbackOrigin)?.let {
                Playback(it, label, fields.text("width")?.toIntOrNull(), fields.text("height")?.toIntOrNull())
            }
        val named =
            namedPlaybackHeights.mapNotNull { (key, height) ->
                mediaUrl(fields.text(key), loopbackOrigin)?.let { Playback(it, height?.let { "${it}p" }, null, null) }
            }
        return listOfNotNull(inline) + named
    }

    private fun resolution(playback: Playback): Int =
        playback.quality?.let { qualityHeight.find(it)?.value?.toIntOrNull() } ?: playback.height ?: 0
}

private fun Map<String, JsonElement>?.positiveDimension(key: String): Int? =
    this?.text(key)?.toIntOrNull()?.takeIf { it > 0 }
