package com.weiboreopen.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.core.UserPage
import com.weiboreopen.core.UserProfile
import com.weiboreopen.core.WeiboResult
import kotlinx.coroutines.launch

internal class RelationListOwner(
    private val app: AppWorkspace,
    private val route: AppPage.Relations,
) {
    val position = LazyListState()
    var users by mutableStateOf(emptyList<UserProfile>())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private val pages = PageState()
    private val pageLoad = LoadSlot()
    val nextPage get() = if (pages.loaded) pages.nextPage else 1
    var refreshRequired by mutableStateOf(false)
        private set
    private var prefixDirty = false
    private var boundaryStart: Int? = null
    private var membershipRevision = 0
    private val pendingFollows = mutableSetOf<String>()
    private val followsDuringRead = mutableMapOf<String, Boolean>()

    fun ensureLoaded() {
        if (!pages.loaded && error == null) loadNext()
    }

    fun loadNext() {
        if (refreshRequired) return
        val page = pages.retryOrNext() ?: return
        requestPage(page, prefixDirty && page > 1)
    }

    fun refresh() = requestPage(1, false)

    private fun requestPage(
        page: Int,
        rebase: Boolean,
    ) {
        if (loading) return
        val revision = membershipRevision
        val previous = users
        val start = boundaryStart
        loading = true
        error = null
        pageLoad.launchIn(
            app.scope,
            fetch = { if (rebase) readBoundary(page, previous, start) else readWindow(page, previous) },
            finish = {
                followsDuringRead.clear()
                loading = false
            },
        ) { result ->
            if (revision != membershipRevision) return@launchIn
            when (result) {
                null -> refreshRequired = true
                is WeiboResult.Success -> {
                    users = mergeConfirmedFollows(result.value.users)
                    pages.onSuccess(result.value.nextPage)
                    boundaryStart = result.value.boundaryStart
                    prefixDirty = false
                    refreshRequired = false
                }
                is WeiboResult.Failure -> {
                    pages.onFailure(page)
                    error = "暂时无法读取用户列表"
                }
            }
        }
    }

    private fun mergeConfirmedFollows(rows: List<UserProfile>): List<UserProfile> =
        if (followsDuringRead.isEmpty()) {
            rows
        } else {
            rows.map { user ->
                followsDuringRead[user.id]?.let { user.copy(following = it) } ?: user
            }
        }

    private suspend fun readPage(page: Int): WeiboResult<UserPage> =
        if (route.followers) {
            app.repository.userFollowers(route.uid, page)
        } else {
            app.repository.userFriends(route.uid, page)
        }

    private data class Window(
        val users: List<UserProfile>,
        val nextPage: Int?,
        val boundaryStart: Int?,
    )

    private suspend fun readWindow(
        page: Int,
        previous: List<UserProfile>,
    ): WeiboResult<Window> =
        when (val result = readPage(page)) {
            is WeiboResult.Failure -> result
            is WeiboResult.Success -> {
                val prefix = if (page == 1) emptyList() else previous
                val combined = prefix + result.value.users
                val unique = combined.distinctBy(UserProfile::id)
                val start = prefix.size.takeIf { unique.size == combined.size && result.value.nextPage == page + 1 }
                WeiboResult.Success(Window(unique, result.value.nextPage, start))
            }
        }

    /** The last loaded page overlaps the cached suffix after one confirmed removal. */
    private suspend fun readBoundary(
        page: Int,
        previous: List<UserProfile>,
        start: Int?,
    ): WeiboResult<Window>? {
        requireNotNull(start)
        return when (val boundary = readPage(page - 1)) {
            is WeiboResult.Failure -> boundary
            is WeiboResult.Success -> appendBoundary(page, previous, start, boundary.value)
        }
    }

    private suspend fun appendBoundary(
        page: Int,
        previous: List<UserProfile>,
        start: Int,
        value: UserPage,
    ): WeiboResult<Window>? {
        val suffix = previous.drop(start).map(UserProfile::id)
        val matches =
            suffix.isNotEmpty() &&
                value.users.size == suffix.size + 1 &&
                value.users.take(suffix.size).map(UserProfile::id) == suffix
        val prefix = previous.take(start) + value.users
        val contiguous = value.nextPage == page && prefix.distinctBy(UserProfile::id).size == prefix.size
        if (!matches || !contiguous) return null
        return when (val next = readPage(page)) {
            is WeiboResult.Failure -> next
            is WeiboResult.Success -> {
                val combined = prefix + next.value.users
                val unique = combined.distinctBy(UserProfile::id)
                if (unique.size != combined.size) {
                    null
                } else {
                    val nextStart = prefix.size.takeIf { next.value.nextPage == page + 1 }
                    WeiboResult.Success(Window(unique, next.value.nextPage, nextStart))
                }
            }
        }
    }

    fun toggleFollow(
        uid: String,
        follow: Boolean,
    ) {
        if (!pendingFollows.add(uid)) return
        app.scope.launch {
            try {
                val result = app.repository.setFollow(uid, follow)
                if (result.success) {
                    app.confirmRelationFollow(uid, follow)
                } else {
                    app.notice(result.userFailureMessage("关注状态更新失败，请重试"))
                }
            } finally {
                pendingFollows.remove(uid)
            }
        }
    }

    fun confirmedFollow(
        uid: String,
        follow: Boolean,
    ) {
        val ownFollowing = !route.followers && route.uid == app.ownUid
        if (loading) followsDuringRead[uid] = follow
        if (ownFollowing) invalidateMembership(uid, follow)
        users =
            if (!follow && ownFollowing) {
                users.filterNot { it.id == uid }
            } else {
                users.map { if (it.id == uid) it.copy(following = follow) else it }
            }
    }

    private fun invalidateMembership(
        uid: String,
        follow: Boolean,
    ) {
        membershipRevision++
        if (pages.loaded) {
            val knownRemoval = !follow && users.any { it.id == uid }
            val safeBoundary = boundaryStart != null && !prefixDirty && !refreshRequired
            if (knownRemoval && nextPage != null && safeBoundary) {
                prefixDirty = true
            } else if (!knownRemoval || nextPage != null) {
                refreshRequired = true
            }
        }
    }
}
