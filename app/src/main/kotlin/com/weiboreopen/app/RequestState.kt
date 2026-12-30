package com.weiboreopen.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.FeedPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** UI-thread confined. Only the current generation may publish or release its loading flag. */
internal class LoadSlot {
    private var generation = 0L
    private var owner: Job? = null

    fun <T> launchIn(
        scope: CoroutineScope,
        fetch: suspend () -> T,
        finish: () -> Unit,
        commit: (T) -> Unit,
    ): Job =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            run(fetch, finish, replace = true, commit = commit)
        }

    suspend fun <T> run(
        fetch: suspend () -> T,
        finish: () -> Unit,
        replace: Boolean = false,
        commit: (T) -> Unit,
    ) {
        val context = currentCoroutineContext()
        if (!replace && owner?.isActive == true) return
        val token = ++generation
        owner = context[Job]
        try {
            context.ensureActive()
            val value = fetch()
            context.ensureActive()
            if (generation == token) commit(value)
        } finally {
            if (generation == token) {
                owner = null
                finish()
            }
        }
    }
}

/** A failed refresh must never borrow the previous response's continuation. */
internal class PageState {
    var loaded by mutableStateOf(false)
        private set
    var nextPage by mutableStateOf<Int?>(null)
        private set
    var failedPage: Int? = null
        private set

    fun reset() {
        loaded = false
        nextPage = null
        failedPage = null
    }

    fun onSuccess(next: Int?) {
        loaded = true
        nextPage = next?.takeIf { it > 0 }
        failedPage = null
    }

    fun onSuccess(
        page: Int,
        response: FeedPage,
    ) = onSuccess(response.nextPage ?: (page + 1).takeIf { response.nextCursor != null })

    fun onFailure(page: Int) {
        require(page > 0)
        failedPage = page
    }

    fun loadMorePage(): Int? = nextPage.takeIf { failedPage == null }

    fun retryOrNext(): Int? = failedPage ?: if (loaded) nextPage else 1
}
