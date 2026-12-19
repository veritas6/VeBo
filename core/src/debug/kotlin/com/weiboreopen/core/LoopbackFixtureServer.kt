package com.weiboreopen.core

import android.content.res.AssetManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.EventListener
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class LoopbackFixtureServer internal constructor(
    port: Int = 0,
    private val onFeedRequest: ((Boolean) -> Unit)? = null,
    private val onDiagnostic: (String) -> Unit = {},
    private val loadAsset: (String) -> ByteArray,
) : AutoCloseable {
    constructor(assets: AssetManager, port: Int = 0, onFeedRequest: ((Boolean) -> Unit)? = null) :
        this(
            port,
            onFeedRequest,
            { android.util.Log.d("WeiboFixture", it) },
            { path -> assets.open("sanitized/$path").use { it.readBytes() } },
        )

    private val server = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val origin = "http://127.0.0.1:${server.localPort}"
    private val session = LoopbackFixtureSession(loadAsset)

    @Volatile
    var directMessageContactsUnavailable: Boolean = false

    @Volatile
    private var inspectWrites = false

    private val nextReadFailure = AtomicReference<String?>(null)
    private val rejectAuthorSearchPageTwo = AtomicBoolean(false)

    @Volatile
    private var authorSearchHold = false

    @Volatile
    private var favoritePageHold = false
    private val rejectFavoritePageTwo = AtomicBoolean(false)
    private val delayEditHistory = AtomicBoolean(false)
    private val rejectLike = AtomicBoolean(false)
    private val rejectUnfavorite = AtomicBoolean(false)
    private val nextCommentRejection = AtomicReference<String?>(null)
    private val nextGroupRejection = AtomicReference<String?>(null)
    private val dmWriteFault = AtomicReference<DmWriteFault?>(null)
    private val profileFaults = FixtureProfileWriteFaults(onDiagnostic)
    private val detailFaults = FixtureDetailReadFaults(onDiagnostic)
    private val notificationPages = FixtureNotificationPages(onDiagnostic)
    private val detailHold = FixtureDetailResponseHold(onDiagnostic)
    private val readingHold = FixtureReadingResponseHold(onDiagnostic)
    private val readingPreviewHold = FixtureReadingPreviewHold(onDiagnostic)
    private val groupSwitchRefresh = FixtureGroupSwitchRefresh(onDiagnostic)
    private val startupRefresh = FixtureStartupRefresh(onDiagnostic)
    private val rejectFirstLive = AtomicBoolean(false)

    private val holdFirstLive = AtomicBoolean(false)
    private val corruptFirstLive = AtomicBoolean(false)

    @Volatile
    private var mediaDenialStatus: String? = null

    @Volatile
    private var observeLiveFailure = false

    @Volatile
    private var observeImageCache = false

    @Volatile
    private var imageObservation: FixtureImageObservation? = null

    @Volatile
    private var mixedImageSave = false

    fun configureDmReadStage(stage: String?) = session.configureDmReadStage(stage)

    fun configureMuteComparison(enabled: Boolean) = session.configureMuteComparison(enabled)

    fun configureWriteDiagnostics(enabled: Boolean) {
        inspectWrites = enabled
        if (enabled) {
            onDiagnostic("draft_write_observation=enabled")
            onDiagnostic("group_write_observation=enabled")
            if (observeImageCache) onDiagnostic("image_cache_observation=enabled")
        }
    }

    fun configureReadingBc(
        enabled: Boolean,
        calibratedB: Boolean = false,
        timeOrder: Boolean = false,
    ) {
        readingHold.timeOrderEnabled = timeOrder
        readingPreviewHold.readingBcEnabled = enabled && !timeOrder
        session.configureReadingBc(enabled, calibratedB, timeOrder)
    }

    fun configureProfileRelations(enabled: Boolean) = session.configureProfileRelations(enabled)

    fun configureDetailPages(enabled: Boolean) {
        session.configureDetailPages(enabled)
        detailFaults.enabled = enabled
    }

    fun configureImageObservation(
        storageId: String,
        clock: () -> Long,
    ): EventListener {
        require(ReadingNeighborTrial.fromStorageId(storageId) != null)
        val observer = FixtureImageObservation(storageId, server.localPort, clock, onDiagnostic)
        session.imageObservation = observer
        imageObservation = observer
        return observer
    }

    fun failOnce(
        kind: String?,
        readingNeighborTrialId: String? = null,
    ) {
        profileFaults.configure(kind)
        detailFaults.configure(kind)
        detailHold.configure(kind)
        readingHold.configure(kind)
        readingPreviewHold.configure(kind, readingNeighborTrialId)
        groupSwitchRefresh.configure(kind)
        startupRefresh.configure(kind)
        session.readingNeighborTrial =
            ReadingNeighborTrial.fromStorageId(readingNeighborTrialId)?.takeIf { kind == "reading-neighbor-held" }
        notificationPages.configure(kind)
        session.configureCommentPagination(detailFaults.commentPagination)
        session.configureReadSamples(kind)
        configureAuthorSearchFault(kind)
        favoritePageHold = kind == "favorites-2-held"
        rejectFavoritePageTwo.set(favoritePageHold)
        observeLiveFailure = kind in setOf("live-first", "live-held", "live-corrupt")
        mediaDenialStatus = mediaDenialStatusFor(kind)
        observeImageCache = kind == "image-cache-observation"
        mixedImageSave = kind == "image-save-mixed"
        rejectFirstLive.set(kind == "live-first")
        holdFirstLive.set(kind == "live-held")
        corruptFirstLive.set(kind == "live-corrupt")
        delayEditHistory.set(kind == "edit-history-delay")
        rejectLike.set(kind == "like")
        rejectUnfavorite.set(kind == "unfavorite")
        dmWriteFault.set(
            when (kind) {
                "dm-send" -> DmWriteFault.RejectSend
                "dm-after-send-history" -> DmWriteFault.RejectHistoryAfterSend
                else -> null
            },
        )
        nextCommentRejection.set(
            when (kind) {
                "comment-create" -> "/ajax/comments/create"
                "comment-reply" -> "/ajax/comments/reply"
                else -> null
            },
        )
        configureGroupRejection(kind)
        nextReadFailure.set(
            when (kind) {
                "feed" -> "/ajax/$FRIENDS_TIMELINE"
                "comments" -> "/ajax/statuses/buildComments"
                "profile-search" -> "/ajax/profile/searchblog"
                "edit-history" -> "/ajax/statuses/editHistory"
                "dm-history" -> "/ajax/direct_messages/conversation"
                else -> null
            },
        )
    }

    private fun configureGroupRejection(kind: String?) {
        nextGroupRejection.set(
            when (kind) {
                "group-create" -> "/ajax/profile/createGroup"
                "group-rename" -> "/ajax/profile/updateGroup"
                "group-delete" -> "/ajax/profile/destroyGroup"
                else -> null
            },
        )
    }

    private fun configureAuthorSearchFault(kind: String?) {
        authorSearchHold = kind == "profile-search-2-held"
        rejectAuthorSearchPageTwo.set(kind == "profile-search-2" || authorSearchHold)
    }

    private fun readFailure(
        method: String,
        path: String,
        query: String,
    ): Boolean {
        if (method == "GET" && path == "/ajax/profile/searchblog") {
            val params = parameters(query)
            if (params["q"] == "authorpagefixture") {
                val page = params.page()
                val rejected = page == 2 && rejectAuthorSearchPageTwo.compareAndSet(true, false)
                onDiagnostic("author_search_page=$page rejected=$rejected")
                if (rejected) return true
            }
        }
        val expected = nextReadFailure.get()
        val failed = method == "GET" && expected == path && nextReadFailure.compareAndSet(expected, null)
        if (failed && path == "/ajax/direct_messages/conversation") onDiagnostic("dm_read=rejected")
        return failed
    }

    private fun rejectFavoritePage(
        method: String,
        path: String,
        query: String,
    ): Boolean {
        if (!favoritePageHold || method != "GET" || path != "/ajax/favorites/all_fav") return false
        val page = parameters(query).page()
        val rejected = page == 2 && rejectFavoritePageTwo.compareAndSet(true, false)
        onDiagnostic("favorites_page=$page rejected=$rejected")
        return rejected
    }

    init {
        scope.launch {
            while (isActive) {
                val socket =
                    try {
                        server.accept()
                    } catch (_: IOException) {
                        break
                    }
                launch { serve(socket) }
            }
        }
    }

    private suspend fun serve(connection: Socket) =
        connection.use { socket ->
            try {
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val input = socket.getInputStream().buffered()
                val request = input.readHttpLine().split(' ')
                if (request.size != REQUEST_TOKENS) return@use
                val headers =
                    generateSequence { input.readHttpLine().ifEmpty { null } }
                        .take(MAX_HEADERS)
                        .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                val size = headers["content-length"]?.toIntOrNull() ?: 0
                if (size !in 0..MAX_BODY) return@use
                val body = input.readNBytes(size).decodeToString()
                val path = request[1].substringBefore('?')
                val query = request[1].substringAfter('?', "")
                if (mediaDenialStatus != null && request[0] == "GET" && path == "/ajax/statuses/show") {
                    onDiagnostic("media_denial_trial=detail_get")
                }
                reportImageRequest(request[0], path)
                imageObservation?.received(request[0], path, query)
                delayHistoryResponse(path)
                if (request[0] == "GET" && path == "/ajax/$FRIENDS_TIMELINE") {
                    onFeedRequest?.invoke(
                        query.split('&').any {
                            it.startsWith("max_id=") &&
                                it.substringAfter('=').isNotBlank()
                        },
                    )
                }
                val result = respond(request[0], path, query, body, headers["content-type"])
                val released = holdSuccessfulRead(request[0], path, query, result)
                send(socket, released, headers["range"])
                reportInteraction(path, released)
                reportTargetImage(request[0], path, query, released, headers["range"])
                reportPreviewResponse(request[0], path, query, headers["range"], released)
            } catch (_: IOException) {
                // The client can close a connection while seeking or switching clips.
            }
        }

    private fun reportImageRequest(
        method: String,
        path: String,
    ) {
        val observing = observeImageCache && inspectWrites
        if (observing && method == "GET" && path in OBSERVED_IMAGES) {
            onDiagnostic("image_request_received asset=$path mono_ns=${System.nanoTime()}")
        }
    }

    private fun reportTargetImage(
        method: String,
        path: String,
        query: String,
        result: FixtureResponse?,
        range: String?,
    ) {
        val target = method == "GET" && path == "/media/quality-original.jpg" && query.isEmpty()
        val complete = range == null && result != null && result.status == null
        val observing = observeImageCache && inspectWrites
        if (observing && target && complete) {
            onDiagnostic("image_cache_target_get=sent")
        }
    }

    private fun reportPreviewResponse(
        method: String,
        path: String,
        query: String,
        range: String?,
        result: FixtureResponse?,
    ) {
        val completeResponse = result?.takeIf { it.status == null } ?: return
        if (method == "GET" && range == null) {
            readingPreviewHold.returned(path, query, completeResponse.bytes.size)
        }
    }

    private suspend fun holdSuccessfulRead(
        method: String,
        path: String,
        query: String,
        result: FixtureResponse?,
    ): FixtureResponse? {
        if (result == null || result.status != null || method != "GET") return result
        val detailHeld = detailFaults.enabled || authorSearchHold || favoritePageHold
        val detailReleased = !detailHeld || detailHold.awaitResponse(path, query)
        val released =
            detailReleased && readingHold.awaitResponse(path, query) && readingPreviewHold.awaitResponse(path, query)
        return if (released) result else FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
    }

    private fun reportInteraction(
        path: String,
        result: FixtureResponse?,
    ) {
        val event =
            when (path) {
                "/ajax/statuses/setLike" -> "like_set"
                "/ajax/statuses/cancelLike" -> "like_cancel"
                "/ajax/statuses/mentions" -> "notifications_mentions"
                "/ajax/comments/to_me" -> "notifications_comments"
                "/ajax/attitudes/to_me" -> "notifications_likes"
                else -> return
            }
        val succeeded = result != null && result.status == null
        onDiagnostic("interaction=$event response=$succeeded")
    }

    private suspend fun delayHistoryResponse(path: String) {
        if (path != "/ajax/statuses/editHistory" || !delayEditHistory.compareAndSet(true, false)) return
        onDiagnostic("edit_history_delay_started")
        delay(EDIT_HISTORY_DELAY_MS)
        onDiagnostic("edit_history_delay_completed")
    }

    private fun rejectComment(
        method: String,
        path: String,
    ): Boolean {
        val expected = nextCommentRejection.get()
        if (method != "POST" || expected != path || !nextCommentRejection.compareAndSet(expected, null)) return false
        onDiagnostic("comment_write_rejected=" + if (path.endsWith("/reply")) "reply" else "create")
        return true
    }

    private fun rejectGroup(path: String): Boolean {
        val expected = nextGroupRejection.get()
        if (!inspectWrites || expected != path || !nextGroupRejection.compareAndSet(expected, null)) return false
        val action =
            when (path) {
                "/ajax/profile/createGroup" -> "create"
                "/ajax/profile/updateGroup" -> "update"
                "/ajax/profile/destroyGroup" -> "destroy"
                else -> path.substringAfterLast('/')
            }
        onDiagnostic("group_write_rejected=$action")
        return true
    }

    private suspend fun respond(
        method: String,
        path: String,
        query: String,
        body: String,
        contentType: String?,
    ): FixtureResponse? =
        when {
            readFailure(method, path, query) -> FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
            rejectFavoritePage(method, path, query) -> FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
            detailFaults.reject(method, path, query) -> FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
            directMessageContactsUnavailable && path == "/ajax/direct_messages/contacts" -> null
            method == "POST" -> respondWrite(path, query, body, contentType)
            path in MEDIA -> deniedMedia(path, method) ?: media(path, method)
            else -> readFixture(path, query)
        }

    private suspend fun readFixture(
        path: String,
        query: String,
    ): FixtureResponse? {
        val startup = startupRefresh.read(path, query)
        val group = if (startup == null) groupSwitchRefresh.read(path, query) else null
        if (startup != null || group != null) {
            val payload = if (startup != null) startup.payload else group?.payload
            return payload?.asResponse() ?: FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
        }
        val notice = notificationPages.read(path, parameters(query))
        return when {
            notice == null -> session.read(path, query)?.asResponse()
            notice.rejected -> FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
            else -> notice.payload?.asResponse()
        }
    }

    private fun respondWrite(
        path: String,
        query: String,
        body: String,
        contentType: String?,
    ): FixtureResponse? {
        observeWrite(path)
        return when {
            path == "/ajax/direct_messages/send" -> respondDmWrite(path, body, contentType)
            rejectComment("POST", path) -> FixtureResponse(JSON, """{"ok":0,"msg":"合成评论拒绝"}""".encodeToByteArray())
            rejectGroup(path) -> FixtureResponse(JSON, """{"ok":0,"msg":"合成分组拒绝"}""".encodeToByteArray())
            profileFaults.reject(path) -> FixtureResponse(JSON, """{"ok":0,"msg":"合成操作拒绝"}""".encodeToByteArray())
            path == "/ajax/statuses/setLike" && rejectLike.compareAndSet(true, false) ->
                FixtureResponse(JSON, """{"ok":0,"msg":"合成点赞拒绝"}""".encodeToByteArray())
            path == "/ajax/statuses/destoryFavorites" && rejectUnfavorite.compareAndSet(true, false) ->
                FixtureResponse(JSON, """{"ok":0,"msg":"合成取消收藏拒绝"}""".encodeToByteArray())
            path.startsWith("/fixture/") -> respondFixtureControl(path, query)
            else ->
                session.mutate(path, body, contentType)?.let { result ->
                    if (result.fields.flag("ok") == true) profileFaults.accepted(path)
                    result.asResponse()
                }
        }
    }

    private fun respondFixtureControl(
        path: String,
        query: String,
    ): FixtureResponse? =
        when {
            path == "/fixture/dm/advance" -> session.advanceDmReadStage()?.asResponse()
            path == "/fixture/live/release" &&
                (holdFirstLive.compareAndSet(true, false) || corruptFirstLive.compareAndSet(true, false)) ->
                FixtureResponse(JSON, """{"ok":1}""".encodeToByteArray())
            path == "/fixture/detail/release" -> releaseDetailControl(detailFaults.enabled)
            path == "/fixture/author-search/release" -> releaseDetailControl(authorSearchHold)
            path == "/fixture/favorites/release" -> releaseDetailControl(favoritePageHold)
            path.startsWith("/fixture/group-refresh/") && groupSwitchRefresh.control(path, query) ->
                fixtureSuccess().asResponse()
            path.startsWith("/fixture/reading") -> releaseReadingControl(path, query)
            else -> null
        }

    private fun releaseDetailControl(enabled: Boolean): FixtureResponse? =
        if (enabled && detailHold.release()) FixtureResponse(JSON, """{"ok":1}""".encodeToByteArray()) else null

    private fun releaseReadingControl(
        path: String,
        query: String,
    ): FixtureResponse? {
        val released =
            when (path) {
                "/fixture/reading/release" -> readingHold.release()
                "/fixture/reading-neighbor/release" -> readingPreviewHold.release(query)
                else -> false
            }
        return if (released) FixtureResponse(JSON, """{"ok":1}""".encodeToByteArray()) else null
    }

    private fun respondDmWrite(
        path: String,
        body: String,
        contentType: String?,
    ): FixtureResponse? {
        if (dmWriteFault.compareAndSet(DmWriteFault.RejectSend, null)) {
            onDiagnostic("dm_write=rejected")
            return FixtureResponse(JSON, """{"ok":0,"msg":"合成私信拒绝"}""".encodeToByteArray())
        }
        return session.mutate(path, body, contentType)?.let { result ->
            if (dmWriteFault.compareAndSet(DmWriteFault.RejectHistoryAfterSend, null)) {
                nextReadFailure.set("/ajax/direct_messages/conversation")
            }
            onDiagnostic("dm_write=accepted")
            result.asResponse()
        }
    }

    private fun observeWrite(path: String) {
        if (!inspectWrites) return
        when (path) {
            "/ajax/statuses/uploadPic" -> onDiagnostic("draft_write=upload")
            "/ajax/statuses/update" -> onDiagnostic("draft_write=publish")
            "/ajax/profile/createGroup" -> onDiagnostic("group_write=create")
            "/ajax/profile/updateGroup" -> onDiagnostic("group_write=rename")
            "/ajax/profile/destroyGroup" -> onDiagnostic("group_write=delete")
        }
    }

    private fun mediaDenialStatusFor(kind: String?): String? =
        when (kind) {
            "media-denied-403" -> "403 Forbidden"
            "media-denied-414" -> "414 URI Too Long"
            else -> null
        }

    private fun deniedMedia(
        path: String,
        method: String,
    ): FixtureResponse? {
        val status = mediaDenialStatus
        if (status == null || method != "GET" || path !in DENIED_MEDIA) return null
        onDiagnostic("media_denial_trial=${path.substringAfterLast('/')} status=${status.substringBefore(' ')}")
        return FixtureResponse("video/mp4", ByteArray(0), status)
    }

    private fun media(
        path: String,
        method: String,
    ): FixtureResponse? {
        if (observeLiveFailure && method == "GET" && path == "/media/live-motion.mp4") {
            return when {
                corruptFirstLive.get() -> {
                    onDiagnostic("live_first_stream=corrupt_http_200")
                    FixtureResponse("video/mp4", "invalid synthetic media".encodeToByteArray(), "200 OK")
                }
                holdFirstLive.get() || rejectFirstLive.compareAndSet(true, false) -> {
                    onDiagnostic("live_first_stream=rejected")
                    null
                }
                else -> {
                    onDiagnostic("live_first_stream=accepted")
                    FixtureResponse("video/mp4", loadAsset(path.removePrefix("/")))
                }
            }
        }
        return if (mixedImageSave && method == "GET" && path == "/media/quality-original.jpg") {
            onDiagnostic("image_save_mixed_get=rejected")
            FixtureResponse(JSON, ByteArray(0), "503 Service Unavailable")
        } else {
            val type =
                when {
                    path.endsWith(".mp4") -> "video/mp4"
                    path.endsWith(".gif") -> "image/gif"
                    else -> "image/jpeg"
                }
            FixtureResponse(type, loadAsset(path.removePrefix("/")))
        }
    }

    private fun kotlinx.serialization.json.JsonElement.asResponse() =
        FixtureResponse(JSON, toString().encodeToByteArray())

    private fun send(
        socket: Socket,
        response: FixtureResponse?,
        range: String?,
    ) {
        val output = socket.getOutputStream().buffered()
        val bytes = response?.bytes ?: ByteArray(0)
        val offset =
            range
                ?.takeIf { it.startsWith("bytes=") }
                ?.substringAfter('=')
                ?.substringBefore('-')
                ?.toIntOrNull()
        val start = offset?.takeIf { it in bytes.indices } ?: 0
        val end =
            range?.substringAfter('-', "")?.toIntOrNull()?.coerceIn(start, bytes.lastIndex.coerceAtLeast(start))
                ?: bytes.lastIndex
        val length = (end - start + 1).coerceAtLeast(0)
        val status =
            when {
                response == null -> "404 Not Found"
                response.status != null -> response.status
                offset != null && offset != start -> "416 Range Not Satisfiable"
                offset != null -> "206 Partial Content"
                else -> "200 OK"
            }
        val lengthToSend = if (status.startsWith("416")) 0 else length
        output.write(
            buildString {
                append("HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: $lengthToSend\r\n")
                if (response != null) append("Content-Type: ${response.type}\r\nAccept-Ranges: bytes\r\n")
                if (status.startsWith("206")) append("Content-Range: bytes $start-$end/${bytes.size}\r\n")
                if (status.startsWith("416")) append("Content-Range: bytes */${bytes.size}\r\n")
                append("\r\n")
            }.encodeToByteArray(),
        )
        output.write(bytes, start, lengthToSend)
        output.flush()
    }

    private fun java.io.InputStream.readHttpLine(): String =
        buildString {
            repeat(MAX_LINE) {
                val char = read()
                if (char < 0 || char == '\n'.code) return@buildString
                if (char != '\r'.code) append(char.toChar())
            }
            throw IOException("HTTP request line too long")
        }

    override fun close() {
        scope.cancel()
        server.close()
    }

    private enum class DmWriteFault {
        RejectSend,
        RejectHistoryAfterSend,
    }

    private data class FixtureResponse(
        val type: String,
        val bytes: ByteArray,
        val status: String? = null,
    )

    private companion object {
        const val SOCKET_TIMEOUT_MS = 5000
        const val EDIT_HISTORY_DELAY_MS = 8000L
        const val MAX_HEADERS = 40
        const val MAX_LINE = 4096
        const val MAX_BODY = 16 * 1024 * 1024
        const val REQUEST_TOKENS = 3
        const val JSON = "application/json; charset=utf-8"
        val DENIED_MEDIA = setOf("/media/live-motion.mp4", "/media/pip-motion.mp4")
        val OBSERVED_IMAGES =
            setOf(
                "/media/avatar.jpg",
                "/media/quality-preview.jpg",
                "/media/quality-original.jpg",
                "/media/cover.jpg",
                "/media/portrait.jpg",
            )
        val MEDIA =
            setOf(
                "/media/avatar.jpg",
                "/media/cover.jpg",
                "/media/portrait.jpg",
                "/media/reading-tall.jpg",
                "/media/quality-original.jpg",
                "/media/quality-preview.jpg",
                "/media/animated.gif",
                "/media/emoji.jpg",
                "/media/a.mp4",
                "/media/b.mp4",
                "/media/video-quality-360.mp4",
                "/media/quality-480.mp4",
                "/media/quality-720.mp4",
                "/media/quality-1080.mp4",
                "/media/pip-motion.mp4",
                "/media/pip-motion-audible.mp4",
                "/media/live-motion.mp4",
                "/media/live-cover.jpg",
                "/media/live-motion-2.mp4",
                "/media/live-cover-1.jpg",
                "/media/live-cover-2.jpg",
            )
    }
}
