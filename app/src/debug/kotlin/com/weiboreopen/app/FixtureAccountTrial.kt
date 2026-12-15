package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.core.AccountVault
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.Session
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.VaultCipher
import java.io.File

/** Only synthetic identities in a forced local trial; never loads the normal session vault. */
internal suspend fun prepareFixtureAccounts(
    app: Application,
    scope: String,
): SessionStore {
    check(BuildConfig.DEBUG && scope.startsWith("loopback-isolated-"))
    val directory = File(app.noBackupFilesDir, "$scope/accounts")
    check(directory.isDirectory || directory.mkdirs())
    val store = SessionStore(AccountVault(directory, SyntheticAccountCipher))
    val marker = File(directory, "prepared")
    if (!marker.isFile) {
        for ((suffix, label) in listOf("a" to "合成账号甲", "b" to "合成账号乙")) {
            store.upsertAccount("$scope-$suffix", null, label, null, Session("", "", DESKTOP_USER_AGENT, 1, true))
        }
        marker.writeText("1")
    }
    return store
}

// The trial contains no real session material. The field layout is the same as the normal vault.
private object SyntheticAccountCipher : VaultCipher {
    override fun encrypt(payload: ByteArray): ByteArray = payload.reversedArray()

    override fun decrypt(bytes: ByteArray): ByteArray = bytes.reversedArray()
}
