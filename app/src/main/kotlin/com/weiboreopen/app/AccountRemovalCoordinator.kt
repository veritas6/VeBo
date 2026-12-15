package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.accountDatabaseName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files

/** Coordinates vault commit, durable scope cleanup, and restoration before any source is rebound. */
internal class AccountRemovalCoordinator(
    private val app: Application,
    private val store: SessionStore,
    private val queue: PendingShareQueue,
    private val trialScope: String?,
    private val detach: (String) -> Unit,
    private val clearChallenge: (String) -> Unit,
    private val clearWeb: suspend () -> Unit,
) {
    private val journal =
        AccountRemovalJournal(
            app,
            store,
            ::cleanupAccount,
            trialScope,
            cleanupShares = { ids ->
                if (!queue.dropRecordedShares(ids)) throw IOException("Failed to clear recorded shares")
            },
        )

    suspend fun recover() = withContext(Dispatchers.IO) { journal.recover() }

    suspend fun signOut() {
        val targets = store.listAccountsStrict().mapTo(linkedSetOf()) { it.id }
        commitRemoval(targets, all = true) { store.clear() }
        if (trialScope == null) clearWeb()
    }

    suspend fun removeAccount(id: String) {
        val lastAccount = store.listAccountsStrict().singleOrNull()?.id == id
        commitRemoval(setOf(id), clearUnboundShares = lastAccount) { store.removeAccount(id) }
        if (trialScope == null && store.listAccountsStrict().isEmpty()) clearWeb()
    }

    private suspend fun commitRemoval(
        targets: Set<String>,
        all: Boolean = false,
        clearUnboundShares: Boolean = all,
        commit: suspend () -> Unit,
    ) {
        val shares = if (clearUnboundShares) queue.unboundIds() else emptySet()
        withContext(Dispatchers.IO) {
            journal.record(targets, shares, clearLegacy = all && trialScope == null)
        }
        try {
            commit()
        } catch (_: IOException) {
            // A write may have committed before its verification failed. Reconcile the durable roster.
        }
        if (!recover().containsAll(targets)) throw IOException("Account removal was not committed")
    }

    private suspend fun cleanupAccount(id: String) {
        val name = accountDatabaseName(id)
        val scope = name.removeSuffix(".db")
        detach(id)
        app.deleteDatabase(name)
        val files = listOf(name, "$name-wal", "$name-shm", "$name-journal")
        if (files.any { !Files.notExists(app.getDatabasePath(it).toPath()) }) {
            throw IOException("Failed to delete account database")
        }
        clearAccountSharedDraftFiles(app, scope)
        GroupCreationStore(app, scope).clear()
        if (!queue.dropAccount(scope)) throw IOException("Failed to clear account shares")
        clearChallenge(id)
    }
}
