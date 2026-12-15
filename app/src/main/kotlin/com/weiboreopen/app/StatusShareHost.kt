package com.weiboreopen.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.weiboreopen.core.Status

internal fun Status.webPermalink(): String? =
    if (mblogId != id && mblogId.isWebShortId() && author.id.isWebNumericId()) {
        "https://weibo.com/${author.id}/$mblogId"
    } else if (id.isWebNumericId()) {
        "https://m.weibo.cn/detail/$id"
    } else {
        null
    }

private fun String.isWebNumericId(): Boolean = isNotEmpty() && all { it in '0'..'9' }

private fun String.isWebShortId(): Boolean = isNotEmpty() && all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' }

internal fun formatPostShareText(
    post: Status,
    plain: String,
): String {
    val body = "@${post.author.name}：$plain"
    val link = post.webPermalink()
    return if (link != null && !body.contains(link)) "$body\n$link" else body
}

internal fun Context.buildShareChooserIntent(
    send: Intent,
    title: String,
): Intent =
    Intent.createChooser(send, title).apply {
        putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(ComponentName(this@buildShareChooserIntent, MainActivity::class.java)),
        )
    }

internal fun AppWorkspace.sharePlainText(
    post: Status,
    plain: String,
) {
    shareText(
        text = formatPostShareText(post, plain),
        title = "分享内容",
        previewTitle = "@${post.author.name}",
    )
}

internal fun AppWorkspace.shareText(
    text: String,
    title: String,
    previewTitle: String? = null,
) {
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
            .apply {
                if (!previewTitle.isNullOrBlank()) putExtra(Intent.EXTRA_TITLE, previewTitle)
            }
    runCatching { context.startActivity(context.buildShareChooserIntent(send, title)) }
        .onFailure { notice("没有可用的分享应用") }
}
