package com.weiboreopen.app

import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun AppWorkspace.isSpecialFollow(
    uid: String,
    observed: Boolean? = null,
): Boolean = specialFollows[uid] ?: (observed == true)

internal fun AppWorkspace.syncObservedProfileSpecialFollow(
    uid: String,
    following: Boolean?,
    specialFollow: Boolean?,
) {
    if (uid in pendingSpecialFollows) return
    when {
        following == false -> specialFollows[uid] = false
        specialFollow != null -> specialFollows[uid] = specialFollow
    }
}

internal fun AppWorkspace.setSpecialFollow(
    uid: String,
    enabled: Boolean,
) {
    if (uid.isBlank() || !pendingSpecialFollows.add(uid)) return
    scope.launch {
        try {
            val result = repository.setSpecialFollow(uid, enabled)
            if (result.success) {
                specialFollows[uid] = enabled
                profilePages.values.forEach { it.confirmedSpecialFollow(uid, enabled) }
                notice(if (enabled) "已设为特别关注" else "已取消特别关注")
            } else {
                notice(result.userFailureMessage("特别关注更新失败，请重试"))
            }
        } finally {
            pendingSpecialFollows.remove(uid)
        }
    }
}

internal fun AppWorkspace.isUserBlocked(
    uid: String,
    observed: Boolean? = null,
): Boolean = blockedUsers[uid] ?: (observed == true)

internal fun AppWorkspace.syncObservedProfileBlock(
    uid: String,
    blocked: Boolean?,
) {
    if (uid in pendingBlocks || blocked == null) return
    blockedUsers[uid] = blocked
}

internal fun AppWorkspace.setUserBlocked(
    uid: String,
    name: String?,
    blocked: Boolean,
    onConfirmed: (() -> Unit)? = null,
) {
    if (uid.isBlank() || pendingBlocks.putIfAbsent(uid, true) != null) return
    val label = name?.takeIf(String::isNotBlank)?.let { " @$it" }.orEmpty()
    scope.launch {
        try {
            val result = repository.setBlockUser(uid, blocked = blocked)
            if (result.success) {
                confirmUserBlock(uid, blocked)
                onConfirmed?.invoke()
                notice(if (blocked) "已拉黑$label" else "已解除拉黑$label")
            } else {
                val fallback = if (blocked) "拉黑失败，请重试" else "解除拉黑失败，请重试"
                notice(result.userFailureMessage(fallback))
            }
        } finally {
            pendingBlocks.remove(uid)
        }
    }
}

private suspend fun AppWorkspace.confirmUserBlock(
    uid: String,
    blocked: Boolean,
) {
    blockedUsers[uid] = blocked
    if (blocked) {
        confirmRelationFollow(uid, false)
        addRule(MuteRuleType.BLOCKED_USER, uid)
    } else {
        repository
            .observeMuteRules()
            .first()
            .filter { it.type == MuteRuleType.BLOCKED_USER && it.pattern.equals(uid, ignoreCase = true) }
            .forEach { repository.deleteMuteRule(it.id) }
    }
    profilePages.values.forEach { it.confirmedBlock(uid, blocked) }
}
