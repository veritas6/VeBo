package com.weiboreopen.app.media

import android.content.Context
import java.security.MessageDigest

private const val MAX_RECENT_CLIPS = 200
private const val CHECKPOINT_INTERVAL_MS = 5_000L

internal class VideoResume(
    context: Context,
    scope: String,
    clips: List<String?>,
) {
    private val prefs = context.getSharedPreferences("video_positions", Context.MODE_PRIVATE)
    private val keys =
        clips.mapIndexed { index, id ->
            val identity = id?.takeIf { it.isNotBlank() && clips.count { other -> other == it } == 1 } ?: "index-$index"
            MessageDigest
                .getInstance("SHA-256")
                .digest("$scope:$identity".toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    private var lastSaved = 0L

    fun position(index: Int): Long = prefs.getLong(keys[index], 0L).also { lastSaved = it }

    fun save(
        index: Int,
        position: Long,
        duration: Long,
        ended: Boolean,
        force: Boolean,
    ) {
        if (duration <= 0L) return
        val value = if (ended || position >= duration) 0L else position.coerceAtLeast(0L)
        if (!force && !ended && kotlin.math.abs(value - lastSaved) < CHECKPOINT_INTERVAL_MS) return
        val key = keys[index]
        val entries = prefs.getString("recent", "").orEmpty()
        val recent = entries.split(',').filter { it.isNotEmpty() && it != key }
        val edit = prefs.edit()
        val updated =
            if (value > 0L) {
                edit.putLong(key, value)
                listOf(key) + recent
            } else {
                edit.remove(key)
                recent
            }
        updated.drop(MAX_RECENT_CLIPS).forEach { edit.remove(it) }
        edit.putString("recent", updated.take(MAX_RECENT_CLIPS).joinToString(",")).apply()
        lastSaved = value
    }
}
