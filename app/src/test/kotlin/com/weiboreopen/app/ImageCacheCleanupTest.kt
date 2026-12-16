package com.weiboreopen.app

import android.os.Environment
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.weiboreopen.core.Author
import com.weiboreopen.core.DirectMessageThread
import com.weiboreopen.core.DraftEntity
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.FeedPreferenceEntity
import com.weiboreopen.core.ReadAnchorEntity
import com.weiboreopen.core.StatusEntity
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageCacheCleanupTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val trial = UUID.randomUUID().toString().replace("-", "")
    private val storage = requireNotNull(persistentFixtureScope(true, trial))
    private val app = RuntimeEnvironment.getApplication()
    private val original by lazy { app.assets.open("sanitized/media/quality-original.jpg").use { it.readBytes() } }
    private lateinit var request: ImageRequest

    @Test
    fun imageOnly() {
        val model = start()
        request = ImageRequest.Builder(app).data("${model.fixtureOrigin}/media/quality-original.jpg").build()
        val source = requireNotNull(model.source.value)
        val attachment = File(app.noBackupFilesDir, "shared_drafts/$storage/image.jpg")
        attachment.parentFile?.mkdirs()
        attachment.writeBytes(original)
        val publicDirectory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val publicFile = File(publicDirectory, "$trial.jpg")
        publicFile.parentFile?.mkdirs()
        publicFile.writeBytes(original)
        try {
            evictTestTarget(model.images)
            val before = prepareData(source, attachment)
            val image = load(model.images)
            assertEquals(DataSource.NETWORK, image.dataSource)
            val diskKey = requireNotNull(image.diskCacheKey)
            val memoryKey = requireNotNull(image.memoryCacheKey)
            assertArrayEquals(original, bytesAt(model.images, diskKey))
            assertNotNull(model.images.memoryCache?.get(memoryKey))
            compose.waitUntil(8_000) { targetGets() == 1 }
            showSettings(model, source)
            openStoragePage()
            openImageCleanup()
            compose.onNodeWithText("取消").performClick()
            assertArrayEquals(original, bytesAt(model.images, diskKey))
            assertNotNull(model.images.memoryCache?.get(memoryKey))
            assertPreserved(source.database, before, attachment, publicFile)
            assertEquals(1, targetGets())
            openImageCleanup()
            compose.onNodeWithText("确认清理").performClick()
            compose.waitUntil(8_000) {
                bytesAt(model.images, diskKey) == null && model.images.memoryCache?.get(memoryKey) == null
            }
            assertNull(bytesAt(model.images, diskKey))
            assertNull(model.images.memoryCache?.get(memoryKey))
            compose.waitUntil(8_000) { targetObservations().any { it.contains("stage=after memory=0 disk_bytes=0") } }
            val observations = targetObservations()
            assertTrue(observations.any { it.contains("stage=before memory=1 disk_bytes=${original.size} ") })
            assertEquals(1, targetGets())
            assertPreserved(source.database, before, attachment, publicFile)
            val reloaded = load(model.images)
            assertEquals(DataSource.NETWORK, reloaded.dataSource)
            assertEquals(diskKey, reloaded.diskCacheKey)
            assertArrayEquals(original, bytesAt(model.images, diskKey))
            assertNotNull(model.images.memoryCache?.get(requireNotNull(reloaded.memoryCacheKey)))
            compose.waitUntil(8_000) { targetGets() == 2 }
            assertObservedNetworkArrivals()
            assertPreserved(source.database, before, attachment, publicFile)
            println("image cache: ${targetObservations()} gets=${targetGets()}")
            println("anchor=${before.anchor} cursor=${before.preference.nextCursor}")
        } finally {
            evictTestTarget(model.images)
            compose.runOnIdle { compose.activity.viewModelStore.clear() }
            app.deleteDatabase("weibo-$storage-v1.db")
            clearAccountSharedDraftFiles(app, storage)
            publicFile.delete()
        }
    }

    private fun start(): WeiboAppViewModel {
        lateinit var model: WeiboAppViewModel
        compose.runOnIdle {
            model =
                ViewModelProvider(
                    compose.activity,
                    ViewModelProvider.AndroidViewModelFactory(app),
                )[WeiboAppViewModel::class.java]
            model.initialize(
                true,
                true,
                FixtureReadOptions(storageId = trial, readingTimeOrder = true, readFailure = "image-cache-observation"),
            )
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        return model
    }

    private fun prepareData(
        source: AppSource,
        attachment: File,
    ): PreservedData =
        runBlocking {
            check(source.repository.refresh(HOME_FEED) is WeiboResult.Success)
            val db = source.database
            val feed = db.feed().readFeed(HOME_FEED)
            check(feed.isNotEmpty())
            db.feed().putAnchor(ReadAnchorEntity(HOME_FEED, feed.first().id, 41, 123))
            source.repository.saveDraft(
                DraftPost(
                    "cache-draft",
                    DraftMode.Publish,
                    text = "保留草稿",
                    imageUris = listOf(attachment.toURI().toString()),
                ),
            )
            source.repository.saveCachedDirectMessageThreads(
                listOf(DirectMessageThread(Author("6001", "缓存联系人", null), "保留消息缓存", Instant.ofEpochMilli(1_000L))),
            )
            snapshot(db).also {
                check(it.preference.paginationInitialized && it.preference.nextCursor != null)
                check(it.draft.text == "保留草稿")
                check(it.messageCachePayload != null)
            }
        }

    private fun showSettings(
        model: WeiboAppViewModel,
        source: AppSource,
    ) {
        val workspace = AppWorkspace(source, model, SnackbarHostState(), app) {}
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    SettingsPane(model.state.collectAsState().value) {}
                }
            }
        }
    }

    private fun openStoragePage() {
        compose
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasText("媒体与保存"))
        compose.onNodeWithText("媒体与保存").performClick()
        val storage = hasText("存储与缓存") and hasClickAction()
        compose
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(storage)
        compose.onNode(storage).performClick()
        compose.onNodeWithText("空间占用").assertExists()
    }

    private fun openImageCleanup() {
        compose
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasText("仅清理图片缓存"))
        compose.onNodeWithText("仅清理图片缓存").performClick()
        compose.onNodeWithText("仅清理图片缓存？").assertExists()
    }

    private fun load(loader: ImageLoader): SuccessResult =
        runBlocking {
            val result = loader.execute(request)
            check(result is SuccessResult) { "Target image did not decode: $result" }
            result
        }

    private fun evictTestTarget(loader: ImageLoader) {
        // Robolectric may reuse the application-wide Coil disk directory across runs.
        val target = request.data.toString()
        loader.memoryCache?.let { cache -> cache.keys.filter { it.key == target }.forEach(cache::remove) }
        requireNotNull(loader.diskCache).remove(target)
        assertNull(bytesAt(loader, target))
    }

    private fun bytesAt(
        loader: ImageLoader,
        key: String,
    ): ByteArray? {
        val cache = requireNotNull(loader.diskCache)
        return cache.openSnapshot(key)?.use { cache.fileSystem.read(it.data) { readByteArray() } }
    }

    private fun assertObservedNetworkArrivals() {
        val prefix = "image_request_received asset=/media/quality-original.jpg mono_ns="
        val timestamps =
            ShadowLog.getLogsForTag("WeiboFixture").mapNotNull { item ->
                item.msg
                    .takeIf { it.startsWith(prefix) }
                    ?.removePrefix(prefix)
                    ?.toLong()
            }
        assertEquals(2, timestamps.size)
        assertTrue(timestamps.first() < timestamps.last())
    }

    private fun targetGets() = ShadowLog.getLogsForTag("WeiboFixture").count { it.msg == "image_cache_target_get=sent" }

    private fun targetObservations() =
        ShadowLog.getLogsForTag("WeiboFixture").map { it.msg }.filter { it.startsWith("image_cache_target stage=") }

    private suspend fun snapshot(db: WeiboDatabase): PreservedData =
        PreservedData(
            db.feed().readFeed(HOME_FEED),
            requireNotNull(db.feed().readAnchor(HOME_FEED)),
            requireNotNull(db.feedState().readPreference(HOME_FEED)),
            requireNotNull(db.drafts().readDraft("cache-draft")),
            db.messageCache().read("dm:threads")?.payloadJson,
        )

    private fun assertPreserved(
        db: WeiboDatabase,
        before: PreservedData,
        attachment: File,
        publicFile: File,
    ) {
        assertEquals(before, runBlocking { snapshot(db) })
        assertTrue(attachment.isFile && publicFile.isFile)
        assertArrayEquals(original, attachment.readBytes())
        assertArrayEquals(original, publicFile.readBytes())
    }
}

private data class PreservedData(
    val feed: List<StatusEntity>,
    val anchor: ReadAnchorEntity,
    val preference: FeedPreferenceEntity,
    val draft: DraftEntity,
    val messageCachePayload: String?,
)
