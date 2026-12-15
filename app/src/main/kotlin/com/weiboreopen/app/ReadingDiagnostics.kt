package com.weiboreopen.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

internal val LocalReadingDiagnostics = staticCompositionLocalOf<ReadingDiagnostics?> { null }

internal enum class ReadingPositionOperation {
    InitialRestore,
    HomeRetap,
    OrderScrollTo,
    OrderScrollBy,
    OrderConsumed,
    AnchorSave,
    Slider,
}

/** Optional observer; never controls scrolling or waits in the restore path. */
internal interface ReadingDiagnostics {
    val scopedHeldNeighbor: String? get() = null
    val timelineInput: Modifier get() = Modifier

    fun before(
        list: LazyListState,
        anchor: OrderSwitchAnchor,
    )

    fun restored(
        list: LazyListState,
        index: Int,
        anchor: OrderSwitchAnchor,
        requested: Int,
        consumed: Float,
    )

    fun positionOperation(
        list: LazyListState,
        operation: ReadingPositionOperation,
    ) = Unit

    suspend fun observe(list: LazyListState)

    fun stop()
}
