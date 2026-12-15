package com.weiboreopen.app

import com.weiboreopen.core.AccountVault
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.DraftMode
import com.weiboreopen.core.DraftPost
import com.weiboreopen.core.Session
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.VaultCipher
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.accountDatabaseName
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class AccountRecoveryIsolationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app = RuntimeEnvironment.getApplication()
    private val opened = mutableMapOf<String, WeiboDatabase>()
    private val cipher = SyntheticCipher()
    private val store by lazy { SessionStore(AccountVault(folder.root, cipher)) }

    @After
    fun cleanup() {
        opened.forEach { (name, room) ->
            room.close()
            app.deleteDatabase(name)
            GroupCreationStore(app, name.removeSuffix(".db")).clear()
        }
    }

    @Test
    fun `nonempty vault without active account preserves both prior databases`() =
        runBlocking {
            seedBoth()
            store.upsertAccount(OTHER, "200", "Other", null, session("other"), makeActive = false)
            assertFalse(store.listAccountsForLogin().single().active)
            val selected = login(null)
            assertPreservedAndIsolated(selected)
            assertEquals(setOf(OTHER, selected), store.listAccountsStrict().map { it.id }.toSet())
        }

    @Test
    fun `remembered existing account is not a substitute for missing vault active marker`() =
        runBlocking {
            seedBoth()
            store.upsertAccount(OTHER, "200", "Other", null, session("other"), makeActive = false)
            assertPreservedAndIsolated(login(OTHER))
            assertEquals(2, store.listAccountsStrict().size)
        }

    @Test
    fun `empty vault with remembered other account does not clear either database`() =
        runBlocking {
            seedBoth()
            assertTrue(store.listAccountsForLogin().isEmpty())
            val selected = login(OTHER)
            assertPreservedAndIsolated(selected)
        }

    @Test
    fun `corrupt synthetic vault recovery preserves prior databases on failure and retry`() =
        runBlocking {
            seedBoth()
            folder.root.resolve("accounts.bin").writeText("not a synthetic vault envelope")
            assertTrue(store.listAccountsForLogin().isEmpty())
            assertTrue(store.hasPendingRecovery())
            cipher.failWrites = true
            val failed = runCatching { login(OTHER) }.exceptionOrNull()
            assertTrue(failed is IOException)
            assertOldData()
            assertTrue(store.listAccountsStrict().isEmpty())
            cipher.failWrites = false
            assertPreservedAndIsolated(login(OTHER))
        }

    @Test
    fun `confirmed matching account retains its previous database even without active marker`() =
        runBlocking {
            seedBoth()
            store.upsertAccount(OTHER, "200", "Other", null, session("other"), makeActive = false)
            val selected = login("primary", session("other"), "200")
            assertEquals(OTHER, selected)
            assertEquals(OTHER, store.readSnapshotStrict().activeAccountId)
            assertOldData()
            val reverified = login("primary", session("other-rotated"), "200")
            assertEquals(OTHER, reverified)
            assertOldData()
            val added = login(OTHER, session("new"), "300", addNewAccount = true)
            assertPreservedAndIsolated(added)
        }

    @Test
    fun `legacy primary matches by login identity and keeps prior data`() =
        runBlocking {
            seedBoth()
            store.saveVerified(session("old-primary"))
            assertEquals("primary", login(OTHER, session("old-primary"), null))
            assertOldData()
            assertEquals("primary", store.readSnapshotStrict().activeAccountId)
        }

    @Test
    fun `unmatched login without previous identity isolates even when vault has active account`() =
        runBlocking {
            seedBoth()
            store.upsertAccount(OTHER, "200", "Other", null, session("other"), makeActive = true)
            val incoming = session("unmatched")
            assertEquals(null, store.findAccountByLoginCookie(requireNotNull(incoming.loginCookie())))
            cipher.failWrites = true
            assertTrue(runCatching { login(OTHER, incoming, null) }.exceptionOrNull() is IOException)
            assertEquals(OTHER, store.readSnapshotStrict().activeAccountId)
            assertOldData()
            cipher.failWrites = false
            val selected = login(OTHER, incoming, null)
            assertPreservedAndIsolated(selected)
            assertEquals(selected, login(OTHER, incoming, null))
            assertPreservedAndIsolated(selected)
            assertEquals(OTHER, login(selected, session("other-rotated"), "200"))
            assertEquals(listOf("draft-702"), repository(OTHER).observeDrafts().first().map { it.text })
            assertOldData()
        }

    @Test
    fun `readback failure and retry reuse only the newly persisted account scope`() =
        runBlocking {
            seedBoth()
            cipher.failReadback = true
            assertTrue(runCatching { login(OTHER) }.exceptionOrNull() is IOException)
            assertOldData()
            val saved = requireNotNull(store.readSnapshotStrict().activeAccountId)
            assertPreservedAndIsolated(saved)
            assertEquals(saved, login(OTHER))
            assertPreservedAndIsolated(saved)
        }

    private suspend fun login(
        rememberedId: String?,
        incoming: Session = session("new"),
        uid: String? = "300",
        addNewAccount: Boolean = false,
    ): String {
        // Leave the formerly active physical database open; the production selection no longer accepts that owner.
        database(rememberedId)
        val accounts = store.listAccountsForLogin()
        return requireNotNull(
            persistIncomingAccount(
                sessionStore = store,
                newSession = incoming,
                addNewAccount = addNewAccount,
                storedAccounts = accounts,
                resolvedUid = uid,
                previousLogin = null,
                incomingLogin = incoming.loginCookie(),
            ),
        )
    }

    private fun database(id: String?): WeiboDatabase {
        val name = accountDatabaseName(id)
        return opened.getOrPut(name) { WeiboDatabase.open(app, name) }
    }

    private fun repository(id: String?): WeiboRepository {
        val api = WeiboAjaxClient("http://127.0.0.1:1", allowLoopback = true)
        return WeiboRepository(api, database(id))
    }

    private fun receipts(id: String?) = GroupCreationStore(app, accountDatabaseName(id).removeSuffix(".db"))

    private suspend fun seedBoth() {
        for ((id, value) in listOf("primary" to "701", OTHER to "702")) {
            val repository = repository(id)
            repository.saveDraft(DraftPost("publish", DraftMode.Publish, text = "draft-$value"))
            repository.putMuteRule(MuteRule("rule-$value", MuteRuleType.USER_ID, value, true, 1L))
            receipts(id).save(setOf(value))
        }
    }

    private suspend fun assertOldData() {
        for ((id, value) in listOf("primary" to "701", OTHER to "702")) {
            val repository = repository(id)
            assertEquals(listOf("draft-$value"), repository.observeDrafts().first().map { it.text })
            assertEquals(listOf("rule-$value"), repository.observeMuteRules().first().map { it.id })
            assertEquals(setOf(value), receipts(id).load())
        }
    }

    private suspend fun assertPreservedAndIsolated(selected: String) {
        assertOldData()
        assertTrue(selected !in setOf("primary", OTHER))
        val persistedId = store.readSnapshotStrict().activeAccountId
        assertEquals(selected, persistedId)
        assertTrue(repository(persistedId).observeDrafts().first().isEmpty())
        assertTrue(repository(persistedId).observeMuteRules().first().isEmpty())
        assertTrue(receipts(persistedId).load().isEmpty())
        assertTrue(app.getDatabasePath(accountDatabaseName(persistedId)).isFile)
    }

    private fun session(owner: String) = Session("SUB=$owner", "test", DESKTOP_USER_AGENT, 1L, true)

    private class SyntheticCipher : VaultCipher {
        var failWrites = false
        var failReadback = false
        private var readsUntilFailure = 0

        override fun encrypt(payload: ByteArray): ByteArray {
            if (failWrites) throw IOException("synthetic write failure")
            if (failReadback) {
                failReadback = false
                readsUntilFailure = 2
            }
            return payload.reversedArray()
        }

        override fun decrypt(bytes: ByteArray): ByteArray {
            if (readsUntilFailure > 0) {
                readsUntilFailure--
                if (readsUntilFailure == 0) throw IOException("synthetic readback failure")
            }
            return bytes.reversedArray()
        }
    }

    private companion object {
        const val OTHER = "synthetic-other-account"
    }
}
