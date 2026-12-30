package com.weiboreopen.app.ui.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.app.LoadSlot
import com.weiboreopen.app.PageState
import com.weiboreopen.core.FeedPage
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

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
    private val pages = PageState()
    private val load = LoadSlot()
    private var request: Job? = null

    fun submit(
        uid: String,
        term: String,
    ) {
        clear()
        query = term.trim()
        if (query.isEmpty()) return
        author = uid
        loadMore()
    }

    fun clear() {
        request?.cancel()
        author = null
        query = ""
        pages.reset()
        timeline = ProfileTimelineUiState()
    }

    fun loadMore() {
        val uid = author ?: return
        val page = pages.retryOrNext() ?: return
        if (!timeline.loading) requestPage(uid, page)
    }

    private fun requestPage(
        uid: String,
        page: Int,
    ) {
        val term = query
        timeline = timeline.copy(loading = true, error = null)
        request =
            load.launchIn(
                scope,
                fetch = { fetch(uid, term, page) },
                finish = { timeline = timeline.copy(loading = false) },
            ) { result ->
                timeline =
                    when (result) {
                        is WeiboResult.Success -> {
                            val response = result.value
                            pages.onSuccess(page, response)
                            ProfileTimelineUiState(
                                items = (timeline.items + response.visiblePosts).distinctBy { it.id },
                                hasMore = pages.nextPage != null,
                            )
                        }
                        is WeiboResult.Failure -> {
                            pages.onFailure(page)
                            timeline.copy(loading = false, error = "暂时无法搜索主页微博")
                        }
                    }
            }
    }
}
