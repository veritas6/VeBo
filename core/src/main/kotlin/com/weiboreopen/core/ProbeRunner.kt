package com.weiboreopen.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import java.net.HttpURLConnection.HTTP_OK

sealed class ProbeState(
    val label: String,
) {
    data object Passed : ProbeState("通过")

    data object Failed : ProbeState("失败")

    data object Challenge : ProbeState("需要重新登录")

    data object Skipped : ProbeState("跳过")
}

data class ProbeResult(
    val endpoint: String,
    val state: ProbeState,
    val status: Int? = null,
    val elapsedMs: Long? = null,
    val detail: String = "",
)

class ReadProbeReport {
    var first = FeedPage(emptyList(), null)
        internal set
    var second = FeedPage(emptyList(), null)
        internal set
    internal var configuredEmojis = emptyMap<String, Emoji>()
    internal var inlineEmojis = emptyMap<String, Emoji>()
    val emojis: Map<String, Emoji> get() = configuredEmojis + inlineEmojis
    var videoPost: Status? = null
        internal set
    var writePost: Status? = null
        internal set
    internal val captures = linkedMapOf<String, JsonElement>()
    val capturedCount: Int get() = captures.size

    fun sanitizedCaptures(): Map<String, String> {
        val sanitizer = FixtureSanitizer(configuredEmojis.keys)
        return captures.mapValues { (name, payload) -> sanitizer.sanitize(payload, name).toString() }
    }
}

