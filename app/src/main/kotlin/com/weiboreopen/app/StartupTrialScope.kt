package com.weiboreopen.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

internal class StartupTrialScope {
    private var scope: String? = null
    val active get() = scope != null

    fun configure(
        options: FixtureReadOptions,
        storageScope: String?,
    ) {
        if (options.startupTrial) {
            check(!options.accountTrial)
            scope = checkNotNull(storageScope)
        }
    }

    fun preferenceName(base: String): String = scope?.let { "$base-$it" } ?: base

    fun preferenceContext(context: Context): Context =
        if (!active) {
            context
        } else {
            object : ContextWrapper(context) {
                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = super.getSharedPreferences(preferenceName(name), mode)
            }
        }
}
