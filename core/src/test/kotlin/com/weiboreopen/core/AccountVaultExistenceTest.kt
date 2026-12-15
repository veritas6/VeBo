package com.weiboreopen.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class AccountVaultExistenceTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun existingUnreadableVaultIsNotAnEmptyAccountList() {
        val deny = AtomicBoolean(false)
        val cipher =
            object : VaultCipher {
                override fun encrypt(payload: ByteArray) = payload.reversedArray()

                override fun decrypt(bytes: ByteArray) = bytes.reversedArray()
            }

        fun open() = fixtureAccountVault(folder.root, cipher, { deny.get() }) { false }

        assertEquals(emptyList<AccountSummary>(), open().listAccountsStrict())
        val session = Session("", "", DESKTOP_USER_AGENT, 1, true)
        open().upsertAccount("a", null, "A", null, session)
        open().upsertAccount("b", null, "B", null, session)
        deny.set(true)
        assertThrows(IOException::class.java) { open().listAccountsStrict() }
        deny.set(false)
        assertEquals(setOf("a", "b"), open().listAccountsStrict().map { it.id }.toSet())
        open().clear()
        assertEquals(emptyList<AccountSummary>(), open().listAccountsStrict())
    }
}
