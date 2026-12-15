package com.weiboreopen.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.weiboreopen.core.SentCommentEntity
import com.weiboreopen.core.WeiboDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MyCommentPositionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun headInsertionWhileDetailCoversSecondPagePreservesKeysAndOffsets() {
        val application = RuntimeEnvironment.getApplication()
        val room = WeiboDatabase.open(application, "comment-position-test.db")
        val dao = room.sentComments()
        val expandedQuery = CompletableDeferred<Unit>()
        val covered = mutableStateOf(false)
        val owner =
            MyActivityOwner({ query, limit ->
                flow {
                    if (limit == 42) expandedQuery.await()
                    emitAll(dao.observeSearch(query, limit))
                }
            }) { error("local comments only") }
        lateinit var position: LazyListState
        try {
            runBlocking {
                for (id in 1..41) dao.upsert(comment(id))
            }
            compose.setContent {
                MaterialTheme {
                    position = rememberLazyListState()
                    LaunchedEffect(owner.commentLimit) {
                        owner.observeComments(owner.query, owner.commentLimit)
                    }
                    Box(Modifier.fillMaxWidth().height(480.dp)) {
                        MyActivityList(owner, SavedTab.Comments, position, emptyList(), {}, owner::moreComments)
                        if (covered.value) Box(Modifier.fillMaxSize())
                    }
                }
            }
            loadSecondPage(owner)
            val previousIds = compose.runOnIdle { owner.comments.map { it.id } }
            compose.runOnIdle { position.requestScrollToItem(39) }
            val before = compose.runOnIdle { visibleCommentOffsets(position) }
            assertTrue(before.size >= 2)
            assertTrue("2" in before)
            compose.runOnIdle { covered.value = true }
            runBlocking { dao.upsert(comment(42)) }
            compose.waitUntil(5_000) { owner.commentLimit == 41 && owner.loading }
            compose.runOnIdle {
                assertEquals(previousIds, owner.comments.map { it.id })
                assertTrue(owner.hasMore)
                assertEquals(before, visibleCommentOffsets(position))
            }
            expandedQuery.complete(Unit)
            compose.waitUntil(5_000) { owner.comments.size == 41 && !owner.loading }
            compose.runOnIdle { covered.value = false }
            compose.runOnIdle {
                assertEquals(listOf("42") + previousIds, owner.comments.map { it.id })
                assertTrue(owner.hasMore)
                assertEquals(before, visibleCommentOffsets(position))
            }
        } finally {
            room.close()
            application.deleteDatabase("comment-position-test.db")
        }
    }

    private fun loadSecondPage(owner: MyActivityOwner) {
        compose.waitUntil(5_000) { owner.comments.size == 20 && owner.hasMore && !owner.loading }
        compose.runOnIdle {
            owner.moreComments()
            assertEquals(40, owner.commentLimit)
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { owner.comments.size == 40 && owner.hasMore && !owner.loading }
    }

    private fun visibleCommentOffsets(position: LazyListState): Map<String, Int> =
        position.layoutInfo.visibleItemsInfo
            .filter { it.key != "feedback" }
            .associate { it.key.toString() to it.offset }

    private fun comment(id: Int) = SentCommentEntity(id.toString(), "local-post", "Local comment $id", id.toLong())
}
