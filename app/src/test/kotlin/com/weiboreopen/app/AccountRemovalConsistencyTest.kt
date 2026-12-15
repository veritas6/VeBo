package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.AccountVault
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.Session
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.VaultCipher
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.accountDatabaseName
import com.weiboreopen.core.fixtureAccountVault
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountRemovalConsistencyTest {
    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication()
    private val a = "test-a-${UUID.randomUUID()}"
    private val b = "test-b-${UUID.randomUUID()}"
    private val cipher = HeldCipher()
    private lateinit var store: SessionStore
    private var atomicLogout = false
    private val retainBackup = AtomicBoolean(false)
    private val logoutEntered = CountDownLatch(1)
    private val releaseLogout = CountDownLatch(1)
    private val holdLogout = AtomicBoolean(false)
    private val snackbar = SnackbarHostState()
    private val rejectRead = AtomicBoolean(false)
    private val rejectCleanup = AtomicBoolean(false)
    private val c = "test-c-${UUID.randomUUID()}"
    private lateinit var model: WeiboAppViewModel
    private lateinit var queue: PendingShareQueue
    private val queueFile get() = File(folder.root, "trial-shares.json")

    private fun setup(
        atomicLogout: Boolean = false,
        thirdAccount: Boolean = false,
        singleAccount: Boolean = false,
    ) {
        this.atomicLogout = atomicLogout
        store = SessionStore(openVault(cipher))
        runBlocking {
            seedAccount(a, "合成账号甲")
            if (!singleAccount) seedAccount(b, "合成账号乙")
            if (thirdAccount) seedAccount(c, "合成账号丙")
        }
        compose.runOnIdle {
            val factory =
                object : ViewModelProvider.Factory {
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        val instance =
                            WeiboAppViewModel(
                                app,
                                beforeAccountCleanup = { id ->
                                    if (id == a && rejectCleanup.get()) throw IOException("Synthetic cleanup failure")
                                },
                                shareQueueFactory = { scope ->
                                    PendingShareQueue(app, scope, queueFile).also { queue = it }
                                },
                            ) { store }
                        return requireNotNull(modelClass.cast(instance))
                    }
                }
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
            // Forced local source; only the injected synthetic vault is ever loaded.
            model.initialize(forceLoopback = true)
        }
        val count =
            when {
                singleAccount -> 1
                thirdAccount -> 3
                else -> 2
            }
        await { model.state.value.ready && !model.state.value.busy && model.state.value.accounts.size == count }
        val workspace = AppWorkspace(requireNotNull(model.source.value), model, snackbar, app) {}
        compose.setContent {
            MaterialTheme {
                val state by model.state.collectAsState()
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    Box {
                        AccountManagePane(state, {}, {})
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
    }

    @After
    fun cleanup() {
        cipher.release.countDown()
        releaseLogout.countDown()
        if (::model.isInitialized) compose.runOnIdle { compose.activity.viewModelStore.clear() }
        for (id in listOf(a, b, c, "primary")) {
            app.deleteDatabase(accountDatabaseName(id))
            clearAccountSharedDraftFiles(app, accountDatabaseName(id).removeSuffix(".db"))
        }
    }

    @Test
    fun failedRemovePreservesBothDraftsThenRetryRemovesOnlyA() {
        setup()
        val share = unboundShare()
        openRemove(a, "合成账号甲")
        compose.onNodeWithText("取消").performClick()
        assertEquals(setOf(a, b), reopenedIds())
        runBlocking {
            assertPreserved(a)
            assertPreserved(b)
        }
        assertSharePreserved(share)
        blockNextWrite()
        confirmRemoveA()
        await { cipher.entered.count == 0L }
        cipher.release.countDown()
        await { !model.state.value.busy }
        assertEquals(setOf(a, b), reopenedIds())
        runBlocking {
            assertPreserved(a)
            assertPreserved(b)
        }
        clearWriteObstacle()
        confirmRemoveA()
        await { !model.state.value.busy && rosterIds() == listOf(b) }
        assertEquals(setOf(b), reopenedIds())
        assertFalse(app.getDatabasePath(accountDatabaseName(a)).exists())
        assertFalse(attachment(a).exists())
        runBlocking { assertPreserved(b) }
        assertSharePreserved(share)
    }

    @Test
    fun removingLastAccountClearsOnlyPreviouslyUnboundSharesAfterCommit() {
        setup(singleAccount = true)
        val share = unboundShare()
        val stagedFile = stagedAttachment(share)
        blockNextWrite()
        confirmRemoveA()
        await { cipher.entered.count == 0L }
        cipher.release.countDown()
        await { !model.state.value.busy }
        assertEquals(setOf(a), reopenedIds())
        runBlocking { assertPreserved(a) }
        assertSharePreserved(share)
        clearWriteObstacle()
        confirmRemoveA()
        await { !model.state.value.busy && rosterIds().isEmpty() }
        assertTrue(reopenedIds().isEmpty())
        assertFalse(app.getDatabasePath(accountDatabaseName(a)).exists())
        assertFalse(attachment(a).exists())
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        runBlocking {
            store = SessionStore(openVault(HeldCipher()))
            seedAccount(c, "合成账号丙")
            val reopenedQueue = PendingShareQueue(app, this, queueFile)
            val scope = accountDatabaseName(c).removeSuffix(".db")
            reopenedQueue.restoreAndBind(scope)
            assertEquals(setOf(c), reopenedIds())
            try {
                assertTrue(
                    "Removed account's unbound share was rebound to C",
                    PendingShareStorage.loadStrict(queueFile).isEmpty(),
                )
                assertEquals(null, reopenedQueue.claimShare(share.id, scope))
                assertFalse(stagedFile.exists())
                assertFalse(requireNotNull(stagedFile.parentFile).exists())
                assertPreserved(c)
            } finally {
                reopenedQueue.dropRecordedShares(setOf(share.id))
            }
        }
    }

    @Test
    fun removalMustNotAnnounceSuccessBeforeFailedCommit() {
        setup()
        blockNextWrite()
        confirmRemoveA()
        await { cipher.entered.count == 0L }
        compose.onNodeWithText("合成账号甲").assertExists()
        compose.onNodeWithText("合成账号乙").assertExists()
        assertFalse(snackbar.currentSnackbarData?.visuals?.message == "已移除账号")
        compose.onNodeWithText("已移除账号").assertDoesNotExist()
        cipher.release.countDown()
        await { !model.state.value.busy }
        assertEquals(setOf(a, b), reopenedIds())
        compose.onNodeWithText("已移除账号").assertDoesNotExist()
    }

    @Test
    fun failedLogoutWithSurvivingBackupPreservesBothDraftsThenRetryClearsBoth() {
        val orphan = stageOrphan()
        setup(atomicLogout = true)
        runBlocking { seedLocalDraft("primary") }
        val share = unboundShare()
        val stagedFile = stagedAttachment(share)
        assertTrue(orphan.isFile)
        assertEquals(listOf(share), PendingShareStorage.loadStrict(queueFile))
        retainBackup.set(true)
        confirmLogout()
        await { !model.state.value.busy }
        assertEquals(setOf(a, b), reopenedIds())
        runBlocking {
            assertPreserved(a)
            assertPreserved(b)
            assertPreserved("primary")
        }
        assertSharePreserved(share)
        assertArrayEquals(stagedFile.readBytes(), orphan.readBytes())
        assertTrue(model.state.value.loggedIn)
        retainBackup.set(false)
        holdLogout.set(true)
        confirmLogout()
        await { logoutEntered.count == 0L }
        val later = enqueueLaterShare()
        val laterFile = stagedAttachment(later)
        releaseLogout.countDown()
        await { !model.state.value.busy && rosterIds().isEmpty() }
        assertTrue(reopenedIds().isEmpty())
        assertFalse(model.state.value.loggedIn)
        for (id in listOf(a, b)) {
            assertFalse(app.getDatabasePath(accountDatabaseName(id)).exists())
            assertFalse(attachment(id).exists())
        }
        assertFalse(app.getDatabasePath(accountDatabaseName("primary")).exists())
        assertFalse(attachment("primary").exists())
        assertEquals(listOf(later), PendingShareStorage.loadStrict(queueFile))
        val expectedLater = app.assets.open("sanitized/media/portrait.jpg").use { it.readBytes() }
        assertArrayEquals(expectedLater, laterFile.readBytes())
        assertFalse(stagedFile.exists())
        assertFalse(requireNotNull(stagedFile.parentFile).exists())
        assertFalse(orphan.exists())
        assertFalse(requireNotNull(orphan.parentFile).exists())
        assertLaterClaim(later, laterFile, expectedLater)
    }

    @Test
    fun recoveryNeverTreatsReadRejectionAsAnEmptyRoster() {
        setup()
        runBlocking {
            val journal = journal()
            journal.record(setOf(a, b))
            rejectRead.set(true)
            val failed = runCatching { journal.recover() }
            assertTrue(failed.exceptionOrNull() is IOException)
            rejectRead.set(false)
            assertEquals(setOf(a, b), reopenedIds())
            assertPreserved(a)
            assertPreserved(b)
            assertEquals(emptySet<String>(), journal().recover())
            assertPreserved(a)
            assertPreserved(b)
            journal.record(setOf(a))
            store.removeAccount(a)
            assertEquals(setOf(a), journal().recover())
            assertFalse(app.getDatabasePath(accountDatabaseName(a)).exists())
            assertFalse(attachment(a).exists())
            assertPreserved(b)
            assertEquals(emptySet<String>(), journal().recover())
        }
    }

    @Test
    fun aLaterRemovalRecoversEarlierCommittedScopeBeforeProceeding() {
        setup(thirdAccount = true)
        rejectCleanup.set(true)
        confirmRemove(a, "合成账号甲")
        await { !model.state.value.busy }
        assertEquals(setOf(b, c), reopenedIds())
        runBlocking {
            assertPreserved(a)
            assertPreserved(b)
            assertPreserved(c)
        }
        rejectCleanup.set(false)
        confirmRemove(b, "合成账号乙")
        await { !model.state.value.busy && rosterIds() == listOf(c) }
        assertEquals(setOf(c), reopenedIds())
        for (id in listOf(a, b)) {
            assertFalse(app.getDatabasePath(accountDatabaseName(id)).exists())
            assertFalse(attachment(id).exists())
        }
        runBlocking {
            assertPreserved(c)
            assertEquals(emptySet<String>(), journal().recover())
        }
    }

    private fun journal(): AccountRemovalJournal =
        AccountRemovalJournal(
            app,
            store,
            cleanup = { id ->
                check(app.deleteDatabase(accountDatabaseName(id)))
                clearAccountSharedDraftFiles(app, accountDatabaseName(id).removeSuffix(".db"))
            },
        )

    private fun confirmLogout() {
        compose.onNodeWithText("全部退出").performClick()
        compose.onNodeWithText("退出所有账号？").assertExists()
        compose.onNodeWithText("尚未领取的待处理分享", substring = true).assertExists()
        compose.onNodeWithText("确认退出").performClick()
    }

    private fun blockNextWrite() {
        // This blocks the real JvmVaultFile.write before the existing accounts.bin is replaced.
        val pending = File(folder.root, "accounts.bin.new")
        check(pending.mkdir())
        File(pending, "obstacle").writeText("synthetic fault")
        cipher.hold.set(true)
    }

    private fun clearWriteObstacle() {
        val pending = File(folder.root, "accounts.bin.new")
        check(File(pending, "obstacle").delete())
        check(pending.delete())
    }

    private fun confirmRemoveA() = confirmRemove(a, "合成账号甲")

    private fun confirmRemove(
        id: String,
        name: String,
    ) {
        openRemove(id, name)
        compose.onNode(hasText("移除") and hasAnyAncestor(isDialog())).performClick()
    }

    private fun openRemove(
        id: String,
        name: String,
    ) {
        val index = rosterIds().indexOf(id)
        check(index >= 0)
        compose.onNodeWithContentDescription("移除账号 $name").performClick()
        val scope = "将移除本机保存的账号 $name，并删除该账号的本机草稿、附件及缓存。"
        val message = if (rosterIds().size == 1) "$scope 同时清理未绑定账号的待处理分享。" else scope
        compose.onNodeWithText(message).assertExists()
    }

    private fun openVault(cipher: VaultCipher): AccountVault =
        fixtureAccountVault(folder.root, cipher, { rejectRead.get() }) {
            if (holdLogout.get()) {
                logoutEntered.countDown()
                check(releaseLogout.await(10, TimeUnit.SECONDS))
            }
            atomicLogout && retainBackup.get()
        }

    private fun rosterIds() =
        model.state.value.accounts
            .map(AccountSummary::id)

    private fun reopenedIds(): Set<String> = openVault(HeldCipher()).listAccountsStrict().map { it.id }.toSet()

    private suspend fun seedAccount(
        id: String,
        name: String,
    ) {
        store.upsertAccount(id, null, name, null, Session("", "", DESKTOP_USER_AGENT, 1L, true))
        seedLocalDraft(id)
    }

    private suspend fun seedLocalDraft(id: String) {
        val path = attachment(id)
        check(path.parentFile?.mkdirs() == true)
        path.writeBytes(id.encodeToByteArray())
        withRepository(id) { it.saveDraft(draft(id)) }
    }

    private fun unboundShare(): PendingShare =
        runBlocking {
            val media = TestDraftMedia(app)
            queue.setActiveAccountScope(null)
            queue.enqueueRaw(RawPendingShare("synthetic unbound share", listOf(media.firstImage)), null)
            queue.awaitIdle()
            val share = PendingShareStorage.loadStrict(queueFile).single()
            assertEquals(null, share.targetAccountScope)
            assertArrayEquals(media.firstBytes, stagedAttachment(share).readBytes())
            share
        }

    private fun enqueueLaterShare(): PendingShare =
        runBlocking {
            val media = TestDraftMedia(app)
            queue.setActiveAccountScope(null)
            queue.enqueueRaw(RawPendingShare("later synthetic share", listOf(media.secondImage)), null)
            queue.awaitIdle()
            PendingShareStorage.loadStrict(queueFile).single { it.text == "later synthetic share" }
        }

    private fun assertLaterClaim(
        later: PendingShare,
        jpeg: File,
        expected: ByteArray,
    ) {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        runBlocking {
            store = SessionStore(openVault(HeldCipher()))
            seedAccount(c, "合成账号丙")
            val uri = android.net.Uri.parse(later.imageUris.single())
            if (uri.path.isNullOrEmpty()) {
                check(File.separatorChar == '\\')
                assertEquals(jpeg.canonicalFile, File(requireNotNull(uri.authority)).canonicalFile)
                PendingShareStorage.save(queueFile, listOf(later.copy(imageUris = listOf(jpeg.toURI().toString()))))
            }
            val scope = accountDatabaseName(c).removeSuffix(".db")
            val reopened = PendingShareQueue(app, this, queueFile)
            reopened.restoreAndBind(scope)
            val bound = PendingShareStorage.loadStrict(queueFile).single()
            assertEquals(later.id, bound.id)
            assertEquals(scope, bound.targetAccountScope)
            val claimed = requireNotNull(reopened.claimShare(later.id, scope))
            val result = android.net.Uri.parse(claimed.imageUris.single())
            val file = File(result.path?.takeIf(String::isNotBlank) ?: requireNotNull(result.authority))
            assertEquals(attachment(c).parentFile?.canonicalFile, file.parentFile?.canonicalFile)
            assertArrayEquals(expected, file.readBytes())
            assertPreserved(c)
            reopened.dropRecordedShares(setOf(later.id))
        }
    }

    private fun stageOrphan(): File {
        val media = TestDraftMedia(app)
        val id = UUID.randomUUID().toString()
        val staged = stageSharedImages(app, id, listOf(media.firstImage))
        assertEquals(1, staged.uris.size)
        return requireNotNull(File(app.noBackupFilesDir, "shared_drafts/pending/$id").listFiles()).single()
    }

    private fun stagedAttachment(share: PendingShare): File =
        requireNotNull(File(app.noBackupFilesDir, "shared_drafts/pending/${share.id}").listFiles()).single()

    private fun assertSharePreserved(share: PendingShare) {
        assertEquals(listOf(share), PendingShareStorage.loadStrict(queueFile))
        val expected = app.assets.open("sanitized/media/cover.jpg").use { it.readBytes() }
        assertArrayEquals(expected, stagedAttachment(share).readBytes())
    }

    private suspend fun assertPreserved(id: String) {
        assertTrue("Original database must still exist for $id", app.getDatabasePath(accountDatabaseName(id)).isFile)
        withRepository(id) { assertEquals(listOf(draft(id)), it.observeDrafts().first()) }
        assertArrayEquals(id.encodeToByteArray(), attachment(id).readBytes())
    }

    private fun draft(id: String) =
        DraftPost(
            id,
            DraftMode.Publish,
            text = "synthetic draft $id",
            updatedAtMs = 1L,
            imageUris = listOf(attachment(id).toURI().toString()),
        )

    private fun attachment(id: String) =
        File(File(app.noBackupFilesDir, "shared_drafts/${accountDatabaseName(id).removeSuffix(".db")}"), "image.jpg")

    private suspend fun withRepository(
        id: String,
        action: suspend (WeiboRepository) -> Unit,
    ) {
        val db = WeiboDatabase.open(app, accountDatabaseName(id))
        try {
            action(WeiboRepository(WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true), db))
        } finally {
            db.close()
        }
    }

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(8_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private class HeldCipher : VaultCipher {
        val hold = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun encrypt(payload: ByteArray): ByteArray {
            if (hold.compareAndSet(true, false)) {
                entered.countDown()
                if (!release.await(10, TimeUnit.SECONDS)) throw IOException("Synthetic hold timed out")
            }
            return payload.reversedArray()
        }

        override fun decrypt(bytes: ByteArray): ByteArray = bytes.reversedArray()
    }
}
