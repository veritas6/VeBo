package com.weiboreopen.app

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.edit
import com.weiboreopen.core.CommunityPromptPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.time.LocalDate

internal class CommunityPromptStore(
    private val context: Context,
) {
    private val preferences by lazy { context.getSharedPreferences("community_prompt", Context.MODE_PRIVATE) }
    private val eligible = MutableStateFlow(false)
    val available = eligible.asStateFlow()
    private val lock = Any()

    suspend fun foreground() =
        withContext(Dispatchers.IO) {
            val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            record(LocalDate.now(), System.currentTimeMillis() - info.firstInstallTime)
        }

    internal fun record(
        date: LocalDate,
        age: Long,
    ) {
        synchronized(lock) {
            if (preferences.getBoolean("dismissed", false)) return
            val previous =
                CommunityPromptPolicy(
                    preferences.getInt("days", 0),
                    preferences.getString("last_day", null)?.let { LocalDate.parse(it) },
                )
            val next = previous.foreground(date)
            if (next != previous) {
                preferences.edit {
                    putInt("days", next.activeDays)
                    putString("last_day", date.toString())
                }
            }
            eligible.value = next.eligible(loggedIn = true, installationAgeMs = age)
        }
    }

    fun dismiss() {
        synchronized(lock) {
            eligible.value = false
            preferences.edit { putBoolean("dismissed", true) }
        }
    }
}
