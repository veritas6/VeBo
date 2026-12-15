package com.weiboreopen.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Account-local notification visibility; not a server receipt or notification setting. */
internal class LocalStatusMessageFilter(
    context: Context,
    private val account: String,
    snapshot: Set<String>,
    private val onEmpty: () -> Unit = {},
) {
    constructor(
        context: Context,
        account: String,
        onEmpty: () -> Unit = {},
    ) : this(context, account, read(context, account), onEmpty)

    private val prefs by lazy { context.getSharedPreferences("local_status_message_filter", Context.MODE_PRIVATE) }
    var ids by mutableStateOf(snapshot)
        private set

    fun toggle(id: String) {
        if (id.isBlank()) return
        ids = if (id in ids) ids - id else ids + id
        prefs.edit().putStringSet(account, ids).apply()
        if (ids.isEmpty()) onEmpty()
    }

    companion object {
        suspend fun loadSnapshot(
            context: Context,
            account: String,
        ): Set<String> = withContext(Dispatchers.IO) { read(context, account) }

        private fun read(
            context: Context,
            account: String,
        ): Set<String> {
            val prefs = context.getSharedPreferences("local_status_message_filter", Context.MODE_PRIVATE)
            return prefs.getStringSet(account, emptySet()).orEmpty().toSet()
        }
    }
}
