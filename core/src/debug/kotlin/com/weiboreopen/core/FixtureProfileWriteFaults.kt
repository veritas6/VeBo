package com.weiboreopen.core

import java.util.concurrent.atomic.AtomicReference

internal class FixtureProfileWriteFaults(
    private val report: (String) -> Unit,
) {
    private val pending = AtomicReference<Operation?>(null)

    @Volatile
    private var observed: Operation? = null

    fun configure(kind: String?) {
        val operation = Operation.entries.firstOrNull { it.kind == kind }
        observed = operation
        pending.set(operation)
    }

    fun reject(path: String): Boolean {
        val operation = pending.get() ?: return false
        val rejected = operation.matches(path) && pending.compareAndSet(operation, null)
        if (rejected) report("profile_write=${operation.label(path)}:rejected")
        return rejected
    }

    fun accepted(path: String) {
        observed?.takeIf { it.matches(path) }?.let { report("profile_write=${it.label(path)}:accepted") }
    }

    private enum class Operation(
        val kind: String,
        val path: String,
    ) {
        Follow("follow", "/ajax/friendships/create"),
        Special("special-follow", "/ajax/friendships/specialAdd"),
        Repost("repost", "/ajax/statuses/repost"),
        ;

        fun matches(candidate: String): Boolean =
            path == candidate ||
                (this == Follow && candidate == "/ajax/friendships/destory") ||
                (this == Special && candidate == "/ajax/friendships/specialDestory")

        fun label(candidate: String): String = if (candidate == "/ajax/friendships/destory") "unfollow" else kind
    }
}
