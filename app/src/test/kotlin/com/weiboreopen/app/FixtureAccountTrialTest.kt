package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.accountDatabaseName
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FixtureAccountTrialTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val app = RuntimeEnvironment.getApplication()
    private val trial = UUID.randomUUID().toString().replace("-", "")

    @Test
    fun trialUsesSeparateAccountDraftsAndDoesNotReseedRemovedAccounts() {
        var model = open()
        val accounts = model.state.value.accounts
        assertEquals(2, accounts.size)
        val a = accounts.single { it.displayName == "合成账号甲" }.id
        val b = accounts.single { it.displayName == "合成账号乙" }.id
        assertFalse(model.state.value.online)
        save(model, b)
        compose.runOnIdle { model.switchAccount(a) }
        await { activeId(model) == a && !model.state.value.busy }
        save(model, a)
        closeModel()
        model = open()
        assertDraft(model, a)
        compose.runOnIdle { model.removeAccount(a) }
        await { !model.state.value.busy && ids(model) == listOf(b) }
        assertFalse(app.getDatabasePath(accountDatabaseName(a)).exists())
        assertDraft(model, b)
        closeModel()
        model = open()
        assertEquals(listOf(b), ids(model))
        assertDraft(model, b)
        compose.runOnIdle { model.signOut() }
        await { !model.state.value.busy && ids(model).isEmpty() }
        closeModel()
        model = open()
        assertTrue(ids(model).isEmpty())
        assertFalse(app.getDatabasePath(accountDatabaseName(b)).exists())
        closeModel()
    }

    @Test
    fun trialLogoutDoesNotTouchOrdinaryStagedShares() {
        val media = TestDraftMedia(app)
        val ordinaryRoot = File(app.noBackupFilesDir, "shared_drafts/pending")
        val ordinaryFile = File(app.noBackupFilesDir, "shared_drafts/pending_queue.json")
        val trialRoot = File(app.noBackupFilesDir, "loopback-isolated-$trial/pending")
        val trialFile = File(requireNotNull(trialRoot.parentFile), "shares.json")
        val ordinary = runBlocking { stage(ordinaryFile, ordinaryRoot, media, first = true) }
        val isolated = runBlocking { stage(trialFile, trialRoot, media, first = false) }
        val ordinaryJpeg = stagedFile(ordinaryRoot, ordinary)
        val isolatedJpeg = stagedFile(trialRoot, isolated)
        assertArrayEquals(media.firstBytes, ordinaryJpeg.readBytes())
        assertArrayEquals(media.secondBytes, isolatedJpeg.readBytes())
        val model = open()
        compose.runOnIdle { model.signOut() }
        await { !model.state.value.busy && ids(model).isEmpty() }
        closeModel()
        assertFalse(isolatedJpeg.exists())
        assertFalse(requireNotNull(isolatedJpeg.parentFile).exists())
        assertTrue(PendingShareStorage.loadStrict(trialFile).isEmpty())
        assertArrayEquals(media.firstBytes, ordinaryJpeg.readBytes())
        assertEquals(listOf(ordinary), PendingShareStorage.loadStrict(ordinaryFile))
        runBlocking {
            val scope = "ordinary-control-$trial"
            normalizeStoredUriForWindows(ordinaryFile, ordinary, ordinaryJpeg)
            val reopened = PendingShareQueue(app, this)
            reopened.restoreAndBind(scope)
            val claimed = requireNotNull(reopened.claimShare(ordinary.id, scope))
            assertEquals(ordinary.id, PendingShareStorage.loadStrict(ordinaryFile).single().id)
            assertArrayEquals(media.firstBytes, claimedFile(claimed).readBytes())
            reopened.dropRecordedShares(setOf(ordinary.id))
            clearAccountSharedDraftFiles(app, scope)
        }
    }

    @Test
    fun unreadableQueueCannotClassifyStagedAttachmentsAsOrphans() {
        val media = TestDraftMedia(app)
        val root = File(app.noBackupFilesDir, "loopback-isolated-$trial/pending")
        val path = File(requireNotNull(root.parentFile), "shares.json")
        runBlocking {
            val share = stage(path, root, media, first = true)
            val jpeg = stagedFile(root, share)
            path.writeText("not-json")
            val reopened = PendingShareQueue(app, this, path, root)
            assertTrue(runCatching { reopened.unboundIds() }.exceptionOrNull() is IOException)
            assertArrayEquals(media.firstBytes, jpeg.readBytes())
        }
    }

    private suspend fun stage(
        path: File,
        root: File,
        media: TestDraftMedia,
        first: Boolean,
    ): PendingShare =
        kotlinx.coroutines.coroutineScope {
            val queue = PendingShareQueue(app, this, path, root)
            val image = if (first) media.firstImage else media.secondImage
            queue.enqueueRaw(RawPendingShare("synthetic share", listOf(image)), null)
            queue.awaitIdle()
            PendingShareStorage.loadStrict(path).single()
        }

    private fun stagedFile(
        root: File,
        share: PendingShare,
    ): File = requireNotNull(File(root, share.id).listFiles()).single()

    // Robolectric on Windows encodes Android's file URI with an authority instead of a path.
    private fun normalizeStoredUriForWindows(
        path: File,
        share: PendingShare,
        jpeg: File,
    ) {
        val uri = share.imageUris.single().toUri()
        if (uri.path.isNullOrEmpty()) {
            check(File.separatorChar == '\\')
            assertEquals(jpeg.canonicalFile, File(requireNotNull(uri.authority)).canonicalFile)
            PendingShareStorage.save(path, listOf(share.copy(imageUris = listOf(jpeg.toURI().toString()))))
        }
    }

    private fun claimedFile(claimed: ClaimedShare): File {
        val uri = claimed.imageUris.single().toUri()
        return File(uri.path?.takeIf(String::isNotBlank) ?: requireNotNull(uri.authority))
    }

    private fun open(): WeiboAppViewModel {
        lateinit var model: WeiboAppViewModel
        compose.runOnIdle {
            val factory =
                object : ViewModelProvider.Factory {
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        val instance = WeiboAppViewModel(app) { error("Normal vault is forbidden in this trial") }
                        return requireNotNull(modelClass.cast(instance))
                    }
                }
            model = ViewModelProvider(compose.activity, factory)[WeiboAppViewModel::class.java]
            model.initialize(true, true, FixtureReadOptions(storageId = trial, accountTrial = true))
        }
        await { model.state.value.ready && !model.state.value.busy }
        return model
    }

    private fun ids(model: WeiboAppViewModel): List<String> =
        model.state.value.accounts
            .map(AccountSummary::id)

    private fun activeId(model: WeiboAppViewModel) =
        model.state.value.accounts
            .firstOrNull { it.active }
            ?.id

    private fun closeModel() {
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
    }

    private fun save(
        model: WeiboAppViewModel,
        id: String,
    ) {
        val source = requireNotNull(model.source.value)
        assertEquals(accountDatabaseName(id).removeSuffix(".db"), source.accountScope)
        runBlocking { source.repository.saveDraft(draft(id)) }
        assertDraft(model, id)
    }

    private fun assertDraft(
        model: WeiboAppViewModel,
        id: String,
    ) {
        val source = requireNotNull(model.source.value)
        assertEquals(accountDatabaseName(id).removeSuffix(".db"), source.accountScope)
        runBlocking { assertEquals(listOf(draft(id)), source.repository.observeDrafts().first()) }
    }

    private fun draft(id: String) = DraftPost(id, DraftMode.Publish, text = "trial draft $id", updatedAtMs = 1)

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(8_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }
}
