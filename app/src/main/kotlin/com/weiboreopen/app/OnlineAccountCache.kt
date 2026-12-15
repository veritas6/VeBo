package com.weiboreopen.app

import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.Session
import com.weiboreopen.core.WEIBO_HOME
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.userProfile

internal const val LEGACY_ACCOUNT_PLACEHOLDER = "当前账号"
internal const val DEFAULT_ACCOUNT_FALLBACK = "微博账号"

internal fun Session.loginCookie(): String? =
    cookieHeader
        .splitToSequence(';')
        .firstOrNull { it.substringBefore('=').trim() == "SUB" }
        ?.substringAfter('=', "")
        ?.trim()
        ?.takeIf(String::isNotEmpty)

internal val M0State.canReadTimeline: Boolean get() = !online || loggedIn

internal fun M0State.withoutSession(busy: Boolean): M0State =
    if (online) {
        copy(
            loggedIn = false,
            busy = busy,
            readResults = emptyList(),
            writeResults = emptyList(),
            posts = emptyList(),
            videos = emptyList(),
            captureCount = 0,
            message = null,
        )
    } else {
        copy(loggedIn = false, busy = busy, message = null)
    }

internal fun M0State.afterAccountTransition(
    online: Boolean,
    loggedIn: Boolean,
    accounts: List<AccountSummary>,
): M0State =
    if (online && !this.online) {
        copy(
            online = true,
            busy = false,
            loggedIn = loggedIn,
            accounts = accounts,
            message = null,
            readResults = emptyList(),
            writeResults = emptyList(),
            posts = emptyList(),
            videos = emptyList(),
            captureCount = 0,
        )
    } else {
        copy(
            online = online,
            busy = false,
            loggedIn = loggedIn,
            accounts = accounts,
        )
    }

internal fun isPlaceholderAccountName(name: String?): Boolean =
    name.isNullOrBlank() || name == LEGACY_ACCOUNT_PLACEHOLDER || name == DEFAULT_ACCOUNT_FALLBACK

internal fun preferredAccountDisplayName(
    resolvedName: String?,
    existingName: String?,
    uid: String?,
): String =
    when {
        !resolvedName.isNullOrBlank() -> resolvedName
        !isPlaceholderAccountName(existingName) -> requireNotNull(existingName)
        !uid.isNullOrBlank() -> "微博 $uid"
        else -> DEFAULT_ACCOUNT_FALLBACK
    }

internal fun List<AccountSummary>.canSyncProfile(
    accountId: String,
    normalizedUid: String,
): Boolean {
    val confirmedUid = firstOrNull { it.id == accountId }?.uid
    if (confirmedUid != null && confirmedUid != normalizedUid) return false
    return none { it.id != accountId && it.uid == normalizedUid }
}

internal fun needsActiveProfileSync(
    state: M0State,
    challenged: Boolean,
): Boolean {
    if (!state.online || !state.loggedIn || challenged) return false
    val active = state.accounts.firstOrNull { it.active }
    return isPlaceholderAccountName(active?.displayName) || active?.avatarUrl.isNullOrBlank()
}

internal fun createOnlineClient(
    session: Session?,
    initialChallenge: ApiResult.SessionChallenge?,
): WeiboAjaxClient = WeiboAjaxClient(WEIBO_HOME, session, initialChallenge = initialChallenge)

internal suspend fun resolveSessionUid(
    newSession: Session,
    probeOnline: Boolean,
    clientFactory: (Session?, ApiResult.SessionChallenge?) -> WeiboAjaxClient = ::createOnlineClient,
): UidProbeResult {
    if (!probeOnline) return UidProbeResult.Unavailable
    val client = clientFactory(newSession, null)
    val probe = uidProbeResultFrom(client.currentUserId())
    return if (probe is UidProbeResult.Resolved) client.probeProfile(probe) else probe
}

private suspend fun WeiboAjaxClient.probeProfile(probe: UidProbeResult.Resolved): UidProbeResult {
    val response = userProfile(probe.uid)
    val challenge = response as? ApiResult.SessionChallenge ?: sessionChallenge.value
    if (challenge != null) return UidProbeResult.Challenged(challenge, resolvedUid = probe.uid)

    val profile =
        (response as? ApiResult.Success)
            ?.payload
            ?.let { WeiboPayloads().userProfile(it) }
            ?.takeIf { it.id.isBlank() || it.id == probe.uid }
    return probe.copy(
        displayName = profile?.name?.takeIf(String::isNotBlank),
        avatarUrl = profile?.avatar?.takeIf(String::isNotBlank),
    )
}

internal suspend fun hydrateActiveAccountProfile(
    workspace: AppWorkspace,
    source: AppSource,
) {
    val expectedUid =
        source.ownUid
            ?: (source.request { source.api.currentUserId() } as? WeiboResult.Success)?.value
            ?: return
    val profile =
        (source.request { source.repository.userProfile(expectedUid) } as? WeiboResult.Success)
            ?.value
            ?.takeIf { it.id.isNotBlank() && it.id == expectedUid }
            ?: return
    workspace.model.syncActiveAccountProfile(source, profile.id, profile.name, profile.avatar)
}
