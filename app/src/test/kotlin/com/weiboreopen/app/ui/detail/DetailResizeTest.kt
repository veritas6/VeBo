package com.weiboreopen.app.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp")
class DetailResizeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun shrinkingForKeyboardFollowsOnlyAReaderAtTheEnd() {
        val height = mutableStateOf(560.dp)
        val list = LazyListState()
        compose.setContent {
            RetainDetailTailOnResize(list)
            LazyColumn(Modifier.height(height.value), state = list) {
                items(30, key = { it }, contentType = { "comment" }) {
                    Box(Modifier.fillMaxWidth().height(72.dp))
                }
            }
        }
        compose.runOnIdle { list.requestScrollToItem(8, 11) }
        compose.runOnIdle { height.value = 300.dp }
        compose.runOnIdle {
            assertEquals(8, list.firstVisibleItemIndex)
            assertEquals(11, list.firstVisibleItemScrollOffset)
            assertTrue(list.canScrollForward)
            height.value = 560.dp
        }
        compose.runOnIdle { list.requestScrollToItem(29) }
        compose.runOnIdle {
            assertFalse(list.canScrollForward)
            height.value = 300.dp
        }
        compose.runOnIdle {
            assertFalse(list.canScrollForward)
            val last = list.layoutInfo.visibleItemsInfo.last()
            assertEquals(29, last.index)
        }
    }
}
