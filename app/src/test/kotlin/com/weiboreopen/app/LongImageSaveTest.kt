package com.weiboreopen.app

import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.weiboreopen.app.ui.components.ArticleCard
import com.weiboreopen.app.ui.components.ArticleCovers
import com.weiboreopen.app.ui.components.LongImageDocument
import com.weiboreopen.app.ui.components.RichTextActions
import com.weiboreopen.app.ui.components.StatusCard
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusMoreCapabilities
import com.weiboreopen.app.ui.components.StatusMoreSheet
import com.weiboreopen.app.ui.components.buildLongImageDocument
import com.weiboreopen.app.ui.components.renderStatusLongImagePng
import com.weiboreopen.app.ui.settings.PictureSettings
import com.weiboreopen.core.AdSignals
import com.weiboreopen.core.ArticlePreview
import com.weiboreopen.core.Author
import com.weiboreopen.core.LongImageMediaMode
import com.weiboreopen.core.PictureReadingPreferences
import com.weiboreopen.core.PostDetails
import com.weiboreopen.core.PostMedia
import com.weiboreopen.core.Status
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.engine.MediaStoreSaver
import com.weiboreopen.core.weiboImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongImageSaveTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun articleCoversRenderSeparatelyForPostAndQuote() {
        val doc = LongImageDocument("作者", "时间", "正文", "引用", "原文", articleTitle = "文章一", quoteArticleTitle = "文章二")
        val post = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val quote = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val bytes = ArticleCovers(post, quote).renderStatusLongImagePng(doc, false)
        val png = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val column = (0 until png.height).map { png.getPixel(png.width / 2, it) }
        assertEquals("", doc.footer)
        val withFooter = ArticleCovers(post, quote).renderStatusLongImagePng(doc.copy(footer = "页脚"), false)
        assertTrue(BitmapFactory.decodeByteArray(withFooter, 0, withFooter.size).height > png.height)
        assertTrue(Color.RED in column)
        assertTrue(column.indexOf(Color.BLUE) > column.lastIndexOf(Color.RED))
        png.recycle()
        post.recycle()
        quote.recycle()
    }

    @Test
    fun noCoverStillOpensArticleFromTitle() {
        val article = ArticlePreview("离线标题", "https://weibo.com/ttarticle/p/show?id=123", "123")
        val item = StatusCardItem("1", Author("2", "作者", null), "", emptyList(), article = article)
        val opened = mutableListOf<String>()
        compose.setContent {
            ArticleCard(item, RichTextActions({}, {}, { opened.add(it) }), enabled = true)
        }
        val masthead = compose.onNodeWithText("微博文章", useUnmergedTree = true).fetchSemanticsNode()
        val headline = compose.onNodeWithText(article.title, useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(masthead.boundsInRoot.bottom < headline.boundsInRoot.top)
        assertEquals(masthead.boundsInRoot.left, headline.boundsInRoot.left)
        compose.onNodeWithText(article.title).performClick()
        assertEquals(listOf(article.url), opened)
    }

    @Test
    fun foldedPostSavesFullText() {
        val app = RuntimeEnvironment.getApplication()
        val name = "long-image-save.db"
        val feed = fixture("friends-1.json")
        val full = fixture("longtext.json")
        val preview =
            Json
                .parseToJsonElement(feed)
                .jsonObject
                .getValue("data")
                .jsonObject
                .getValue("statuses")
                .jsonArray
                .single { it.jsonObject["id"].toString() == "1004" }
        val provider = SaveProvider(File(app.cacheDir, "saved-long-image.png"))
        ShadowContentResolver.registerProviderInternal("media", provider)
        provider.attachInfo(
            app,
            ProviderInfo().apply {
                authority = "media"
                exported = true
            },
        )
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = WeiboDatabase.open(app, name)
        try {
            MockWebServer().use { server ->
                val api = WeiboAjaxClient(server.url("/").toString(), allowLoopback = true)
                val repo = WeiboRepository(api, database, mediaSaver = lazy { MediaStoreSaver(app) })
                server.enqueue(MockResponse().setBody(feed))
                val post =
                    runBlocking {
                        check(repo.refresh(HOME_FEED) is WeiboResult.Success)
                        requireNotNull(repo.observeStatus("1004").first())
                    }
                assertTrue(!post.details.isLongTextExpanded)
                val item = runBlocking { post.toCardItem(emptyMap()) }
                val source = AppSource(api, database, repo, parent, "loopback-isolated")
                try {
                    val workspace = AppWorkspace(source, WeiboAppViewModel(app), SnackbarHostState(), app) {}
                    server.enqueue(MockResponse().setBody("""{"ok":1,"data":$preview}"""))
                    server.enqueue(MockResponse().setBody(full))
                    clickSave(workspace, post, item)
                    verifyPublished(provider, repo, server)
                    verifyFeedAndOfflineDetail(repo, post, server)
                } finally {
                    runBlocking { source.retire().join() }
                }
            }
        } finally {
            parent.cancel()
            database.close()
            app.deleteDatabase(name)
            provider.file.delete()
        }
    }

    @Test
    fun pictureSettingsSwitchesLongImageMediaMode() {
        var prefs by mutableStateOf(PictureReadingPreferences())
        compose.setContent {
            MaterialTheme {
                PictureSettings(prefs) { update -> prefs = update(prefs) }
            }
        }
        assertEquals(LongImageMediaMode.Thumbnail, prefs.longImageMediaMode)
        compose.onNodeWithText("保存长图图片方式").assertExists()
        compose.onNodeWithText("展开图片").performClick()
        compose.runOnIdle { assertEquals(LongImageMediaMode.Expanded, prefs.longImageMediaMode) }
        compose.onNodeWithText("缩略图").performClick()
        compose.runOnIdle { assertEquals(LongImageMediaMode.Thumbnail, prefs.longImageMediaMode) }
    }

    @Test
    fun sixImagePostExportsCompactGridInThumbnailModeAndFullStackInExpandedMode() {
        val app = RuntimeEnvironment.getApplication()
        val name = "long-image-multi.db"
        val pngBytes = samplePngBytes(360, 480, Color.CYAN)
        val requestedPaths = mutableListOf<String>()
        val provider = registerSaveProvider(app, "saved-multi-long-image.png")
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val database = WeiboDatabase.open(app, name)
        try {
            MockWebServer().use { server ->
                server.dispatcher = pngDispatcher(pngBytes, requestedPaths)
                server.start()
                val base = server.url("/").toString().trimEnd('/')
                val post = sixImageStatus(base)
                val item = runBlocking { post.toCardItem(emptyMap()) }
                val api = WeiboAjaxClient("$base/", allowLoopback = true)
                val repo = WeiboRepository(api, database, mediaSaver = lazy { MediaStoreSaver(app) })
                val source = AppSource(api, database, repo, parent, "loopback-isolated")
                try {
                    verifyThumbnailAndExpandedExport(app, source, post, item, provider, requestedPaths)
                } finally {
                    runBlocking { source.retire().join() }
                }
            }
        } finally {
            parent.cancel()
            database.close()
            app.deleteDatabase(name)
            provider.file.delete()
        }
    }

    private fun registerSaveProvider(
        app: android.app.Application,
        fileName: String,
    ): SaveProvider {
        val provider = SaveProvider(File(app.cacheDir, fileName))
        ShadowContentResolver.registerProviderInternal("media", provider)
        provider.attachInfo(
            app,
            ProviderInfo().apply {
                authority = "media"
                exported = true
            },
        )
        return provider
    }

    private fun pngDispatcher(
        pngBytes: ByteArray,
        requestedPaths: MutableList<String>,
    ): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedPaths += request.path.orEmpty()
                return MockResponse()
                    .addHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(pngBytes))
            }
        }

    private fun sixImageStatus(base: String): Status =
        Status(
            id = "2006",
            mblogId = "2006",
            author = Author("u-1", "六图作者", null),
            text = "六图测试正文",
            createdAt = null,
            details = PostDetails(false, AdSignals(false, null, null, null, false, false), false, false),
            media =
                (1..6).map { i ->
                    PostMedia.Picture(
                        url = "$base/large/$i.png",
                        livePhoto = null,
                        focus = null,
                        thumbnailUrl = "$base/thumb/$i.png",
                    )
                },
            repost = null,
        )

    private fun verifyThumbnailAndExpandedExport(
        app: android.app.Application,
        source: AppSource,
        post: Status,
        item: com.weiboreopen.app.ui.components.StatusCardItem,
        provider: SaveProvider,
        requestedPaths: MutableList<String>,
    ) {
        val model = WeiboAppViewModel(app)
        val workspace = AppWorkspace(source, model, SnackbarHostState(), app) {}
        val loader =
            weiboImageLoader(
                app,
                post.media
                    .filterIsInstance<PostMedia.Picture>()
                    .first()
                    .url,
            ) { "TestUA" }
        try {
            workspace.exportLongImage(post, item, darkTheme = false, imageLoader = loader)
            compose.waitUntil(10_000) { provider.inserts == 1 && provider.pending == 0 }
            val thumbHeight = decodeHeight(provider.file)
            assertTrue(requestedPaths.any { it.startsWith("/thumb/") })

            requestedPaths.clear()
            model.updateReaderPreferences {
                it.copy(
                    mediaReading =
                        it.mediaReading.copy(
                            pictures = it.mediaReading.pictures.copy(longImageMediaMode = LongImageMediaMode.Expanded),
                        ),
                )
            }
            workspace.exportLongImage(post, item, darkTheme = false, imageLoader = loader)
            compose.waitUntil(10_000) { provider.inserts == 2 && provider.pending == 0 }
            val expandedHeight = decodeHeight(provider.file)
            assertTrue(requestedPaths.any { it.startsWith("/large/") })
            assertTrue(
                "expanded ($expandedHeight) must be much taller than thumbnail ($thumbHeight)",
                expandedHeight > thumbHeight * 3,
            )
        } finally {
            loader.shutdown()
        }
    }

    private fun decodeHeight(file: File): Int {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        return options.outHeight
    }

    private fun samplePngBytes(
        width: Int,
        height: Int,
        color: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return try {
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun verifyFeedAndOfflineDetail(
        repo: WeiboRepository,
        post: com.weiboreopen.core.Status,
        server: MockWebServer,
    ) {
        val feedAfterDetail = runBlocking { repo.observeFeed(HOME_FEED).first() }
        val excerpt =
            feedAfterDetail.entries
                .filterIsInstance<com.weiboreopen.core.engine.TimelineEntry.Post>()
                .single { it.status.id == post.id }
                .status
        assertEquals(post.text, excerpt.text)
        assertEquals(post.details.isLongTextExpanded, excerpt.details.isLongTextExpanded)
        server.shutdown()
        val offline = runBlocking { (repo.detail(post.id) as WeiboResult.Success).value }
        assertTrue(offline.details.isLongTextExpanded)
        assertTrue(offline.text.contains("selectiontail"))
    }

    private fun fixture(name: String): String =
        RuntimeEnvironment
            .getApplication()
            .assets
            .open("sanitized/$name")
            .bufferedReader()
            .use { it.readText() }

    private fun clickSave(
        workspace: AppWorkspace,
        post: com.weiboreopen.core.Status,
        item: com.weiboreopen.app.ui.components.StatusCardItem,
    ) {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppWorkspace provides workspace) {
                    StatusCard(item, workspace.cardActions(post))
                    if (workspace.moreSheetPost != null) {
                        StatusMoreSheet(item, StatusMoreCapabilities(), {
                            workspace.handleStatusMoreAction(post, item, false, it)
                        }, { workspace.moreSheetPost = null })
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("更多").performClick()
        compose.onNodeWithText("保存长图").performClick()
    }

    private fun verifyPublished(
        provider: SaveProvider,
        repo: WeiboRepository,
        server: MockWebServer,
    ) {
        compose.waitUntil(10_000) { provider.pending == 0 && provider.file.length() > 0 }
        assertEquals(1, provider.inserts)
        assertEquals("Pictures/VeBo", provider.relativePath)
        assertEquals("VeBo_1004.png", provider.name)
        val actual = BitmapFactory.decodeFile(provider.file.path)
        val complete =
            runBlocking {
                if (server.requestCount == 1) {
                    (repo.detail("1004") as WeiboResult.Success).value
                } else {
                    requireNotNull(repo.observeStatus("1004").first())
                }
            }
        val document = buildLongImageDocument(runBlocking { complete.toCardItem(emptyMap()) })
        assertTrue(document.bodyText.endsWith("selectiontail"))
        val png = renderStatusLongImagePng(document, false)
        val expected = BitmapFactory.decodeByteArray(png, 0, png.size)
        try {
            assertTrue(
                "published PNG lacks full selectiontail: actual height=${actual.height}, expected=${expected.height}",
                actual.sameAs(expected),
            )
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }
}
