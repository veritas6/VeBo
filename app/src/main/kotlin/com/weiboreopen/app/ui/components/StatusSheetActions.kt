package com.weiboreopen.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.weiboreopen.app.design.Motion
import com.weiboreopen.app.design.rememberReducedMotion

internal class StatusSheetActions(
    val onMore: (StatusMoreAction) -> Unit,
    val onShare: (StatusShareAction) -> Unit,
    val onDismiss: () -> Unit,
    val onBack: () -> Unit = onDismiss,
)

// A second accessibility or pointer activation may arrive before recomposition.
private class SheetDispatch {
    private var sent = false

    fun once(action: () -> Unit) {
        if (sent) return
        sent = true
        action()
    }
}

@Composable
internal fun StatusSheetHost(
    item: StatusCardItem,
    capabilities: StatusMoreCapabilities,
    permalink: String?,
    sharing: Boolean,
    actions: StatusSheetActions,
) {
    val reduced = rememberReducedMotion()
    val dispatch = remember(sharing) { SheetDispatch() }
    StatusSheetFrame(actions.onDismiss) {
        val transition = updateTransition(sharing, label = "Status sheet")
        val fade =
            if (reduced) {
                androidx.compose.animation.core
                    .snap<Float>()
            } else {
                Motion.FadeFast
            }
        transition.AnimatedContent(
            transitionSpec = {
                (fadeIn(fade) togetherWith fadeOut(fade)).using(
                    SizeTransform { _, _ -> Motion.springOrSnap(Motion.Standard, reduced) },
                )
            },
        ) { share ->
            val enabled = share == sharing && transition.currentState == sharing
            Box(if (enabled) Modifier else Modifier.blockSheetInput()) {
                if (share) {
                    StatusShareContent(
                        item,
                        permalink,
                        onAction = { if (enabled) dispatch.once { actions.onShare(it) } },
                        onDismiss = { if (enabled) dispatch.once(actions.onDismiss) },
                        canGenerateLongImage = capabilities.canGenerateLongImage,
                        onBack = { if (enabled) dispatch.once(actions.onBack) },
                    )
                } else {
                    StatusMoreContent(item, capabilities) {
                        if (enabled) dispatch.once { actions.onMore(it) }
                    }
                }
            }
        }
    }
}

private fun Modifier.blockSheetInput() =
    clearAndSetSemantics {}.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }
