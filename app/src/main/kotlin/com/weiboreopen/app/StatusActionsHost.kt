package com.weiboreopen.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.components.StatusCardItem
import com.weiboreopen.app.ui.components.StatusMoreAction
import com.weiboreopen.app.ui.components.StatusOwnership
import com.weiboreopen.app.ui.components.StatusRemoval
import com.weiboreopen.app.ui.components.StatusShareAction
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.DELETE_RESULT_UNCONFIRMED
import com.weiboreopen.core.FailureStage
import com.weiboreopen.core.PostVisibility
import com.weiboreopen.core.RichText
import com.weiboreopen.core.Status
import com.weiboreopen.core.WRITE_RESULT_UNCONFIRMED
import com.weiboreopen.core.WeiboWriteResult
import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val businessFailurePrefix = Regex("^ok=0\\s+code=\\S+\\s*", RegexOption.IGNORE_CASE)

internal fun userFailureMessage(
    reason: String?,
    fallback: String,
): String =
    when (businessFailurePrefix.replaceFirst(reason.orEmpty().trim(), "")) {
        "网络请求失败" -> "网络连接异常，请检查网络后重试"
        "响应不是 JSON", "响应读取失败" -> "微博返回内容异常，请稍后重试"
        "需要重新登录", "登录状态已过期" -> "请恢复登录后重试"
        "接口权限受限", "没有权限", "权限不足" -> "当前账号无法进行此操作"
        "操作过于频繁", "操作太频繁", "请求过于频繁" -> "操作太频繁，请稍后重试"
        "内容不能为空" -> "请输入内容后重试"
        "内容过长" -> "请缩短内容后重试"
        DELETE_RESULT_UNCONFIRMED -> DELETE_RESULT_UNCONFIRMED
        WRITE_RESULT_UNCONFIRMED -> "发送结果待确认，请先刷新查看"
        "无法写入系统相册", "系统相册未配置" -> "无法保存到系统相册，请稍后重试"
        else -> fallback
    }

internal fun ApiResult.userFailureMessage(fallback: String): String =
    when (this) {
        is ApiResult.SessionChallenge -> "请恢复登录后重试"
        is ApiResult.Failure ->
            when (stage) {
                FailureStage.Network -> userFailureMessage("网络请求失败", fallback)
                FailureStage.Response -> userFailureMessage("响应读取失败", fallback)
                FailureStage.Http -> fallback
                else -> userFailureMessage(reason, fallback)
            }
        is ApiResult.Success -> fallback
    }

internal fun WeiboWriteResult.userFailureMessage(fallback: String): String =
    if (sessionChallenge) "请恢复登录后重试" else userFailureMessage(reason, fallback)

