package com.weiboreopen.app

import java.util.concurrent.atomic.AtomicBoolean

/** Only the first Activity entry in a process can be a normal cold launcher entry. */
internal class StartupEntry {
    private val entered = AtomicBoolean(false)

    fun claim(normalLauncher: Boolean): Boolean = entered.compareAndSet(false, true) && normalLauncher
}

internal val processStartupEntry = StartupEntry()

/** A refresh ticket is valid only for the initial readable source of that entry. */
internal class StartupRefresh<T : Any> {
    private var initial: T? = null
    private var armed = false

    fun arm(
        source: T,
        enabled: Boolean,
    ) {
        if (armed) return
        armed = true
        initial = source.takeIf { enabled }
    }

    fun consume(source: T): Boolean {
        val matches = initial === source
        initial = null
        return matches
    }

    fun cancel() {
        initial = null
        armed = true
    }
}
