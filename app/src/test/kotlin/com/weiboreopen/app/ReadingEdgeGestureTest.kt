package com.weiboreopen.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.weiboreopen.app.design.WeiboPullToRefreshBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingEdgeGestureTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var list: LazyListState
    private var requests = 0

    @Test
    fun topDownwardPullInReverseLayoutRefreshesOnce() {
        setTimeline()
        compose.onNodeWithTag("list").performScrollToIndex(3)
        assertPhysicalTopOrder()
        compose.onNodeWithTag("list").performTouchInput {
            swipeDown(startY = height * 0.15f, endY = height * 0.85f, durationMillis = 600)
        }
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun downwardDragAwayFromTopScrollsWithoutRefreshing() {
        setTimeline()
        compose.onNodeWithTag("list").performScrollToIndex(0)
        compose.onNodeWithTag("list").performTouchInput {
            swipeDown(startY = height * 0.25f, endY = height * 0.55f, durationMillis = 400)
        }
        compose.runOnIdle { assertEquals(0, requests) }
    }

    private fun setTimeline() {
        compose.setContent {
            val state = rememberLazyListState()
            list = state
            WeiboPullToRefreshBox(
                isRefreshing = false,
                onRefresh = { requests++ },
                modifier = Modifier.width(300.dp).height(400.dp).testTag("container"),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize().testTag("list"),
                    state = state,
                    reverseLayout = true,
                    contentPadding = PaddingValues(bottom = HomeDockPadding),
                ) {
                    item(key = "older-end", contentType = "page") {
                        Box(Modifier.fillMaxWidth().height(48.dp).testTag("older"))
                    }
                    items(listOf(1, 2, 3), key = { "post:$it" }, contentType = { "post" }) {
                        Box(Modifier.fillMaxWidth().height(160.dp).testTag("post:$it"))
                    }
                }
            }
        }
    }

    private fun assertPhysicalTopOrder() {
        val newestY =
            compose
                .onNodeWithTag("post:3")
                .fetchSemanticsNode()
                .boundsInRoot.center.y
        val middleY =
            compose
                .onNodeWithTag("post:2")
                .fetchSemanticsNode()
                .boundsInRoot.center.y
        assertTrue(newestY < middleY)
    }
}
