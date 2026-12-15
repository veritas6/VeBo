package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.accountDatabaseName
import java.io.IOException

/** A durable intent records scope identities only, never session data. */
internal class AccountRemovalJournal(
    private val app: Application,
    private val sessionStore: SessionStore,
    private val cleanup: suspend (String) -> Unit,
    trialScope: String? = null,
    private val cleanupShares: suspend (Set<String>) -> Unit = {},
) {
    private val preferences =
        app.getSharedPreferences(
            "pending_account_removal${trialScope?.let { "-$it" }.orEmpty()}",
            0,
        )

    fun record(
        ids: Set<String>,
        unboundShares: Set<String> = emptySet(),
        clearLegacy: Boolean = false,
    ) {
        val edit = preferences.edit()
        edit.putStringSet("ids", ids.toSet())
        edit.putStringSet("shares", unboundShares.toSet())
        edit.putBoolean("legacy", clearLegacy)
        if (!edit.commit()) throw IOException("Failed to record account removal intent")
    }

    /** Returns the confirmed absent subset. No removal of an enrolled identity is retried. */
    suspend fun recover(): Set<String> {
        val targets = preferences.getStringSet("ids", emptySet()).orEmpty().toSet()
        val shares = preferences.getStringSet("shares", emptySet()).orEmpty().toSet()
        val legacy = preferences.getBoolean("legacy", false)
        if (targets.isEmpty() && shares.isEmpty() && !legacy) return emptySet()
        val enrolled = verifiedRoster()
        val removed = targets.filterTo(linkedSetOf()) { accountDatabaseName(it) !in enrolled }
        removed.forEach { cleanup(it) }
        if (removed.containsAll(targets)) {
            if (legacy && accountDatabaseName(null) !in enrolled && "primary" !in removed) cleanup("primary")
            if (shares.isNotEmpty()) cleanupShares(shares)
        }
        val edit = preferences.edit()
        edit.remove("ids").remove("shares").remove("legacy")
        if (!edit.commit()) throw IOException("Failed to complete account removal intent")
        return removed
    }

    private suspend fun verifiedRoster(): Set<String> {
        val wasPending = sessionStore.hasPendingRecovery()
        val accounts = sessionStore.listAccountsStrict()
        if (wasPending || sessionStore.hasPendingRecovery()) throw IOException("Account roster requires recovery")
        return accounts.mapTo(hashSetOf()) { accountDatabaseName(it.id) }
    }
}
