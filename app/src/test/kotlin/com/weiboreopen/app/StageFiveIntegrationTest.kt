package com.weiboreopen.app

import com.weiboreopen.app.ui.compose.ComposeMode
import com.weiboreopen.app.ui.compose.ComposeUiState
import com.weiboreopen.app.ui.compose.PickedImagesResult
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.Author
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.Playback
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.Status
import com.weiboreopen.core.TimelineContentFilter
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.engine.TimelineEntry
import com.weiboreopen.core.engine.TimelineGap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class StageFiveIntegrationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `timeline filter preserves gaps hides recent likes and filters media types`() {
        val entries = sampleTimelineEntries()
        assertEquals(listOf("1", "2", "3", "4"), filteredPostIds(entries, TimelineContentFilter.All))
        assertEquals(
            listOf("1", "2", "3", "4", "5"),
            filterTimelineEntries(entries, TimelineContentFilter.All, hideRecentLikes = false)
                .filterIsInstance<TimelineEntry.Post>()
                .map { it.status.id },
        )
        assertTrue(filterTimelineEntries(entries, TimelineContentFilter.All).any { it is TimelineEntry.Gap })
        assertEquals(listOf("1", "3", "4"), filteredPostIds(entries, TimelineContentFilter.OriginalOnly))
        assertEquals(listOf("3"), filteredPostIds(entries, TimelineContentFilter.ImagesOnly))
        assertEquals(listOf("4"), filteredPostIds(entries, TimelineContentFilter.VideosOnly))
    }

    @Test
    fun `draft visibility round-trips cleanly for publish drafts and resets on replies`() {
        val publishState =
            ComposeUiState(
                mode = ComposeMode.NewPost,
                text = "好友圈动态",
                visibility = PostVisibility.CloseFriends,
            )
        val draft = publishState.toDraft()
        assertEquals(DraftMode.Publish, draft.mode)
        assertEquals(PostVisibility.CloseFriends, draft.visibility)

        val restored = draft.toComposeState(draft.toComposeMode())
        assertEquals(ComposeMode.NewPost, restored.mode)
        assertEquals(PostVisibility.CloseFriends, restored.visibility)

        val commentDraft =
            DraftPost(
                id = "comment:42",
                mode = DraftMode.Comment,
                targetStatusId = "42",
                text = "评论",
                visibility = PostVisibility.OnlyMe,
            )
        val commentState = commentDraft.toComposeState(commentDraft.toComposeMode())
        assertEquals(PostVisibility.Public, commentState.visibility)
    }

    @Test
    fun `external share uses isolated draft id and preserves publish draft identity`() {
        val shareState =
            ComposeUiState(
                mode = ComposeMode.NewPost,
                text = "外部分享内容",
                draftId = "share:abcd1234",
            )
        val publishState = ComposeUiState(mode = ComposeMode.NewPost, text = "原发博草稿")
        assertEquals("share:abcd1234", shareState.toDraft().id)
        assertEquals("publish", publishState.toDraft().id)
        val restoredShare = shareState.toDraft().toComposeState(ComposeMode.NewPost)
        assertEquals("share:abcd1234", restoredShare.effectiveDraftId)
    }

    @Test
    fun `account identity check separates legacy primary from different account and propagates challenge`() {
        val legacyPrimary = AccountSummary("primary", uid = null, "当前账号", null, 1L, active = true)
        val namedAccount = AccountSummary("a", uid = "1001", "甲", null, 1L, active = true)
        assertTrue(isDifferentAccountIdentity(legacyPrimary, "2002", "sub-a", "sub-b"))
        assertFalse(isDifferentAccountIdentity(legacyPrimary, "1001", "sub-a", "sub-a"))
        assertFalse(isDifferentAccountIdentity(namedAccount, "1001", "sub-a", "sub-rotated"))
        assertTrue(isDifferentAccountIdentity(namedAccount, "2002", "sub-a", "sub-b"))
        val challenge = ApiResult.SessionChallenge(403, 10L)
        assertEquals(
            UidProbeResult.Challenged(challenge),
            uidProbeResultFrom(WeiboResult.Failure(challenge)),
        )
        assertEquals(UidProbeResult.Resolved("1001"), uidProbeResultFrom(WeiboResult.Success("1001")))
    }

    @Test
    fun `pending share enforces target account scope and readiness`() {
        val boundToA = PendingShare(id = "s1", text = "图", ready = true, targetAccountScope = "weibo-online")
        val stagingForA = boundToA.copy(ready = false)
        val unbound = PendingShare(id = "s2", text = "未绑定", ready = true, targetAccountScope = null)
        assertTrue(boundToA.isClaimableBy("weibo-online"))
        assertFalse(boundToA.isClaimableBy("weibo-acct-b"))
        assertFalse(stagingForA.isClaimableBy("weibo-online"))
        assertFalse(unbound.isClaimableBy("weibo-online"))
        assertFalse(unbound.isClaimableBy("weibo-acct-b"))
    }

    @Test
    fun `pending share queue persists across instances and preserves cold-start FIFO order`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "pending_queue.json")
            val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val firstQueue =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = firstScope,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { _, _ -> emptyList() },
                        deleteStaging = {},
                    )
                firstQueue.enqueueRaw(RawPendingShare("先到的分享 A", emptyList()), "weibo-online")
                firstQueue.awaitIdle()
                assertTrue(queueFile.isFile)
                assertEquals(listOf("先到的分享 A"), PendingShareStorage.load(queueFile).map { it.text })

                // Simulate cold start after process death: new share B arrives in onCreate before restoreAndBind().
                val secondQueue =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = secondScope,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { _, _ -> emptyList() },
                        deleteStaging = {},
                    )
                secondQueue.enqueueRaw(RawPendingShare("冷启动新分享 B", emptyList()), null)
                secondQueue.awaitIdle()
                secondQueue.restoreAndBind("weibo-online")

                assertEquals(listOf("先到的分享 A", "冷启动新分享 B"), secondQueue.shares.value.map { it.text })
                assertEquals(
                    listOf("weibo-online", "weibo-online"),
                    secondQueue.shares.value.map { it.targetAccountScope },
                )
                assertEquals(listOf("先到的分享 A", "冷启动新分享 B"), PendingShareStorage.load(queueFile).map { it.text })
            } finally {
                firstScope.cancel()
                secondScope.cancel()
            }
        }

    @Test
    fun `account challenge registry preserves active challenge when removing another account`() =
        runBlocking {
            val hits = AtomicInteger(0)
            ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
                val worker =
                    thread(isDaemon = true) {
                        while (!server.isClosed) {
                            runCatching {
                                server.accept().use { socket ->
                                    hits.incrementAndGet()
                                    val reader = socket.getInputStream().bufferedReader()
                                    while (true) {
                                        val line = reader.readLine()
                                        if (line.isNullOrEmpty()) break
                                    }
                                    val body = """{"ok":0}"""
                                    val response =
                                        "HTTP/1.1 403 Forbidden\r\n" +
                                            "Content-Type: application/json\r\n" +
                                            "Content-Length: ${body.length}\r\n" +
                                            "Connection: close\r\n\r\n" +
                                            body
                                    socket.getOutputStream().write(response.toByteArray())
                                    socket.getOutputStream().flush()
                                }
                            }
                        }
                    }
                try {
                    val origin = "http://127.0.0.1:${server.localPort}/"
                    val registry = AccountChallengeRegistry()
                    val clientA = WeiboAjaxClient(origin, allowLoopback = true)
                    val friendsResult = clientA.friends() as ApiResult.SessionChallenge
                    assertEquals(403, friendsResult.status)
                    assertEquals(friendsResult, clientA.sessionChallenge.value)
                    assertEquals(1, hits.get())

                    registry.recordScope("weibo-online", requireNotNull(clientA.sessionChallenge.value))
                    registry.clearAccount("alt-b")
                    assertEquals(friendsResult, registry.activeFor("primary"))

                    val rebuiltForA =
                        WeiboAjaxClient(
                            origin,
                            allowLoopback = true,
                            initialChallenge = registry.activeFor("primary"),
                        )
                    assertEquals(friendsResult, rebuiltForA.friends())
                    assertEquals(friendsResult, rebuiltForA.emoji())
                    assertEquals(WeiboResult.Failure(friendsResult), rebuiltForA.unreadSummary())
                    assertEquals(1, hits.get())

                    registry.clearAccount("primary")
                    assertNull(registry.activeFor("primary"))
                } finally {
                    server.close()
                    worker.join(1000)
                }
            }
        }

    @Test
    fun `picked images result preserves copied uris and failed count without silent omission`() {
        val partial = PickedImagesResult(uris = listOf("file:///tmp/a.jpg"), failedCount = 2)
        assertEquals(1, partial.uris.size)
        assertEquals(2, partial.failedCount)
    }

    @Test
    fun `pending share queue skips overwrite on load failure and retains staging on save failure`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "flaky_queue.json")
            val oldShare = PendingShare(id = "old-1", text = "磁盘旧分享", targetAccountScope = "weibo-online")
            PendingShareStorage.save(queueFile, listOf(oldShare))

            var failLoad = true
            var failSave = false
            val deletedStaging = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val queue =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = scope,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { _, _ -> emptyList() },
                        deleteStaging = { deletedStaging += it },
                        loadDisk = {
                            if (failLoad) throw java.io.IOException("read busy")
                            PendingShareStorage.loadStrict(queueFile)
                        },
                        saveDisk = { items ->
                            if (failSave) throw java.io.IOException("disk full")
                            PendingShareStorage.save(queueFile, items)
                        },
                    )
                // Initial read fails: enqueue must NOT overwrite oldShare OR deliver B ahead of A.
                queue.enqueueRaw(RawPendingShare("新分享", emptyList()), "weibo-online")
                queue.awaitIdle()
                assertTrue(queue.shares.value.isEmpty())
                assertEquals(listOf("old-1"), PendingShareStorage.load(queueFile).map { it.id })

                // Once read succeeds, restoreAndBind delivers [oldShare, newShare] in strict FIFO order.
                failLoad = false
                queue.restoreAndBind("weibo-online")
                assertEquals(listOf("磁盘旧分享", "新分享"), queue.shares.value.map { it.text })
                assertEquals(listOf("old-1"), PendingShareStorage.load(queueFile).take(1).map { it.id })

                // Consume fails to write JSON: staging dir MUST remain intact.
                failSave = true
                queue.consume("old-1")
                queue.awaitIdle()
                assertTrue(deletedStaging.isEmpty())
                assertEquals(2, PendingShareStorage.load(queueFile).size)

                // Once disk write recovers, pending staging deletion flushes cleanly.
                failSave = false
                queue.restoreAndBind("weibo-online")
                assertEquals(listOf("old-1"), deletedStaging)
                assertEquals(1, PendingShareStorage.load(queueFile).size)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `consuming last image share keeps staging when deleting empty queue file fails`() =
        runBlocking {
            var blockDelete = true
            val queueFile =
                object : File(tempFolder.root, "single_queue.json") {
                    override fun delete(): Boolean = if (blockDelete) false else super.delete()
                }
            val onlyShare =
                PendingShare(
                    id = "img-only",
                    text = "单图分享",
                    imageUris = listOf("file:///staging/img-only/a.jpg"),
                    ready = true,
                    targetAccountScope = "weibo-online",
                )
            PendingShareStorage.save(queueFile, listOf(onlyShare))
            val deletedStaging = mutableListOf<String>()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val queue1 =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = scope1,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { s, _ -> s.imageUris },
                        deleteStaging = { deletedStaging += it },
                    )
                queue1.restoreAndBind("weibo-online")
                queue1.consume("img-only")
                queue1.awaitIdle()
                assertTrue(queueFile.exists())
                assertTrue(deletedStaging.isEmpty())

                // Restart: old JSON still exists and staging is still intact, so claim succeeds.
                val queue2 =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = scope2,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { s, _ -> s.imageUris },
                        deleteStaging = { deletedStaging += it },
                    )
                queue2.restoreAndBind("weibo-online")
                assertEquals(listOf("img-only"), queue2.shares.value.map { it.id })
                assertEquals(
                    ClaimedShare("单图分享", listOf("file:///staging/img-only/a.jpg"), 0),
                    queue2.claimShare("img-only", "weibo-online"),
                )

                // Once delete succeeds, consuming removes queue file and cleans staging.
                blockDelete = false
                queue2.consume("img-only")
                queue2.awaitIdle()
                assertFalse(queueFile.exists())
                assertEquals(listOf("img-only"), deletedStaging)
            } finally {
                scope1.cancel()
                scope2.cancel()
            }
        }

    @Test
    fun `vault corruption recovery isolates bound shares even when initial queue read fails`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "corrupt_recovery_read_fail.json")
            val shareFromA =
                PendingShare(
                    id = "a-share",
                    text = "账号 A 私有图文",
                    imageUris = listOf("file:///staging/a-share/1.jpg"),
                    ready = true,
                    targetAccountScope = "weibo-online",
                )
            PendingShareStorage.save(queueFile, listOf(shareFromA))
            val deletedStaging = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var failFirstRead = true
            try {
                val queue =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = scope,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { _, _ -> emptyList() },
                        deleteStaging = { deletedStaging += it },
                        loadDisk = {
                            if (failFirstRead) {
                                failFirstRead = false
                                throw java.io.IOException("transient read error")
                            }
                            PendingShareStorage.loadStrict(queueFile)
                        },
                    )
                assertFalse(queue.clearBoundShares())
                queue.restoreAndBind("weibo-online")
                assertTrue(queue.shares.value.isEmpty())
                assertTrue(queue.clearBoundShares())
                assertEquals(listOf("a-share"), deletedStaging)
                assertTrue(PendingShareStorage.load(queueFile).isEmpty())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `vault corruption recovery preserves account B shares across save and marker delete failures and restarts`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "corrupt_recovery_preserve_b.json")
            val shareA = PendingShare("a-1", "账号 A 旧图", listOf("file:///staging/a-1/a.jpg"), true, "weibo-online")
            val shareB1 = PendingShare("b-1", "账号 B 分享1", listOf("file:///staging/b-1/1.jpg"), true, null)
            val shareB2 = PendingShare("b-2", "账号 B 分享2", listOf("file:///staging/b-2/2.jpg"), true, null)
            PendingShareStorage.save(queueFile, listOf(shareA, shareB1, shareB2))
            val deletedStaging = mutableListOf<String>()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var markerPresent = true
            var failSave = true
            try {
                val queue1 =
                    testShareQueue(queueFile, scope1, deletedStaging) { items ->
                        if (failSave) throw java.io.IOException("disk busy")
                        PendingShareStorage.save(queueFile, items)
                    }
                assertFalse(isolateRecoveredShares({ markerPresent }, { false }, queue1, recovered = true))
                assertTrue(deletedStaging.isEmpty())

                failSave = false
                assertFalse(isolateRecoveredShares({ markerPresent }, { false }, queue1, recovered = true))
                assertTrue(queue1.shares.value.isEmpty())
                assertNull(queue1.claimShare(shareB1.id, "weibo-online"))
                assertNull(queue1.claimShare(shareB1.id, "weibo-acct-c"))
                assertEquals(listOf("a-1"), deletedStaging)
                assertEquals(listOf("b-1", "b-2"), PendingShareStorage.load(queueFile).map { it.id })
                assertEquals(listOf(null, null), PendingShareStorage.load(queueFile).map { it.targetAccountScope })

                val queue2 = testShareQueue(queueFile, scope2, deletedStaging)
                val cleared =
                    isolateRecoveredShares(
                        hasPendingRecovery = { markerPresent },
                        clearPendingRecovery = {
                            markerPresent = false
                            true
                        },
                        shareQueue = queue2,
                        recovered = false,
                    )
                assertTrue(cleared)
                queue2.restoreAndBind("weibo-online")
                assertNull(queue2.claimShare(shareA.id, "weibo-online"))
                assertEquals(listOf("b-1", "b-2"), queue2.shares.value.map { it.id })
                assertEquals(listOf("weibo-online", "weibo-online"), queue2.shares.value.map { it.targetAccountScope })
                assertEquals(
                    ClaimedShare("账号 B 分享1", listOf("file:///staging/b-1/1.jpg"), 0),
                    queue2.claimShare("b-1", "weibo-online"),
                )

                queue2.consume("b-1")
                queue2.awaitIdle()
                assertEquals(listOf("b-2"), PendingShareStorage.load(queueFile).map { it.id })
                assertEquals(
                    listOf("file:///staging/b-2/2.jpg"),
                    PendingShareStorage.load(queueFile).single().imageUris,
                )
            } finally {
                scope1.cancel()
                scope2.cancel()
            }
        }

    @Test
    fun `late startup share after initial bind stays owned by account A and rejects stale snapshots`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "late_startup_queue.json")
            val staleTextA = PendingShare("stale-a", "A 纯文本旧分享", emptyList(), true, "weibo-online")
            PendingShareStorage.save(queueFile, listOf(staleTextA))
            val deleted = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val queue = testShareQueue(queueFile, scope, deleted)
                assertTrue(queue.clearBoundShares())
                queue.restoreAndBind("weibo-online")
                // After recovery clears, claiming removed text-only snapshot by ID MUST fail (return null).
                assertNull(queue.claimShare(staleTextA.id, "weibo-online"))

                // Late intent arrives after restoreAndBind(A) but before state.ready=true (targetAccountScope=null).
                queue.enqueueRaw(RawPendingShare("启动中晚到的分享", emptyList()), null)
                queue.awaitIdle()
                assertEquals(listOf("weibo-online"), queue.shares.value.map { it.targetAccountScope })

                // Switching to account C must NOT rebind A's share to C.
                queue.restoreAndBind("weibo-acct-c")
                val entry = queue.shares.value.single()
                assertEquals("weibo-online", entry.targetAccountScope)
                assertNull(queue.claimShare(entry.id, "weibo-acct-c"))
                assertEquals(ClaimedShare("启动中晚到的分享", emptyList(), 0), queue.claimShare(entry.id, "weibo-online"))
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `first restore read failure still remembers account A for late startup share before switching to C`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "first_read_fail_scope.json")
            val deleted = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var failFirstRead = true
            try {
                val queue =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = scope,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { s, _ -> s.imageUris },
                        deleteStaging = { deleted += it },
                        loadDisk = {
                            if (failFirstRead) {
                                failFirstRead = false
                                throw java.io.IOException("transient read error")
                            }
                            PendingShareStorage.loadStrict(queueFile)
                        },
                    )
                // Fresh queue: restoreAndBind(A) fails its first disk read, then late share arrives with null scope.
                queue.restoreAndBind("weibo-online")
                queue.enqueueRaw(RawPendingShare("首读失败后的晚到分享", emptyList()), null)
                queue.awaitIdle()

                // Switching to C must NOT claim A's share; persisted owner stays A.
                queue.restoreAndBind("weibo-acct-c")
                val entry = queue.shares.value.single()
                assertEquals("weibo-online", entry.targetAccountScope)
                assertEquals(listOf("weibo-online"), PendingShareStorage.load(queueFile).map { it.targetAccountScope })
                assertNull(queue.claimShare(entry.id, "weibo-acct-c"))
                assertEquals(
                    ClaimedShare("首读失败后的晚到分享", emptyList(), 0),
                    queue.claimShare(entry.id, "weibo-online"),
                )
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `cold start buffered share stays bound to A across double read failure before switching to C`() =
        runBlocking {
            val queueFile = File(tempFolder.root, "cold_buffer_fail_twice.json")
            val deleted = mutableListOf<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var remainingFailures = 2
            try {
                val queue =
                    PendingShareQueue(
                        queueFile = queueFile,
                        scope = scope,
                        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
                        claimStaged = { s, _ -> s.imageUris },
                        deleteStaging = { deleted += it },
                        loadDisk = {
                            if (remainingFailures > 0) {
                                remainingFailures--
                                throw java.io.IOException("transient read error")
                            }
                            PendingShareStorage.loadStrict(queueFile)
                        },
                    )
                // Cold start: onCreate enqueues first (read #1 fails), then initialize binds A (read #2 fails).
                queue.enqueueRaw(RawPendingShare("冷启动先入队的分享", emptyList()), null)
                queue.awaitIdle()
                queue.restoreAndBind("weibo-online")

                // Read recovers only when switching to C: buffered share MUST stay owned by A.
                queue.restoreAndBind("weibo-acct-c")
                val entry = queue.shares.value.single()
                assertEquals("weibo-online", entry.targetAccountScope)
                assertEquals(listOf("weibo-online"), PendingShareStorage.load(queueFile).map { it.targetAccountScope })
                assertNull(queue.claimShare(entry.id, "weibo-acct-c"))
                assertEquals(
                    ClaimedShare("冷启动先入队的分享", emptyList(), 0),
                    queue.claimShare(entry.id, "weibo-online"),
                )
            } finally {
                scope.cancel()
            }
        }

    private fun testShareQueue(
        queueFile: File,
        scope: CoroutineScope,
        deletedStaging: MutableList<String>,
        saveDisk: (List<PendingShare>) -> Unit = { PendingShareStorage.save(queueFile, it) },
    ) = PendingShareQueue(
        queueFile = queueFile,
        scope = scope,
        stageImages = { _, _ -> PickedImagesResult(emptyList()) },
        claimStaged = { s, _ -> s.imageUris },
        deleteStaging = { deletedStaging += it },
        saveDisk = saveDisk,
    )

    private fun filteredPostIds(
        entries: List<TimelineEntry>,
        filter: TimelineContentFilter,
    ): List<String> =
        filterTimelineEntries(entries, filter)
            .filterIsInstance<TimelineEntry.Post>()
            .map { it.status.id }

    private fun sampleTimelineEntries(): List<TimelineEntry> {
        val author = Author("101", "作者", avatar = null)
        val cleanDetails = PostDetails(isLongText = false, ads = emptyAds(), favorited = false, liked = false)
        val original = Status("1", "m1", author, "原创文本", null, cleanDetails, emptyList(), null)
        val repost = Status("2", "m2", author, "转发", null, cleanDetails, emptyList(), original)
        val imagePost =
            Status(
                "3",
                "m3",
                author,
                "图",
                null,
                cleanDetails,
                listOf(PostMedia.Picture("https://img/a.jpg", null, null)),
                null,
            )
        val videoPost =
            Status(
                "4",
                "m4",
                author,
                "视频",
                null,
                cleanDetails,
                listOf(PostMedia.Video(null, listOf(Playback("https://vid/a.mp4", "720p", 1280, 720)))),
                null,
            )
        val recentLike =
            Status(
                "5",
                "m5",
                author,
                "被赞过",
                null,
                PostDetails(false, emptyAds(title = "好友赞过"), favorited = false, liked = false),
                emptyList(),
                null,
            )
        val gap = TimelineEntry.Gap(TimelineGap("g1", "home", "1", "2"))
        return listOf(original, repost, imagePost, videoPost, recentLike).map(TimelineEntry::Post) + gap
    }

    private fun emptyAds(title: String? = null) =
        AdSignals(promotion = false, type = null, state = null, title = title, paid = false, marked = false)
}
