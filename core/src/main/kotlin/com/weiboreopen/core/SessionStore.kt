package com.weiboreopen.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
class Session(
    val cookieHeader: String,
    val xsrfToken: String,
    val userAgent: String,
    val savedAtEpochMs: Long,
    val loggedIn: Boolean,
)

@Suppress("TooManyFunctions") // Async facade over AccountVault exposing legacy + multi-account APIs.
class SessionStore(
    private val vault: AccountVault,
) {
    constructor(context: Context) : this(
        AccountVault(context.noBackupFilesDir, KeystoreVaultCipher(), ::AndroidVaultFile),
    )

    suspend fun save(session: Session) = withContext(Dispatchers.IO) { vault.save(session) }

    suspend fun saveVerified(session: Session): Session = withContext(Dispatchers.IO) { vault.saveVerified(session) }

    suspend fun read(): Session? = withContext(Dispatchers.IO) { vault.read() }

    suspend fun clear(): Unit = withContext(Dispatchers.IO) { vault.clear() }

    suspend fun listAccounts(): List<AccountSummary> = withContext(Dispatchers.IO) { vault.listAccounts() }

    suspend fun listAccountsStrict(): List<AccountSummary> = withContext(Dispatchers.IO) { vault.listAccountsStrict() }

    suspend fun listAccountsForLogin(): List<AccountSummary> =
        withContext(Dispatchers.IO) { vault.listAccountsForLogin() }

    suspend fun readSnapshotStrict(): AccountSnapshot = withContext(Dispatchers.IO) { vault.readSnapshotStrict() }

    suspend fun readSnapshotForStartup(): AccountSnapshot =
        withContext(Dispatchers.IO) { vault.readSnapshotForStartup() }

    suspend fun hasPendingRecovery(): Boolean = withContext(Dispatchers.IO) { vault.hasPendingRecovery() }

    suspend fun clearPendingRecovery(): Boolean = withContext(Dispatchers.IO) { vault.clearPendingRecovery() }

    suspend fun activeAccount(): AccountSummary? = withContext(Dispatchers.IO) { vault.activeAccount() }

    suspend fun upsertAccount(
        id: String,
        uid: String?,
        displayName: String,
        avatarUrl: String?,
        session: Session,
        makeActive: Boolean = true,
    ): AccountSummary =
        withContext(Dispatchers.IO) {
            vault.upsertAccount(id, uid, displayName, avatarUrl, session, makeActive)
        }

    suspend fun updateAccountProfile(
        accountId: String,
        uid: String?,
        displayName: String,
        avatarUrl: String?,
        preserveConfirmedUid: Boolean = false,
    ): Boolean =
        withContext(Dispatchers.IO) {
            vault.updateAccountProfile(accountId, uid, displayName, avatarUrl, preserveConfirmedUid)
        }

    suspend fun switchAccount(accountId: String): Session? =
        withContext(Dispatchers.IO) { vault.switchAccount(accountId) }

    suspend fun findAccountsByLoginCookie(loginCookie: String): List<AccountSummary> =
        withContext(Dispatchers.IO) { vault.findAccountsByLoginCookie(loginCookie) }

    suspend fun findAccountByLoginCookie(loginCookie: String): AccountSummary? =
        withContext(Dispatchers.IO) { vault.findAccountByLoginCookie(loginCookie) }

    suspend fun removeAccount(accountId: String): Session? =
        withContext(Dispatchers.IO) { vault.removeAccount(accountId) }
}

internal class AndroidVaultFile(
    private val file: File,
) : VaultFile {
    private val atomicFile = AtomicFile(file)

    override fun readFully(): ByteArray = atomicFile.readFully()

    override fun isDefinitelyAbsent(): Boolean =
        listOf(file, File(file.path + ".new"), File(file.path + ".bak")).all { Files.notExists(it.toPath()) }

    override fun write(bytes: ByteArray) {
        val stream = atomicFile.startWrite()
        try {
            stream.write(bytes)
            atomicFile.finishWrite(stream)
        } catch (error: IOException) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    override fun delete() = atomicFile.delete()
}

private class KeystoreVaultCipher : VaultCipher {
    override fun encrypt(payload: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(payload)
    }

    override fun decrypt(bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, bytes.copyOf(IV_BYTES)))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val spec =
            KeyGenParameterSpec
                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(KEY_BITS)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val ALGORITHM = "AES/GCM/NoPadding"
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "weibo-session-v1"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val KEY_BITS = 256
    }
}