internal fun Context.copyPlainText(
    label: String,
    text: String,
) {
    val manager = getSystemService(ClipboardManager::class.java) ?: return
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun AppWorkspace.postOwnership(post: Status): StatusOwnership {
    if (model.source.value !== source) return StatusOwnership.Unknown
    val uid = ownUid
    return when {
        uid == null || post.author.id.isBlank() -> StatusOwnership.Unknown
        post.author.id == uid -> StatusOwnership.Own
        else -> StatusOwnership.Other
    }
}

private fun StatusMoreAction.requiredOwnership(): StatusOwnership? =
    when (this) {
        StatusMoreAction.DeleteOwnPost, is StatusMoreAction.ChangeVisibility -> StatusOwnership.Own
        StatusMoreAction.ToggleSpecialFollow,
        StatusMoreAction.BlockAuthor,
        StatusMoreAction.MuteAuthor,
        -> StatusOwnership.Other
        else -> null
    }

internal fun AppWorkspace.handleStatusMoreAction(
    post: Status,
    item: StatusCardItem,
    darkTheme: Boolean,
    action: StatusMoreAction,
) {
    if (action != StatusMoreAction.ShareSystem) moreSheetPost = null
    if (!handleShareMoreAction(post, item, darkTheme, action)) {
        handleManageMoreAction(post, action)
    }
}

internal fun AppWorkspace.handleStatusShareAction(
    post: Status,
    item: StatusCardItem,
    darkTheme: Boolean,
    action: StatusShareAction,
) {
    shareSheetPost = null
    moreSheetPost = null
    when (action) {
        StatusShareAction.CopyText ->
            readFullPostText(post) { plain ->
                context.copyPlainText("status", plain)
                notice("已复制全文")
            }
        StatusShareAction.CopyLink -> {
            val link = post.webPermalink()
            if (link == null) {
                notice("当前微博暂无可复制链接")
            } else {
                context.copyPlainText("status-link", link)
                notice("已复制链接")
            }
        }
        StatusShareAction.SaveLongImage -> exportLongImage(post, item, darkTheme)
        StatusShareAction.FastRepost -> runFastRepost(post.id)
        StatusShareAction.SystemShare -> readFullPostText(post) { sharePlainText(post, it) }
    }
}

private fun AppWorkspace.handleShareMoreAction(
    post: Status,
    item: StatusCardItem,
    darkTheme: Boolean,
    action: StatusMoreAction,
): Boolean {
    when (action) {
        StatusMoreAction.CopyText ->
            readFullPostText(post) { plain ->
                context.copyPlainText("status", plain)
                notice("已复制全文")
            }
        StatusMoreAction.ShareSystem -> shareSheetPost = post
        StatusMoreAction.SaveLongImage -> exportLongImage(post, item, darkTheme)
        StatusMoreAction.FastRepost -> runFastRepost(post.id)
        StatusMoreAction.ToggleFavorite -> toggleEngagement(post, StatusAction.Favorite)
        StatusMoreAction.ViewEditHistory -> {
            pendingEditHistoryStatusId = post.id
            navigate(AppPage.Detail(post))
        }
        else -> return false
    }
    return true
}

private fun AppWorkspace.readFullPostText(
    post: Status,
    use: (String) -> Unit,
) {
    scope.launch {
        val full =
            if (post.details.isLongText && !post.details.isLongTextExpanded) {
                (repository.detail(post.mblogId) as? com.weiboreopen.core.WeiboResult.Success)
                    ?.value
                    ?.takeIf { it.details.isLongTextExpanded || !it.details.isLongText }
            } else {
                post
            }
        if (full == null) {
            notice("暂时无法获取全文，请重试")
        } else {
            val plain = withContext(Dispatchers.Default) { RichText.plainText(full.text, full.textIsRaw) }
            use(plain)
        }
    }
}

private fun AppWorkspace.handleManageMoreAction(
    post: Status,
    action: StatusMoreAction,
) {
    val requiredOwnership = action.requiredOwnership()
    if (requiredOwnership != null && postOwnership(post) != requiredOwnership) return
    when (action) {
        StatusMoreAction.ToggleSpecialFollow -> toggleSpecialFollow(post.author.id)
        is StatusMoreAction.ChangeVisibility -> updateVisibility(post.id, action.visibility)
        StatusMoreAction.DeleteOwnPost -> deleteOwnStatus(post.id)
        StatusMoreAction.HidePost -> requestRemoval(post, StatusRemoval.Hide)
        StatusMoreAction.ToggleMuteMessages -> {
            messageFilter.toggle(post.id)
            notice(if (post.id in messageFilter.ids) "已在本机隐藏此微博相关消息" else "已恢复此微博消息")
        }
        StatusMoreAction.MuteAuthor -> requestRemoval(post, StatusRemoval.MuteAuthor)
        is StatusMoreAction.MuteSource -> {
            addRule(MuteRuleType.SOURCE, action.source)
            notice("已屏蔽来自「${action.source}」的内容")
        }
        StatusMoreAction.MuteKeyword -> requestRemoval(post, StatusRemoval.MuteKeyword)
        StatusMoreAction.BlockAuthor -> blockAuthor(post)
        else -> Unit
    }
}

private fun AppWorkspace.runFastRepost(statusId: String) {
    scope.launch {
        val result = repository.fastRepost(statusId)
        notice(if (result.success) "已一键快转" else result.userFailureMessage("快转失败，请重试"))
    }
}

private fun AppWorkspace.toggleSpecialFollow(uid: String) {
    if (uid.isBlank()) return
    scope.launch {
        val target = specialFollows[uid] != true
        val result = repository.setSpecialFollow(uid, target)
        if (result.success) {
            specialFollows[uid] = target
            notice(if (target) "已设为特别关注" else "已取消特别关注")
        } else {
            notice(result.userFailureMessage("特别关注更新失败，请重试"))
        }
    }
}

private fun AppWorkspace.updateVisibility(
    statusId: String,
    visibility: PostVisibility,
) {
    scope.launch {
        val result = repository.setStatusVisibility(statusId, visibility)
        val message =
            if (result.success) {
                "可见范围已更新为「${visibility.label}」"
            } else {
                result.userFailureMessage("修改可见范围失败，请重试")
            }
        notice(message)
    }
}

private fun AppWorkspace.deleteOwnStatus(statusId: String) {
    scope.launch {
        val result = repository.deleteStatus(statusId)
        if (result.success) {
            hidePostLocally(statusId)
            notice("已删除这条微博")
        } else {
            notice(result.userFailureMessage("删除失败，请重试"))
        }
    }
}

private fun AppWorkspace.blockAuthor(post: Status) {
    val uid = post.author.id
    if (uid.isBlank()) return
    scope.launch {
        val result = repository.setBlockUser(uid, blocked = true)
        addRule(MuteRuleType.BLOCKED_USER, uid)
        hidePostLocally(post.id)
        notice(if (result.success) "已拉黑 @${post.author.name}" else "已在本地屏蔽 @${post.author.name}")
    }
}
