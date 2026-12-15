package com.weiboreopen.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

interface VaultCipher {
    fun encrypt(payload: ByteArray): ByteArray

    fun decrypt(bytes: ByteArray): ByteArray
}

data class AccountSnapshot(
    val activeSession: Session?,
    val activeAccountId: String?,
    val accounts: List<AccountSummary>,
    val recoveredFromCorruption: Boolean = false,
)

@Serializable
internal data class StoredAccount(
    val id: String,
    val uid: String?,
    val displayName: String,
    val avatarUrl: String?,
    val session: Session,
) {
    fun summary(activeId: String?) =
        AccountSummary(
            id,
            uid,
            displayName,
            avatarUrl,
            session.savedAtEpochMs,
            id == activeId,
        )
}

@Serializable
internal data class StoredAccountsEnvelope(
    val activeId: String? = null,
    val accounts: List<StoredAccount> = emptyList(),
) {
    val active get() = accounts.firstOrNull { it.id == activeId }
}

internal interface VaultFile {
    fun readFully(): ByteArray

    fun isDefinitelyAbsent(): Boolean

    fun write(bytes: ByteArray)

    fun delete()
}

// The JVM implementation exercises the same atomic encrypted-file contract without Android stubs.
internal class JvmVaultFile(
    private val file: File,
) : VaultFile {
    private val pending = File(file.path + ".new")

    override fun readFully(): ByteArray = file.readBytes()

    override fun isDefinitelyAbsent(): Boolean =
        listOf(file, pending, File(file.path + ".bak")).all { Files.notExists(it.toPath()) }

    override fun write(bytes: ByteArray) {
        try {
            pending.outputStream().use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(
                pending.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(pending.toPath())
        }
    }

    override fun delete() {
        Files.deleteIfExists(file.toPath())
        Files.deleteIfExists(pending.toPath())
    }
}

@Suppress("TooManyFunctions") // Encrypted multi-account vault manages CRUD, migration, and recovery.
class AccountVault internal constructor(
    directory: File,
    private val cipher: VaultCipher,
    fileFactory: (File) -> VaultFile,
) {
    constructor(directory: File, cipher: VaultCipher) : this(directory, cipher, ::JvmVaultFile)

    private val file = fileFactory(File(directory, "accounts.bin"))
    private val legacy = fileFactory(File(directory, "session.bin"))
    private val recoveryMarker = File(directory, "vault_recovery_pending")

    fun read(): Session? = synchronized(lock) { readSafely().active?.session }

    fun listAccounts(): List<AccountSummary> =
        synchronized(lock) {
            val state = readSafely()
            state.accounts.map { it.summary(state.activeId) }
        }

    fun listAccountsStrict(): List<AccountSummary> =
        synchronized(lock) {
            val state = load()
            state.accounts.map { it.summary(state.activeId) }
        }

    /** Strict read for login flows: recovers only deterministic ciphertext corruption, never transient errors. */
    fun listAccountsForLogin(): List<AccountSummary> =
        synchronized(lock) {
            val state = loadForLoginRecovery()
            state.accounts.map { it.summary(state.activeId) }
        }

    /** Reads active session, active id, and account summaries from one atomic decrypt without swallowing errors. */
    fun readSnapshotStrict(): AccountSnapshot =
        synchronized(lock) {
            val state = load()
            state.toSnapshot()
        }

    /** Startup snapshot: clears corrupt ciphertext so Login stays reachable; throws on transient errors. */
    fun readSnapshotForStartup(): AccountSnapshot =
        synchronized(lock) {
            val (state, recovered) = loadForLoginRecoveryWithStatus()
            state.toSnapshot(recoveredFromCorruption = recovered || recoveryMarker.exists())
        }

    fun hasPendingRecovery(): Boolean = synchronized(lock) { recoveryMarker.exists() }

    fun clearPendingRecovery(): Boolean =
        synchronized(lock) {
            !recoveryMarker.exists() || recoveryMarker.delete() || !recoveryMarker.exists()
        }

    fun activeAccount(): AccountSummary? =
        synchronized(lock) {
            val state = readSafely()
            state.active?.summary(state.activeId)
        }

    fun save(session: Session) =
        synchronized(lock) {
            val state = loadForLoginRecovery()
            val account = state.active?.copy(session = session) ?: primary(session)
            persist(state.upsert(account, true))
            Unit
        }

    fun saveVerified(session: Session): Session =
        synchronized(lock) {
            if (!session.loggedIn) throw IOException("Session verification failed")
            save(session)
            read() ?: throw IOException("Session verification failed")
        }

    fun clear() =
        synchronized(lock) {
            legacy.delete()
            file.delete()
            recoveryMarker.delete()
        }

    fun findAccountByLoginCookie(loginCookie: String): AccountSummary? =
        findAccountsByLoginCookie(loginCookie).singleOrNull()

    fun findAccountsByLoginCookie(loginCookie: String): List<AccountSummary> =
        synchronized(lock) {
            if (loginCookie.isBlank()) return@synchronized emptyList()
            val state = loadForLoginRecovery()
            state.accounts
                .filter { it.session.extractLoginCookie() == loginCookie }
                .map { it.summary(state.activeId) }
        }

    fun upsertAccount(
        id: String,
        uid: String?,
        displayName: String,
        avatarUrl: String?,
        session: Session,
        makeActive: Boolean = true,
    ): AccountSummary =
        synchronized(lock) {
            require(id.isNotBlank())
            require(session.loggedIn)
            val account = StoredAccount(id, uid, displayName, avatarUrl, session)
            val state = loadForLoginRecovery().upsert(account, makeActive)
            persist(state).accounts.first { it.id == id }.summary(state.activeId)
        }

    fun updateAccountProfile(
        accountId: String,
        uid: String?,
        displayName: String,
        avatarUrl: String?,
        preserveConfirmedUid: Boolean = false,
    ): Boolean =
        synchronized(lock) {
            val state = load()
            val account = state.accounts.firstOrNull { it.id == accountId } ?: return@synchronized false
            val profileUid =
                if (preserveConfirmedUid) {
                    val normalizedUid = uid?.trim()?.takeIf(String::isNotEmpty) ?: return@synchronized false
                    if (!account.uid.isNullOrBlank() && account.uid != normalizedUid) return@synchronized false
                    if (state.accounts.any { it.id != accountId && it.uid == normalizedUid }) return@synchronized false
                    normalizedUid
                } else {
                    uid
                }
            val updated = account.copy(uid = profileUid, displayName = displayName, avatarUrl = avatarUrl)
            persist(state.upsert(updated, false))
            true
        }

    fun switchAccount(accountId: String): Session? =
        synchronized(lock) {
            val state = load()
            if (state.accounts.none { it.id == accountId }) return@synchronized null
            persist(state.copy(activeId = accountId)).active?.session
        }

    fun removeAccount(accountId: String): Session? =
        synchronized(lock) {
            val state = load()
            val remaining = state.accounts.filterNot { it.id == accountId }
            val active = if (state.activeId == accountId) remaining.firstOrNull()?.id else state.activeId
            persist(StoredAccountsEnvelope(active, remaining)).active?.session
        }

    private fun loadForLoginRecovery(): StoredAccountsEnvelope = loadForLoginRecoveryWithStatus().first

    private fun loadForLoginRecoveryWithStatus(): Pair<StoredAccountsEnvelope, Boolean> =
        try {
            loadWithStatus()
        } catch (_: AEADBadTagException) {
            markRecoveryAndDelete(file)
            StoredAccountsEnvelope() to true
        } catch (_: BadPaddingException) {
            markRecoveryAndDelete(file)
            StoredAccountsEnvelope() to true
        } catch (_: SerializationException) {
            markRecoveryAndDelete(file)
            StoredAccountsEnvelope() to true
        } catch (_: IllegalArgumentException) {
            markRecoveryAndDelete(file)
            StoredAccountsEnvelope() to true
        }

    private fun readSafely(): StoredAccountsEnvelope =
        try {
            load()
        } catch (_: IOException) {
            StoredAccountsEnvelope()
        } catch (_: GeneralSecurityException) {
            StoredAccountsEnvelope()
        } catch (_: IllegalArgumentException) {
            StoredAccountsEnvelope()
        }

    private fun load(): StoredAccountsEnvelope = loadWithStatus().first

    private fun loadWithStatus(): Pair<StoredAccountsEnvelope, Boolean> {
        val bytes =
            try {
                file.readFully()
            } catch (error: FileNotFoundException) {
                if (!file.isDefinitelyAbsent()) throw error
                return migrateWithStatus()
            }
        return decode(bytes) to false
    }

    private fun migrateWithStatus(): Pair<StoredAccountsEnvelope, Boolean> {
        val bytes =
            try {
                legacy.readFully()
            } catch (error: FileNotFoundException) {
                if (!legacy.isDefinitelyAbsent()) throw error
                null
            }
        var corrupted = false
        val session =
            bytes?.let { raw ->
                try {
                    Json.decodeFromString<Session>(cipher.decrypt(raw).decodeToString())
                } catch (_: AEADBadTagException) {
                    markRecoveryAndDelete(legacy)
                    corrupted = true
                    null
                } catch (_: BadPaddingException) {
                    markRecoveryAndDelete(legacy)
                    corrupted = true
                    null
                } catch (_: SerializationException) {
                    markRecoveryAndDelete(legacy)
                    corrupted = true
                    null
                } catch (_: IllegalArgumentException) {
                    markRecoveryAndDelete(legacy)
                    corrupted = true
                    null
                }
            }
        return if (session == null) {
            StoredAccountsEnvelope() to corrupted
        } else {
            val migrated = persist(StoredAccountsEnvelope("primary", listOf(primary(session))))
            legacy.delete()
            migrated to false
        }
    }

    private fun markRecoveryAndDelete(target: VaultFile) {
        recoveryMarker.parentFile?.mkdirs()
        recoveryMarker.writeText("1")
        target.delete()
    }

    private fun StoredAccountsEnvelope.toSnapshot(recoveredFromCorruption: Boolean = false): AccountSnapshot {
        val current = active
        return AccountSnapshot(
            activeSession = current?.session,
            activeAccountId = current?.id,
            accounts = accounts.map { it.summary(activeId) },
            recoveredFromCorruption = recoveredFromCorruption,
        )
    }

    private fun decode(bytes: ByteArray): StoredAccountsEnvelope =
        Json.decodeFromString(cipher.decrypt(bytes).decodeToString())

    private fun persist(state: StoredAccountsEnvelope): StoredAccountsEnvelope {
        val payload = Json.encodeToString(state)
        val bytes = cipher.encrypt(payload.encodeToByteArray())
        if (Json.encodeToString(decode(bytes)) != payload) throw IOException("Account verification failed")
        file.write(bytes)
        val restored = decode(file.readFully())
        if (Json.encodeToString(restored) != payload) throw IOException("Account verification failed")
        return restored
    }

    private companion object {
        val lock = Any()
    }
}

private fun primary(session: Session) = StoredAccount("primary", null, "当前账号", null, session)

private fun Session.extractLoginCookie(): String? =
    cookieHeader
        .splitToSequence(';')
        .firstOrNull { it.substringBefore('=').trim() == "SUB" }
        ?.substringAfter('=', "")
        ?.trim()
        ?.takeIf(String::isNotEmpty)

private fun StoredAccountsEnvelope.upsert(
    account: StoredAccount,
    makeActive: Boolean,
): StoredAccountsEnvelope {
    val updated =
        if (accounts.any { it.id == account.id }) {
            accounts.map { if (it.id == account.id) account else it }
        } else {
            accounts + account
        }
    return StoredAccountsEnvelope(if (makeActive) account.id else activeId, updated)
}

private const val ACCOUNT_DB_HASH_LENGTH = 12

fun accountDatabaseName(accountId: String?): String {
    if (accountId.isNullOrBlank() || accountId == "primary") return "weibo-online.db"
    val hash =
        MessageDigest.getInstance("SHA-256").digest(accountId.encodeToByteArray()).joinToString("") {
            "%02x".format(it)
        }
    return "weibo-acct-${hash.take(ACCOUNT_DB_HASH_LENGTH)}.db"
}
