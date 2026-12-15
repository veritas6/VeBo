package com.weiboreopen.app

import android.content.Context
import com.weiboreopen.core.FeedGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Presentation preferences only: never mutate server membership or order. */
internal data class GroupLayout(
    val hiddenSystemIds: Set<String> = emptySet(),
    val customOrder: List<String> = emptyList(),
) {
    fun ordered(groups: List<FeedGroup>): List<FeedGroup> {
        val systems = groups.filterNot(FeedGroup::isCustom)
        val custom = groups.filter(FeedGroup::isCustom)
        val byId = custom.associateBy(FeedGroup::id)
        val preferred = customOrder.distinct().mapNotNull(byId::get)
        val specified = preferred.mapTo(mutableSetOf(), FeedGroup::id)
        return systems + preferred + custom.filterNot { it.id in specified }
    }

    fun visible(groups: List<FeedGroup>): List<FeedGroup> =
        ordered(groups).filterNot {
            !it.isCustom && it.id in hiddenSystemIds
        }

    fun setSystemVisible(
        id: String,
        visible: Boolean,
    ): GroupLayout = copy(hiddenSystemIds = if (visible) hiddenSystemIds - id else hiddenSystemIds + id)

    fun reorder(ids: List<String>): GroupLayout = copy(customOrder = ids.distinct())
}

internal class GroupLayoutStore(
    context: Context,
    private val scope: String,
    private var snapshot: GroupLayout? = null,
) {
    private val prefs by lazy { context.getSharedPreferences("group_layout", Context.MODE_PRIVATE) }

    fun load(): GroupLayout = snapshot ?: read()

    private fun read(): GroupLayout =
        runCatching {
            val value = JSONObject(prefs.getString(scope, null).orEmpty())
            GroupLayout(value.optJSONArray("hidden").strings().toSet(), value.optJSONArray("order").strings())
        }.getOrNull() ?: GroupLayout()

    fun save(layout: GroupLayout) {
        if (snapshot != null) snapshot = layout
        val value =
            JSONObject()
                .put(
                    "hidden",
                    JSONArray(layout.hiddenSystemIds.toList()),
                ).put("order", JSONArray(layout.customOrder))
        prefs.edit().putString(scope, value.toString()).apply()
    }

    companion object {
        suspend fun loadSnapshot(
            context: Context,
            scope: String,
        ): GroupLayout = withContext(Dispatchers.IO) { GroupLayoutStore(context, scope).read() }
    }

    private fun JSONArray?.strings(): List<String> =
        if (this ==
            null
        ) {
            emptyList()
        } else {
            List(length()) { optString(it) }.filter(String::isNotBlank)
        }
}

/** Successful create responses only; never use these receipts as mutation permissions. */
internal class GroupCreationStore(
    context: Context,
    private val scope: String,
    private var snapshot: Set<String>? = null,
) {
    private val prefs by lazy { context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE) }
    private val persistent = scope != "loopback" && scope != "loopback-isolated"

    fun load(): Set<String> = snapshot ?: read()

    private fun read(): Set<String> =
        if (persistent) prefs.getStringSet(scope, emptySet()).orEmpty().toSet() else emptySet()

    fun save(ids: Set<String>) {
        if (persistent) {
            val copy = ids.toSet()
            prefs.edit().putStringSet(scope, copy).apply()
            if (snapshot != null) snapshot = copy
        }
    }

    fun clear() {
        if (!prefs.edit().remove(scope).commit()) throw IOException("Failed to clear group creation records")
        snapshot = null
    }

    companion object {
        suspend fun loadSnapshot(
            context: Context,
            scope: String,
        ): Set<String> = withContext(Dispatchers.IO) { GroupCreationStore(context, scope).read() }

        private const val PREFERENCES = "group_creation_receipts"

        fun clearAll(context: Context) {
            val cleared =
                context
                    .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            if (!cleared) throw IOException("Failed to clear group creation records")
        }
    }
}

internal fun moveGroup(
    ids: List<String>,
    from: String,
    to: String,
): List<String> {
    val source = ids.indexOf(from)
    val target = ids.indexOf(to)
    if (source < 0 || target < 0 || source == target) return ids
    return ids.toMutableList().apply { add(target, removeAt(source)) }
}
