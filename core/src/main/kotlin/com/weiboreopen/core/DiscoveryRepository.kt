package com.weiboreopen.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface WeiboDiscovery {
    suspend fun groups(): WeiboResult<List<FeedGroup>>

    suspend fun hotSearch(): WeiboResult<List<HotSearchItem>>

    suspend fun search(
        query: String,
        page: Int = 1,
    ): WeiboResult<FeedPage>

    fun observeProfile(uid: String): Flow<UserProfile?>

    suspend fun userProfile(uid: String): WeiboResult<UserProfile>

    suspend fun userProfileDetail(uid: String): WeiboResult<UserProfileDetail>

    suspend fun userTimeline(
        uid: String,
        page: Int = 1,
        sinceId: String? = null,
        feature: UserTimelineFilter = UserTimelineFilter.All,
    ): WeiboResult<FeedPage>

    suspend fun favorites(page: Int = 1): WeiboResult<FeedPage>

    suspend fun setFollow(
        uid: String,
        follow: Boolean,
    ): WeiboWriteResult
}

internal class DiscoveryRepository(
    private val api: WeiboAjaxClient,
    private val payloads: WeiboPayloads,
) : WeiboDiscovery {
    private val profiles = MutableStateFlow(emptyMap<String, UserProfile>())
    private val profileRequests = Mutex()

    override suspend fun groups(): WeiboResult<List<FeedGroup>> =
        when (val result = api.groups().parse { groupsOrNull(it, payloads.loopbackOrigin != null) }) {
            is WeiboResult.Success -> result.value?.let { WeiboResult.Success(it) } ?: unrecognizedResponse()
            is WeiboResult.Failure -> result
        }

    override suspend fun hotSearch(): WeiboResult<List<HotSearchItem>> = api.hotSearch().parse(payloads::hotSearch)

    override suspend fun search(
        query: String,
        page: Int,
    ): WeiboResult<FeedPage> = api.search(query, page).parse(payloads::search)

    override fun observeProfile(uid: String): Flow<UserProfile?> = profiles.map { it[uid] }.distinctUntilChanged()

    override suspend fun userProfile(uid: String): WeiboResult<UserProfile> =
        withContext(Dispatchers.IO) {
            profileRequests.withLock {
                when (val result = api.userProfile(uid).parse(payloads::userProfile)) {
                    is WeiboResult.Success -> {
                        val profile = result.value ?: return@withLock unrecognizedResponse()
                        profiles.update { it + (uid to profile) }
                        WeiboResult.Success(profile)
                    }
                    is WeiboResult.Failure -> result
                }
            }
        }

    override suspend fun userProfileDetail(uid: String): WeiboResult<UserProfileDetail> =
        withContext(Dispatchers.IO) {
            when (val result = api.userProfileDetail(uid).parse { payloads.userProfileDetail(it, uid) }) {
                is WeiboResult.Success -> result.value?.let { WeiboResult.Success(it) } ?: unrecognizedResponse()
                is WeiboResult.Failure -> result
            }
        }

    override suspend fun userTimeline(
        uid: String,
        page: Int,
        sinceId: String?,
        feature: UserTimelineFilter,
    ): WeiboResult<FeedPage> =
        api.userTimeline(uid, page, sinceId, feature).parse {
            if (feature == UserTimelineFilter.All && page == 1 && sinceId == null) {
                payloads.profileFirstPage(it)
            } else {
                payloads.feed(it)
            }
        }

    override suspend fun favorites(page: Int): WeiboResult<FeedPage> = api.favorites(page).parse(payloads::favorites)

    override suspend fun setFollow(
        uid: String,
        follow: Boolean,
    ): WeiboWriteResult =
        withContext(Dispatchers.IO) {
            profileRequests.withLock {
                val before = profiles.value[uid]
                if (before != null) {
                    val updated =
                        before.copy(
                            following = follow,
                            specialFollow = if (follow) before.specialFollow else false,
                        )
                    profiles.update { it + (uid to updated) }
                }
                var confirmed = false
                try {
                    val result = payloads.writeResult(api.setFollow(uid, follow))
                    confirmed = result.success
                    result
                } finally {
                    if (!confirmed && before != null) profiles.update { it + (uid to before) }
                }
            }
        }
}