class ProbeRunner(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
    private val emit: (ProbeResult) -> Unit,
) {
    private var blocked = false

    suspend fun read(statusId: String? = null): ReadProbeReport {
        val report = ReadProbeReport()
        readTimelines(report)
        readDetails(report, statusId)
        report.inlineEmojis =
            withContext(Dispatchers.Default) {
                report.captures
                    .values
                    .flatMap { payloads.inlineEmojis(it).values }
                    .associateBy(Emoji::shortcode)
            }
        readEmojiConfig(report)
        return report
    }

    private suspend fun readEmojiConfig(report: ReadProbeReport) {
        if (blocked) return
        val result = api.emoji()
        if (result is ApiResult.Success) {
            report.configuredEmojis = withContext(Dispatchers.Default) { payloads.emojis(result.payload) }
        }
        val count = report.configuredEmojis.size
        val verified =
            if (result is ApiResult.Success && count == 0) {
                ApiResult.Failure(result.status, result.elapsedMs, "未解析到表情映射")
            } else {
                result
            }
        record("statuses/config", verified) { "映射 $count 项" }?.let { report.captures["emoji"] = it }
    }

    private suspend fun readTimelines(report: ReadProbeReport) {
        capture(report, "friends-1", "friendstimeline", { api.friends() }) {
            report.first = payloads.feed(it)
            describe(report.first)
        }
        optional(report, report.first.nextCursor, "friends-2", "friendstimeline · 翻页", { api.friends(maxId = it) }) {
            report.second = payloads.feed(it)
            describe(report.second)
        }
        readGroupTimelines(report, includeFriendGroup = true)
    }

    suspend fun readChannel() = readGroupTimelines(ReadProbeReport(), includeFriendGroup = false)

    private suspend fun readGroupTimelines(
        report: ReadProbeReport,
        includeFriendGroup: Boolean,
    ) {
        var groups = emptyList<FeedGroup>()
        capture(report, "groups", "allGroups", api::groups) {
            groups = payloads.groups(it)
            "分组 ${groups.size} 个"
        }
        if (includeFriendGroup) {
            val friend = groups.firstOrNull { it.type == "20" } ?: groups.firstOrNull { it.type in friendGroupTypes }
            readFriendGroup(report, friend)
        }

        if (blocked) return
        val label = "hottimeline · 频道"
        val channels = groups.filter { it.type == CHANNEL_GROUP_TYPE && it.containerId != null }
        val channel = channels.firstOrNull { safeGroupApiPath(it.apiPath) == HOT_TIMELINE } ?: channels.firstOrNull()
        if (channel == null) {
            emit(ProbeResult(label, ProbeState.Skipped, detail = "缺少频道样本"))
        } else {
            capture(report, "group", label, { api.groupTimeline(channel) }) { describe(payloads.feed(it)) }
        }
    }

    private suspend fun readFriendGroup(
        report: ReadProbeReport,
        group: FeedGroup?,
    ) {
        if (blocked) return
        val label = "friendstimeline · 好友分组"
        if (group == null) {
            emit(ProbeResult(label, ProbeState.Skipped, detail = "缺少好友分组样本"))
            return
        }
        val summary: (JsonElement) -> String = { describe(payloads.feed(it)) }
        val result =
            capture(
                report,
                "friend-group",
                label,
                { api.friends(listId = group.id, count = GROUP_PAGE_SIZE) },
                summary,
            )
        val failedStatus = (result as? ApiResult.Failure)?.status
        val hasAlternate = safeGroupApiPath(group.apiPath) == GROUPS_TIMELINE
        if (failedStatus != null && failedStatus != HTTP_OK && hasAlternate) {
            capture(report, "friend-group", "groupstimeline · 好友分组备用", { api.groupTimeline(group) }, summary)
        }
    }

    private suspend fun readDetails(
        report: ReadProbeReport,
        statusId: String?,
    ) {
        val posts = report.first.visiblePosts + report.second.visiblePosts
        val video = posts.firstOrNull { it.videos.size >= 2 } ?: posts.firstOrNull { it.videos.isNotEmpty() }
        val feedSample = video ?: posts.firstOrNull()
        report.writePost = feedSample
        if (statusId == null) report.videoPost = video
        var shown: Status? = null
        optional(report, statusId ?: feedSample?.mblogId, "show", "statuses/show", api::show) {
            shown = payloads.status(it)
            val videos = shown?.videos.orEmpty()
            if (videos.isNotEmpty()) report.videoPost = shown
            if (videos.isEmpty()) "详情没有可播放视频" else "视频 ${videos.size} 段"
        }
        val detail = shown ?: feedSample.takeIf { statusId == null }
        val long = detail?.takeIf { it.details.isLongText } ?: posts.firstOrNull { it.details.isLongText }
        optional(report, long?.mblogId, "longtext", "statuses/longtext", api::longText) {
            "长文 ${payloads.longText(it)?.length ?: 0} 字"
        }
        readComments(report, detail)
    }

    private suspend fun readComments(
        report: ReadProbeReport,
        detail: Status?,
    ) {
        if (blocked) return
        if (detail == null || detail.author.id.isBlank()) {
            emit(ProbeResult("buildComments · 主楼", ProbeState.Skipped, detail = "缺少微博或发博者 ID"))
            emit(ProbeResult("buildComments · 楼中楼", ProbeState.Skipped, detail = "缺少主楼样本"))
            return
        }
        var commentId: String? = null
        capture(report, "comments", "buildComments · 主楼", { api.comments(detail.id, detail.author.id) }) {
            val comments = payloads.comments(it).comments
            commentId = (comments.firstOrNull { comment -> comment.replies.isNotEmpty() } ?: comments.firstOrNull())?.id
            "评论 ${comments.size} 条"
        }
        val request: suspend (String) -> ApiResult = { api.comments(detail.id, detail.author.id, it) }
        optional(report, commentId, "replies", "buildComments · 楼中楼", request) {
            "回复 ${payloads.comments(it).comments.size} 条"
        }
    }

    suspend fun reversibleWrites(post: Status): Boolean =
        withContext(NonCancellable) {
            val before = record("statuses/show · 写前", api.show(post.mblogId))?.let(payloads::status)
            val favorite = exercise(post.id, WriteAction.Favorite, before?.details?.favorited)
            val like = exercise(post.id, WriteAction.Like, before?.details?.liked)
            if (blocked || !(favorite || like)) return@withContext false
            val after = record("statuses/show · 撤回确认", api.show(post.mblogId))?.let(payloads::status)
            val restored =
                after != null &&
                    after.details.favorited == before?.details?.favorited &&
                    after.details.liked == before?.details?.liked
            emit(ProbeResult("撤回核验", if (restored) ProbeState.Passed else ProbeState.Failed))
            restored && favorite && like
        }

    private suspend fun exercise(
        id: String,
        action: WriteAction,
        wasEnabled: Boolean?,
    ): Boolean {
        if (blocked) return false
        return if (wasEnabled != false) {
            val reason = if (wasEnabled == true) "样本已有该操作" else "写前读回未确认原状态"
            emit(ProbeResult(action.addPath, ProbeState.Skipped, detail = reason))
            false
        } else {
            val added = record(action.addPath, api.write(id, action, enabled = true)) != null
            if (blocked) {
                emit(ProbeResult(action.removePath, ProbeState.Skipped, detail = "需要重新验证，撤回状态待确认"))
                false
            } else {
                val removed = record(action.removePath, api.write(id, action, enabled = false)) != null
                added && removed
            }
        }
    }

    private suspend fun optional(
        report: ReadProbeReport,
        argument: String?,
        name: String,
        label: String,
        request: suspend (String) -> ApiResult,
        summary: (JsonElement) -> String,
    ) {
        if (blocked) return
        if (argument == null) {
            emit(ProbeResult(label, ProbeState.Skipped, detail = "缺少样本"))
        } else {
            capture(report, name, label, { request(argument) }, summary)
        }
    }

    private suspend fun capture(
        report: ReadProbeReport,
        name: String,
        label: String,
        request: suspend () -> ApiResult,
        summary: (JsonElement) -> String,
    ): ApiResult? {
        if (blocked) return null
        val result = request()
        record(label, result, summary)?.let { report.captures[name] = it }
        return result
    }

    private fun record(
        label: String,
        result: ApiResult,
        summary: (JsonElement) -> String = { "" },
    ): JsonElement? {
        val probe =
            when (result) {
                is ApiResult.Success ->
                    ProbeResult(
                        label,
                        ProbeState.Passed,
                        result.status,
                        result.elapsedMs,
                        summary(result.payload),
                    )
                is ApiResult.Failure ->
                    ProbeResult(
                        label,
                        ProbeState.Failed,
                        result.status,
                        result.elapsedMs,
                        result.reason,
                    )
                is ApiResult.SessionChallenge -> {
                    blocked = true
                    ProbeResult(label, ProbeState.Challenge, result.status, result.elapsedMs)
                }
            }
        emit(probe)
        return (result as? ApiResult.Success)?.payload
    }

    private fun describe(page: FeedPage): String {
        val posts = page.visiblePosts
        val live =
            posts.sumOf {
                it.media.filterIsInstance<PostMedia.Picture>().count { image ->
                    image.livePhoto != null
                }
            }
        return "${page.posts.size} 条 · 去广告 ${page.filteredCount} · 长文 ${posts.count { it.details.isLongText }} · " +
            "多视频 ${posts.count { it.videos.size > 1 }} · LivePhoto $live"
    }
}
