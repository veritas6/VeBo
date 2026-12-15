package com.weiboreopen.app.ui.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.weiboreopen.app.moveGroup
import kotlin.math.abs

/** Local, staged order. Drag lifecycle never invokes the network. */
internal class GroupOrderEditor(
    initial: List<String>,
) {
    var ids by mutableStateOf(initial)
        private set
    private var baseline by mutableStateOf(initial)
    var draggingId by mutableStateOf<String?>(null)
        private set
    var offsetPx by mutableFloatStateOf(0f)
        private set
    val dirty get() = ids != baseline

    fun reconcile(current: List<String>) {
        val kept = ids.filter { it in current }
        ids = kept + current.filterNot { it in kept }
        baseline = current
    }

    fun start(id: String) {
        draggingId = id
        offsetPx = 0f
    }

    fun drag(
        delta: Float,
        rowHeight: Float,
    ) {
        val id = draggingId ?: return
        if (rowHeight <= 0f) return
        val direction = if (delta >= 0f) 1 else -1
        offsetPx += delta
        while (abs(offsetPx) >= rowHeight / 2f && offsetPx * direction > 0) {
            if (!move(id, direction)) {
                offsetPx = 0f
                break
            }
            offsetPx -= direction * rowHeight
        }
    }

    fun move(
        id: String,
        direction: Int,
    ): Boolean {
        val index = ids.indexOf(id)
        val target = ids.getOrNull(index + direction)
        if (index < 0 || target == null) return false
        ids = moveGroup(ids, id, target)
        return true
    }

    fun end() {
        draggingId = null
        offsetPx = 0f
    }
}
