package com.weiboreopen.core

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class AccountVaultTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val cipher = TestVaultCipher()
    private val first = Session("sample-one", "sample-token", "test-agent", 1L, true)
    private val second = Session("sample-two", "sample-token", "test-agent", 2L, true)

    private fun vault() = AccountVault(folder.root, cipher)

    @Test
    fun `encrypted session round trips across instances`() {
        vault().saveVerified(first)
        assertEquals(first.savedAtEpochMs, vault().read()?.savedAtEpochMs)
        assertFalse(
            folder.root
                .resolve("accounts.bin")
                .readBytes()
                .decodeToString()
                .contains("sample-one"),
        )
        vault().clear()
        assertNull(vault().read())
    }

    @Test
    fun `legacy migration is one time and retains primary database`() {
        val legacy = folder.root.resolve("session.bin")
        legacy.writeBytes(cipher.encrypt(Json.encodeToString(first).encodeToByteArray()))
        assertEquals(first.savedAtEpochMs, vault().read()?.savedAtEpochMs)
        assertEquals("primary", vault().activeAccount()?.id)
        assertFalse(legacy.exists())
        legacy.writeBytes(cipher.encrypt(Json.encodeToString(second).encodeToByteArray()))
        assertEquals(first.savedAtEpochMs, vault().read()?.savedAtEpochMs)
        assertNull(vault().removeAccount("primary"))
        assertNull(vault().read())
    }

    @Test
    fun `account changes and metadata survive reopening`() {
        vault().save(first)
        assertFalse(vault().upsertAccount("alternate", "sample", "备用", null, second, false).active)
        assertEquals("primary", vault().activeAccount()?.id)
        assertTrue(vault().updateAccountProfile("alternate", "updated", "新名称", null))
        assertEquals(second.savedAtEpochMs, vault().switchAccount("alternate")?.savedAtEpochMs)
        assertEquals("新名称", vault().activeAccount()?.displayName)
        assertEquals(2, vault().listAccounts().size)
        assertEquals(first.savedAtEpochMs, vault().removeAccount("alternate")?.savedAtEpochMs)
        assertEquals("primary", vault().activeAccount()?.id)
        assertNull(vault().removeAccount("primary"))
        assertTrue(vault().listAccounts().isEmpty())
    }

    @Test
    fun `corrupt ciphertext fails closed and recovers on re-login`() {
        vault().save(first)
        val encrypted = folder.root.resolve("accounts.bin")
        val bytes = encrypted.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        encrypted.writeBytes(bytes)
        assertNull(vault().read())
        assertTrue(vault().listAccounts().isEmpty())
        val recovered = vault().saveVerified(second)
        assertEquals(second.savedAtEpochMs, recovered.savedAtEpochMs)
        assertEquals(second.savedAtEpochMs, vault().read()?.savedAtEpochMs)
        assertEquals(1, vault().listAccounts().size)
    }

    @Test
    fun `login cookie lookup identifies existing accounts without exposing credentials`() {
        val key = "S" + "UB"
        val alpha = Session("$key=alpha-id; lang=zh", "t1", "ua", 10L, true)
        val beta = Session("$key=beta-id; lang=zh", "t2", "ua", 20L, true)
        vault().upsertAccount("a", "100", "甲", null, alpha, makeActive = true)
        vault().upsertAccount("b", "200", "乙", null, beta, makeActive = false)
        assertEquals("a", vault().findAccountByLoginCookie("alpha-id")?.id)
        assertEquals("b", vault().findAccountByLoginCookie("beta-id")?.id)
        assertNull(vault().findAccountByLoginCookie("missing"))
    }

    @Test
    fun `shared login cookie returns all owners but no unique match`() {
        val key = "S" + "UB"
        val shared = Session("$key=shared-id; lang=zh", "t", "ua", first.savedAtEpochMs, true)
        vault().upsertAccount("a", "100", "甲", null, shared)
        vault().upsertAccount("c", "300", "丙", null, shared)
        vault().upsertAccount("b", "200", "乙", null, second, makeActive = false)

        val owners = vault().findAccountsByLoginCookie("shared-id")
        assertEquals(vault().listAccountsStrict().filter { it.id != "b" }, owners)
        assertNull(vault().findAccountByLoginCookie("shared-id"))
    }

    @Test
    fun `protected profile updates fill missing uid and refresh only the confirmed owner`() {
        vault().upsertAccount("c", null, "待补全", null, first)
        assertTrue(vault().updateAccountProfile("c", "300", "丙", null, preserveConfirmedUid = true))
        assertTrue(vault().updateAccountProfile("c", "300", "新昵称", null, preserveConfirmedUid = true))
        val confirmed = requireNotNull(vault().activeAccount())
        assertEquals("300", confirmed.uid)
        assertEquals("新昵称", confirmed.displayName)

        assertFalse(vault().updateAccountProfile("c", "200", "乙", null, preserveConfirmedUid = true))
        assertEquals(confirmed, vault().activeAccount())
    }

    @Test
    fun `protected updates cannot erase a confirmed uid before replacing it`() {
        val original = vault().upsertAccount("a", "100", "甲", null, first)
        for (uid in listOf(null, "", "   ")) {
            assertFalse(vault().updateAccountProfile("a", uid, "待补全", null, preserveConfirmedUid = true))
            assertEquals(original, vault().activeAccount())
            assertFalse(vault().updateAccountProfile("a", "200", "乙", null, preserveConfirmedUid = true))
            assertEquals(original, vault().activeAccount())
        }
    }

    @Test
    fun `protected updates reserve each normalized uid for a single owner`() {
        vault().upsertAccount("a", "100", "甲", null, first)
        val pending = vault().upsertAccount("d", null, "待补全", null, second)
        assertFalse(vault().updateAccountProfile("d", "100", "甲", null, preserveConfirmedUid = true))
        assertFalse(vault().updateAccountProfile("d", " 100 ", "甲", null, preserveConfirmedUid = true))
        assertEquals(pending, vault().activeAccount())

        assertTrue(vault().updateAccountProfile("d", " 400 ", "丁", null, preserveConfirmedUid = true))
        assertTrue(vault().updateAccountProfile("a", " 100 ", "新昵称", null, preserveConfirmedUid = true))
        val accounts = vault().listAccountsStrict()
        assertEquals("a", accounts.single { it.uid == "100" }.id)
        assertEquals("新昵称", accounts.single { it.id == "a" }.displayName)
        assertEquals(pending.copy(uid = "400", displayName = "丁"), accounts.single { it.active })
    }

    @Test
    fun `transient keystore failure preserves existing vault file`() {
        vault().save(first)
        val encrypted = folder.root.resolve("accounts.bin")
        var failFirst = true
        val flaky =
            object : VaultCipher {
                override fun encrypt(payload: ByteArray) = cipher.encrypt(payload)

                override fun decrypt(bytes: ByteArray): ByteArray {
                    if (failFirst) {
                        failFirst = false
                        throw java.security.KeyStoreException("busy")
                    }
                    return cipher.decrypt(bytes)
                }
            }
        val flakyVault = AccountVault(folder.root, flaky)
        assertTrue(runCatching { flakyVault.listAccountsForLogin() }.isFailure)
        assertTrue(encrypted.exists())
        assertEquals(1, flakyVault.listAccountsForLogin().size)
        assertEquals(first.savedAtEpochMs, vault().read()?.savedAtEpochMs)
    }

    @Test
    fun `atomic snapshot reads active session id and accounts in one decrypt and fails strictly`() {
        vault().upsertAccount("primary", "100", "甲", null, first, makeActive = true)
        vault().upsertAccount("alt-b", "200", "乙", null, second, makeActive = true)
        var decryptCalls = 0
        var failNext = false
        val countingCipher =
            object : VaultCipher {
                override fun encrypt(payload: ByteArray) = cipher.encrypt(payload)

                override fun decrypt(bytes: ByteArray): ByteArray {
                    decryptCalls++
                    if (failNext) throw java.security.KeyStoreException("locked")
                    return cipher.decrypt(bytes)
                }
            }
        val countingVault = AccountVault(folder.root, countingCipher)
        val snapshot = countingVault.readSnapshotStrict()
        assertEquals(1, decryptCalls)
        assertEquals("alt-b", snapshot.activeAccountId)
        assertEquals(second.savedAtEpochMs, snapshot.activeSession?.savedAtEpochMs)
        assertEquals(2, snapshot.accounts.size)

        failNext = true
        assertTrue(runCatching { countingVault.readSnapshotStrict() }.isFailure)
        assertEquals(2, decryptCalls)
    }

    @Test
    fun `startup snapshot clears corrupt vault while preserving legacy file on transient failure`() {
        vault().save(first)
        val encrypted = folder.root.resolve("accounts.bin")
        val bytes = encrypted.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        encrypted.writeBytes(bytes)

        val recovered = vault().readSnapshotForStartup()
        assertNull(recovered.activeSession)
        assertTrue(recovered.accounts.isEmpty())
        assertTrue(recovered.recoveredFromCorruption)
        assertTrue(vault().hasPendingRecovery())
        assertFalse(encrypted.exists())

        // Recovery flag persists across subsequent reads/restarts until explicitly cleared after share isolation.
        assertTrue(vault().readSnapshotForStartup().recoveredFromCorruption)
        assertTrue(vault().clearPendingRecovery())
        assertFalse(vault().hasPendingRecovery())
        assertFalse(vault().readSnapshotForStartup().recoveredFromCorruption)

        // When marker deletion fails (non-empty directory at marker path), clearPendingRecovery returns false.
        val marker = folder.root.resolve("vault_recovery_pending")
        assertTrue(marker.mkdir())
        marker.resolve("hold").writeText("1")
        assertFalse(vault().clearPendingRecovery())
        assertTrue(vault().hasPendingRecovery())
        marker.deleteRecursively()
        assertFalse(vault().hasPendingRecovery())

        val legacy = folder.root.resolve("session.bin")
        legacy.writeBytes(cipher.encrypt(Json.encodeToString(first).encodeToByteArray()))
        var failOnce = true
        val flakyCipher =
            object : VaultCipher {
                override fun encrypt(payload: ByteArray) = cipher.encrypt(payload)

                override fun decrypt(bytes: ByteArray): ByteArray {
                    if (failOnce) {
                        failOnce = false
                        throw java.security.KeyStoreException("keystore locked")
                    }
                    return cipher.decrypt(bytes)
                }
            }
        val flakyVault = AccountVault(folder.root, flakyCipher)
        assertTrue(runCatching { flakyVault.readSnapshotForStartup() }.isFailure)
        assertTrue(legacy.exists())

        val migrated = flakyVault.readSnapshotForStartup()
        assertEquals("primary", migrated.activeAccountId)
        assertEquals(first.savedAtEpochMs, migrated.activeSession?.savedAtEpochMs)
        assertFalse(legacy.exists())
    }

    @Test
    fun `database names preserve primary and hash other identifiers`() {
        listOf(null, "", " ", "primary").forEach { assertEquals("weibo-online.db", accountDatabaseName(it)) }
        assertEquals("weibo-acct-ba7816bf8f01.db", accountDatabaseName("abc"))
    }
}

private class TestVaultCipher : VaultCipher {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private var nonce = 0

    override fun encrypt(payload: ByteArray): ByteArray {
        val iv = ByteArray(12).apply { this[0] = (++nonce).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(payload)
    }

    override fun decrypt(bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOf(12)))
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
}
