package com.weiboreopen.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.weiboreopen.core.FeedPreferences
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.engine.FeedReadAnchor
import com.weiboreopen.core.engine.FeedSortOrder
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingRestartPositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private val trial = UUID.randomUUID().toString().replace("-", "")
    private val active = mutableStateOf<WeiboAppViewModel?>(null)
    private val list get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    private val firstBody = "时序样本01，09:01，独立短帖。"
    private val refreshHint = "加载更早微博"

    @Test
    fun fullFirstReversePostAndBottomHintSurviveDiskReopen() =
        withPersistentApp {
            start()
            compose.awaitText("时序样本21，09:21，独立短帖。", timeoutMillis = 8_000, settle = true)
            switchToReverse()
            list.performScrollToIndex(0)
            compose.awaitText(firstBody, timeoutMillis = 8_000, settle = true)
            compose.awaitText(refreshHint, timeoutMillis = 8_000, settle = true)
            val initial = positions()
            val saved = awaitAnchor("8701") { it.anchorOffsetPx < 0 }
            println("reverse restart before=$initial anchor=$saved")
            stop()
            start()
            compose.awaitText("全部关注 ▾", timeoutMillis = 8_000, settle = true)
            compose.awaitText(firstBody, timeoutMillis = 8_000, settle = true)
            val body =
                compose
                    .onNodeWithText(firstBody)
                    .fetchSemanticsNode()
                    .boundsInRoot.center.y
            println("reverse restart after body=$body anchor=${readAnchor()}")
            assertEquals(initial.first, body, 2f)
            val after = positions()
            assertEquals(initial.second, after.second, 2f)
        }

    @Test
    fun cachedReversePostSurvivesClosedFixtureAndRestoredServer() =
        withPersistentApp {
            start()
            compose.awaitText("时序样本21，09:21，独立短帖。", timeoutMillis = 8_000, settle = true)
            switchToReverse()
            list.performScrollToIndex(0)
            compose.awaitText(firstBody, timeoutMillis = 8_000, settle = true)
            val before = positions()
            val saved = awaitAnchor("8701") { it.anchorOffsetPx < 0 }
            val seeded = requireNotNull(active.value?.source?.value)
            val rows = runBlocking { seeded.database.feed().readFeed(HOME_FEED) }
            assertTrue(rows.isNotEmpty())
            stop()
            start("offline-source")
            compose.awaitText(firstBody, timeoutMillis = 8_000, settle = true)
            assertEquals(before.first, positions().first, 2f)
            val offline = requireNotNull(active.value?.source?.value)
            assertTrue(runBlocking { offline.repository.refresh(HOME_FEED) } !is WeiboResult.Success)
            assertEquals(rows, runBlocking { offline.database.feed().readFeed(HOME_FEED) })
            assertEquals(saved.anchorStatusId, readAnchor()?.anchorStatusId)
            assertEquals(saved.anchorOffsetPx, readAnchor()?.anchorOffsetPx)
            stop()
            start()
            compose.awaitText(firstBody, timeoutMillis = 8_000, settle = true)
            val recovered = requireNotNull(active.value?.source?.value)
            assertEquals(offline.accountScope, recovered.accountScope)
            assertEquals(rows, runBlocking { recovered.database.feed().readFeed(HOME_FEED) })
            assertTrue(runBlocking { recovered.repository.refresh(HOME_FEED) } is WeiboResult.Success)
        }

    @Test
    fun positiveLegacyOffsetSurvivesForwardDiskReopen() = verifyMiddleRestart(false)

    @Test
    fun positiveLegacyOffsetSurvivesReverseDiskReopen() = verifyMiddleRestart(true)

    @Test
    fun negativeOffsetClampsAtBottom() =
        withPersistentApp {
            start()
            compose.awaitText("时序样本21，09:21，独立短帖。", timeoutMillis = 8_000, settle = true)
            switchToReverse()
            list.performScrollToIndex(0)
            compose.awaitText(refreshHint, timeoutMillis = 8_000, settle = true)
            val original = positions()
            val saved = awaitAnchor("8701") { it.anchorOffsetPx < 0 }
            val app = RuntimeEnvironment.getApplication()
            val storage = requireNotNull(persistentFixtureScope(true, trial))
            val name = "weibo-$storage-v1.db"
            val file = app.getDatabasePath(name)
            val source = requireNotNull(active.value?.source?.value)
            val modelApp = requireNotNull(active.value).getApplication<android.app.Application>()
            val sameApplication = modelApp === app
            val modelPath = modelApp.getDatabasePath(name)
            assertEquals(storage, source.accountScope)
            val helper = source.database.openHelper
            val actual = helper.writableDatabase.path
            val beforeClose = runBlocking { source.database.feed().readAnchor(HOME_FEED) }
            check(file.isFile) {
                "Missing file; sameApplication=$sameApplication; sameAppPath=${modelPath == file}; " +
                    "helper matches=${helper.databaseName == name}; " +
                    "actual matches model=${actual == modelPath.path}; " +
                    "actual file=${actual?.let { java.io.File(it).isFile }}; " +
                    "actual length=${actual?.length}; expected length=${file.path.length}; anchor=$beforeClose"
            }
            check(sameApplication && modelPath == file)
            assertEquals(name, helper.databaseName)
            assertEquals(saved.anchorOffsetPx, beforeClose?.anchorOffsetPx)
            stop()
            check(file.isFile) { "Persistent fixture database missing after close (path length ${file.path.length})" }
            val database = openLoopbackDatabase(app, true, storage)
            try {
                runBlocking {
                    val dao = database.feed()
                    val row =
                        checkNotNull(dao.readAnchor(HOME_FEED)) {
                            "Saved anchor missing after close (path length ${file.path.length}, bytes ${file.length()})"
                        }
                    assertEquals(saved.anchorStatusId, row.anchorStatusId)
                    dao.putAnchor(row.copy(anchorOffsetPx = -10_000))
                }
            } finally {
                database.close()
            }
            start()
            compose.awaitText(firstBody, timeoutMillis = 8_000, settle = true)
            compose.awaitText(refreshHint, timeoutMillis = 8_000, settle = true)
            assertEquals(original.first, positions().first, 2f)
            assertEquals(original.second, positions().second, 2f)
            awaitAnchor("8701") { it.anchorOffsetPx == saved.anchorOffsetPx }
        }

    private fun verifyMiddleRestart(reverse: Boolean) =
        withPersistentApp {
            start()
            compose.awaitText("时序样本21，09:21，独立短帖。", timeoutMillis = 8_000, settle = true)
            if (reverse) {
                switchToReverse()
            }
            list.performScrollToIndex(if (reverse) 11 else 10)
            val body = "时序样本11，09:11，中段阅读锚帖。"
            compose.awaitText(body, timeoutMillis = 8_000, settle = true)
            list.performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                assertTrue(action(0f, if (reverse) -41f else 41f))
            }
            val saved = awaitAnchor(null, body) { it.anchorOffsetPx > 0 && it.anchorStatusId.toInt() in 8705..8717 }
            val savedLabel = "时序样本${saved.anchorStatusId.takeLast(2)}，"
            val savedBody = compose.onNodeWithText(savedLabel, substring = true)
            println("middle restart reverse=$reverse anchor=$saved")
            val before =
                savedBody
                    .fetchSemanticsNode()
                    .boundsInRoot.center.y
            stop()
            start()
            compose.awaitText("全部关注 ▾", timeoutMillis = 8_000, settle = true)
            compose.waitUntil(8_000) {
                compose.onAllNodes(hasText(savedLabel, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            val after =
                savedBody
                    .fetchSemanticsNode()
                    .boundsInRoot.center.y
            assertEquals(before, after, 2f)
        }

    private fun switchToReverse() {
        val source = requireNotNull(active.value?.source?.value)
        runBlocking {
            source.repository.setFeedPreferences(HOME_FEED, FeedPreferences(FeedSortOrder.OldestFirst))
        }
        compose.waitUntil(8_000) {
            list
                .fetchSemanticsNode()
                .config[SemanticsProperties.VerticalScrollAxisRange]
                .reverseScrolling
        }
        compose.waitForIdle()
    }

    private fun withPersistentApp(block: () -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val storage = requireNotNull(persistentFixtureScope(true, trial))
        compose.setContent {
            MaterialTheme {
                active.value?.let { model ->
                    androidx.compose.runtime.key(model) {
                        val source = model.source.collectAsState().value
                        val state = model.state.collectAsState().value
                        WeiboApp(model, requireNotNull(source), state)
                    }
                }
            }
        }
        try {
            block()
        } finally {
            stop()
            app.deleteDatabase("weibo-$storage-v1.db")
        }
    }

    private fun start(failure: String? = null) {
        val app = RuntimeEnvironment.getApplication()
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
                FixtureReadOptions(storageId = trial, readingTimeOrder = true, readFailure = failure),
            )
        }
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        check(model.state.value.ready)
        compose.runOnIdle { active.value = model }
        compose.waitForIdle()
    }

    private fun stop() {
        val old = active.value
        val database = old?.source?.value?.database
        val job = old?.viewModelScope?.coroutineContext?.get(Job)
        compose.runOnIdle { active.value = null }
        compose.waitForIdle()
        if (old != null) {
            compose.runOnIdle { old.viewModelScope.cancel() }
            compose.waitUntil(8_000) {
                shadowOf(Looper.getMainLooper()).idle()
                job?.isCompleted == true
            }
        }
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        check(database?.isOpen != true)
    }

    private fun positions(): Pair<Float, Float> {
        val body = compose.onNodeWithText(firstBody).fetchSemanticsNode().boundsInRoot
        val hint = compose.onNodeWithText(refreshHint).fetchSemanticsNode().boundsInRoot
        val viewport = list.fetchSemanticsNode().boundsInRoot
        assertTrue(body.top > viewport.top && body.bottom < viewport.bottom)
        assertTrue(hint.top > viewport.top && hint.bottom <= viewport.bottom && hint.height > 0)
        return body.center.y to hint.height
    }

    private fun readAnchor(): FeedReadAnchor? =
        runBlocking {
            val source = requireNotNull(active.value?.source?.value)
            source.database.feed().readAnchor(HOME_FEED)?.let {
                FeedReadAnchor(it.feedKey, it.anchorStatusId, it.anchorOffsetPx, it.updatedAtMs)
            }
        }

    private fun awaitAnchor(
        id: String?,
        body: String = firstBody,
        valid: (FeedReadAnchor) -> Boolean = { true },
    ): FeedReadAnchor {
        compose.waitUntil(8_000) {
            // Allow the production delayed save to run before reading the actual Room flow.
            shadowOf(Looper.getMainLooper()).idle()
            compose.onNodeWithText(body).fetchSemanticsNode()
            readAnchor()?.let { (id == null || it.anchorStatusId == id) && valid(it) } == true
        }
        return requireNotNull(readAnchor())
    }
}
