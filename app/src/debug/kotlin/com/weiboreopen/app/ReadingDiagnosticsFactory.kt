package com.weiboreopen.app

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile

internal val Intent.readingDiagnostics: ReadingDiagnostics?
    get() {
        if (!BuildConfig.DEBUG) return null
        val isolated = getBooleanExtra("loopback", false) && getBooleanExtra("isolated_loopback", false)
        val storageId = getStringExtra("fixture_storage_id")
        if (getStringExtra("fixture_fail_once") == "image-request-observation") {
            return if (persistentFixtureScope(isolated, storageId) != null) ImageTrialScrollDiagnostics() else null
        }
        if (!getBooleanExtra("reading_geometry_once", false)) return null
        removeExtra("reading_geometry_once")
        val readingBc = getBooleanExtra("fixture_reading_bc", false)
        if (readingBc && !isolated) return null
        val heldNeighbor =
            readingBc &&
                isolated &&
                getStringExtra("fixture_fail_once") == "reading-neighbor-held" &&
                !getBooleanExtra("fixture_reading_time_order", false)
        val scopedHeld = storageId?.let { persistentFixtureScope(isolated, it) }.takeIf { heldNeighbor }
        if (heldNeighbor && storageId != null && scopedHeld == null) return null
        return GeometryDiagnostics(
            startInReverse = readingBc && !heldNeighbor,
            heldNeighbor = heldNeighbor,
            scopedHeldNeighbor = scopedHeld,
        )
    }

private const val GEOMETRY_QUIET_MS = 350L

