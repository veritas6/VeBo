package com.weiboreopen.app.ui.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.FeedPage
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One active author/query. A cancelled request can never publish into a newer search. */
internal class ProfileSearchPager(
    private val scope: CoroutineScope,
    private val fetch: suspend (String, String, Int) -> WeiboResult<FeedPage>,
) {
    var query by mutableStateOf("")
        private set
    var timeline by mutableStateOf(ProfileTimelineUiState())
        private set
    private var author: String? = null
    private var nextPage: Int? = null
    private var generation = 0L
    private var request: Job? = null

    fun submit(
        uid: String,
        term: String,
    ) {
        clear()
        query = term.trim()
        if (query.isEmpty()) return
        author = uid
        nextPage = 1
        loadMore()
    }

    fun clear() {
        generation++
        request?.cancel()
        author = null
        query = ""
        nextPage = null
        timeline = ProfileTimelineUiState()
    }

    fun loadMore() {
        val uid = author ?: return
        val page = nextPage ?: return
        if (!timeline.loading) requestPage(uid, page)
    }

    private fun requestPage(
        uid: String,
        page: Int,
    ) {
        val term = query
        val token = generation
        timeline = timeline.copy(loading = true, error = null)
        request =
            scope.launch {
                val result = fetch(uid, term, page)
                if (token != generation) return@launch
                timeline =
                    when (result) {
                        is WeiboResult.Success -> {
                            val response = result.value
                            nextPage = response.nextPage ?: (page + 1).takeIf { response.nextCursor != null }
                            ProfileTimelineUiState(
                                items = (timeline.items + response.visiblePosts).distinctBy { it.id },
                                hasMore = nextPage != null,
                            )
                        }
                        is WeiboResult.Failure -> timeline.copy(loading = false, error = "暂时无法搜索主页微博")
                    }
            }
    }
}
