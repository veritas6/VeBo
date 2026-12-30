package com.weiboreopen.app

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performScrollToNode

internal fun ComposeTestRule.awaitText(
    text: String,
    substring: Boolean = false,
    timeoutMillis: Long = 5_000,
    settle: Boolean = false,
    beforePoll: () -> Unit = {},
    onTimeout: (String, ComposeTimeoutException) -> Unit = { _, _ -> },
) {
    try {
        waitUntil(timeoutMillis) {
            beforePoll()
            onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
    } catch (failure: ComposeTimeoutException) {
        onTimeout(text, failure)
        throw failure
    }
    if (settle) waitForIdle()
}

internal fun ComposeTestRule.awaitScrollTo(
    container: SemanticsMatcher,
    text: String,
) {
    val target = hasText(text, substring = true)
    var missing: AssertionError? = null
    try {
        waitUntil(5_000) {
            onAllNodes(container).fetchSemanticsNodes().isNotEmpty() &&
                scrollAttempt({ missing = it }) { onNode(container).performScrollToNode(target) }
        }
    } catch (failure: ComposeTimeoutException) {
        missing?.let(failure::addSuppressed)
        throw failure
    }
}

internal fun scrollAttempt(
    onMissing: (AssertionError) -> Unit = {},
    action: () -> Unit,
): Boolean =
    try {
        action()
        true
    } catch (failure: AssertionError) {
        // Compose 1.9.4 performScrollToNode reports an exhausted search with this prefix.
        if (failure.message?.startsWith("No node found that matches ") != true) throw failure
        onMissing(failure)
        false
    }