internal class GeometryDiagnostics(
    private val emit: (String) -> Unit = { Log.d("WeiboGeometry", it) },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val startInReverse: Boolean = false,
    private val traceEmit: ((String) -> Unit)? = if (startInReverse) ({ Log.d("WeiboGeometryTrace", it) }) else null,
    private val heldNeighbor: Boolean = false,
    override val scopedHeldNeighbor: String? = null,
) : ReadingDiagnostics {
    private val origin = clock()
    private var count = 0
    private val active = MutableStateFlow(true)
    private var initialDirection: Boolean? = null
    private val pending = MutableStateFlow<PendingGeometry?>(null)
    private var tracing: PendingGeometry? = null
    private var lastTraceLayout: androidx.compose.foundation.lazy.LazyListLayoutInfo? = null
    private var traceLayoutSequence = 0
    private var lastNeighborGeometry: String? = null

    override fun before(
        list: LazyListState,
        anchor: OrderSwitchAnchor,
    ) {
        val layout = list.layoutInfo
        val first = initialDirection
        val preparingReverse = startInReverse && first == null && !layout.reverseLayout
        if (!active.value || preparingReverse) return
        if (pending.value != null || count >= 2 || first == layout.reverseLayout) {
            stop()
            return
        }
        if (first == null) initialDirection = layout.reverseLayout
        count++
        val item = layout.visibleItemsInfo.firstOrNull { it.key == "post:${anchor.statusId}" }
        val target = item?.index ?: -1
        val sample = PendingGeometry(count, anchor, target)
        tracing = sample.takeIf { traceEmit != null }
        traceLayout("before", list)
        record("before", sample, geometry(list, sample), 0, 0f)
    }

    override fun restored(
        list: LazyListState,
        index: Int,
        anchor: OrderSwitchAnchor,
        requested: Int,
        consumed: Float,
    ) {
        if (!active.value || count !in 1..2) return
        val sample = PendingGeometry(count, anchor, index)
        tracing = sample.takeIf { traceEmit != null }
        traceLayout("restored", list)
        record("restored", sample, geometry(list, sample), requested, consumed)
        pending.value = sample
    }

    override fun positionOperation(
        list: LazyListState,
        operation: ReadingPositionOperation,
    ) = traceLayout(operation.name, list)

    private fun traceLayout(
        phase: String,
        list: LazyListState,
    ) {
        val logger = traceEmit ?: return
        val sample = tracing ?: return
        // Stop clears tracing; only the explicit isolated B/C trial enables this observer.
        val layout = list.layoutInfo
        if (lastTraceLayout !== layout) {
            traceLayoutSequence++
            lastTraceLayout = layout
        }
        val target = layout.visibleItemsInfo.firstOrNull { it.key == "post:${sample.anchor.statusId}" }
        val reference = target?.index ?: sample.index
        val targetTop = target?.let(layout::physicalTop)
        val items =
            layout.visibleItemsInfo.joinToString(";") { item ->
                val kind = if (item.key.toString().startsWith("post:")) "p" else "m"
                val top = layout.physicalTop(item)
                val side =
                    when {
                        targetTop == null -> "unknown"
                        top < targetTop -> "above"
                        top > targetTop -> "below"
                        else -> "same"
                    }
                "${item.index - reference}:$kind:$side:$top:${item.size}"
            }
        logger(
            "seq=${sample.sequence} phase=$phase ms=${clock() - origin} layout_seq=$traceLayoutSequence " +
                "reverse=${layout.reverseLayout} target_visible=${target != null} target_top=$targetTop " +
                "first_rel=${list.firstVisibleItemIndex - reference} " +
                "first_offset=${list.firstVisibleItemScrollOffset} total=${layout.totalItemsCount} " +
                "scrolling=${list.isScrollInProgress} items=$items",
        )
    }

    override suspend fun observe(list: LazyListState) {
        combine(pending, snapshotFlow { list.layoutInfo to list.isScrollInProgress }, active) { sample, _, running ->
            running to sample?.let { it to geometry(list, it) }
        }.takeWhile { it.first }
            .collectLatest { (_, pair) ->
                if (heldNeighbor) reportNeighborGeometry(list)
                if (pair != null) traceLayout("layout", list)
                if (pair != null && !pair.second.scrolling) {
                    delay(GEOMETRY_QUIET_MS)
                    val (sample, state) = pair
                    if (active.value && pending.value == sample && geometry(list, sample) == state) {
                        record("stable", sample, state, 0, 0f)
                        traceLayout("stable", list)
                        tracing = null
                        pending.value = null
                        if (sample.sequence == 2) stop()
                    }
                }
            }
    }

    private fun reportNeighborGeometry(list: LazyListState) {
        val layout = list.layoutInfo
        val neighbor = layout.visibleItemsInfo.firstOrNull { it.key == "post:8103" } ?: return
        val target = layout.visibleItemsInfo.firstOrNull { it.key == "post:8104" }
        val geometry =
            "reverse=${layout.reverseLayout} neighbor_height=${neighbor.size} " +
                "neighbor_top=${layout.physicalTop(neighbor)} target_top=${target?.let(layout::physicalTop)}"
        if (geometry != lastNeighborGeometry) {
            lastNeighborGeometry = geometry
            emit("reading_neighbor_layout $geometry ms=${clock() - origin}")
        }
    }

    override fun stop() {
        active.value = false
        tracing = null
        lastTraceLayout = null
        pending.value = null
    }

    private fun record(
        phase: String,
        sample: PendingGeometry,
        state: GeometrySample,
        requested: Int,
        consumed: Float,
    ) {
        emit(
            "seq=${sample.sequence} phase=$phase ms=${clock() - origin} reverse=${state.reverse} " +
                "same_card=${state.sameCard} index_match=${state.indexMatch} " +
                "target_top_px=${sample.anchor.physicalTop} " +
                "top_px=${state.top} card_height_px=${state.cardHeight} viewport_px=${state.viewport} " +
                "before_padding_px=${state.beforePadding} after_padding_px=${state.afterPadding} " +
                "start_offset_px=${state.startOffset} end_offset_px=${state.endOffset} " +
                "can_backward=${state.backward} can_forward=${state.forward} scrolling=${state.scrolling} " +
                "requested_px=$requested consumed_px=$consumed",
        )
    }
}

private data class PendingGeometry(
    val sequence: Int,
    val anchor: OrderSwitchAnchor,
    val index: Int,
)

private data class GeometrySample(
    val reverse: Boolean,
    val sameCard: Boolean,
    val indexMatch: Boolean,
    val top: Int?,
    val cardHeight: Int?,
    val viewport: Int,
    val beforePadding: Int,
    val afterPadding: Int,
    val startOffset: Int,
    val endOffset: Int,
    val backward: Boolean,
    val forward: Boolean,
    val scrolling: Boolean,
)

private fun geometry(
    list: LazyListState,
    sample: PendingGeometry,
): GeometrySample {
    val layout = list.layoutInfo
    val item = layout.visibleItemsInfo.firstOrNull { it.key == "post:${sample.anchor.statusId}" }
    val top = item?.let(layout::physicalTop)
    return GeometrySample(
        layout.reverseLayout,
        item != null,
        item?.index == sample.index,
        top,
        item?.size,
        layout.viewportSize.height,
        layout.beforeContentPadding,
        layout.afterContentPadding,
        layout.viewportStartOffset,
        layout.viewportEndOffset,
        list.canScrollBackward,
        list.canScrollForward,
        list.isScrollInProgress,
    )
}
