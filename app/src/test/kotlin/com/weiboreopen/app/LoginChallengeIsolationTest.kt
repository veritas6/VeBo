package com.weiboreopen.app

import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.weiboreopen.core.AccountSummary
import com.weiboreopen.core.AccountVault
import com.weiboreopen.core.ApiResult
import com.weiboreopen.core.DESKTOP_USER_AGENT
import com.weiboreopen.core.Session
import com.weiboreopen.core.SessionStore
import com.weiboreopen.core.VaultCipher
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.accountDatabaseName
import com.weiboreopen.core.userProfile
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.HttpURLConnection.HTTP_FORBIDDEN
import java.net.HttpURLConnection.HTTP_INTERNAL_ERROR
import java.net.HttpURLConnection.HTTP_MOVED_TEMP
import java.net.HttpURLConnection.HTTP_OK
import java.net.HttpURLConnection.HTTP_REQ_TOO_LONG

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class LoginChallengeIsolationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val models = ViewModelStore()
    private val store by lazy { SessionStore(AccountVault(folder.root, SyntheticCipher)) }
    private lateinit var model: WeiboAppViewModel
    private val source get() = requireNotNull(model.source.value)

    @After
    fun cleanup() {
        models.clear()
        server.shutdown()
    }

    @Test
    fun `profile 403 retains confirmed identity and stops probing`() =
        runBlocking { assertProfileChallenge(HTTP_FORBIDDEN) }

    @Test
    fun `profile 414 retains confirmed identity and stops probing`() =
        runBlocking { assertProfileChallenge(HTTP_REQ_TOO_LONG) }

    @Test
    fun `verification during profile lookup retains the owner without saving the incoming session`() =
        runLoginTest {
            start()
            val challenges =
                listOf(
                    HTTP_MOVED_TEMP to redirect("https://security.weibo.com/verify"),
                    HTTP_MOVED_TEMP to redirect("/verify"),
                    HTTP_OK to MockResponse().setBody("<html>Security verification required</html>"),
                    HTTP_OK to MockResponse().setBody("""{"ok":1,"data":{"ok":-100}}"""),
                )
            val original = store.listAccountsStrict()
            for ((status, response) in challenges) {
                assertProfileChallenge(status, response)
                val before = server.requestCount
                enqueueIdentity(UID_A)
                server.enqueue(response)
                assertFalse(model.saveSession(session("rotated", 2L)))
                assertEquals(before + 2, server.requestCount)
                assertEquals(original, store.listAccountsStrict())
                assertRestoredA()
                assertFrozen(status)
                assertProbePaths()
            }
        }

    @Test
    fun `only a profile matching the confirmed uid can supply the display name and avatar`() =
        runBlocking {
            val avatar = "https://tvax1.sinaimg.cn/example.jpg"
            for (uid in listOf(UID_B, UID_A)) {
                enqueueIdentity(UID_A)
                server.enqueue(
                    MockResponse().setBody(
                        """{"ok":1,"data":{"user":{"id":"$uid","screen_name":"昵称","avatar_hd":"$avatar"}}}""",
                    ),
                )
                val result = resolveSessionUid(session("a"), true, ::loopbackClient)
                val expected =
                    if (uid == UID_A) UidProbeResult.Resolved(UID_A, "昵称", avatar) else UidProbeResult.Resolved(UID_A)
                assertEquals(expected, result)
            }
        }

    @Test
    fun `ordinary profile failure keeps the verified identity for later hydration`() =
        runBlocking {
            enqueueProbe(500, UID_A)
            val result = resolveSessionUid(session("a"), true, ::loopbackClient)
            assertEquals(UidProbeResult.Resolved(UID_A), result)
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `active account profile challenges freeze rebuilt sources even after cookie rotation`() =
        runLoginTest {
            start()
            for (status in listOf(403, 414)) {
                rejectLogin(status, "rotated", uid = UID_A)
                assertRestoredA()
                assertFrozen(status)
            }
        }

    @Test
    fun `same login challenged before identification freezes A and a failed addition preserves that freeze`() =
        runLoginTest {
            start()
            rejectLogin(403, "a")
            assertFrozen(403)
            rejectLogin(414, "new", add = true)
            assertRestoredA()
            assertFrozen(403)
        }

    @Test
    fun `new account challenge during either probe leaves A usable`() =
        runLoginTest {
            start()
            rejectLogin(403, "new", add = true)
            assertHealthyA()
            rejectLogin(414, "new", uid = UID_B, add = true)
            assertHealthyA()
            assertEquals(1, store.listAccountsStrict().size)
        }

    @Test
    fun `adding existing B with a new cookie freezes B by confirmed identity only`() =
        runLoginTest {
            start(includeB = true)
            rejectLogin(403, "rotated", uid = UID_B, add = true)
            assertHealthyA()
            switchToBAndAssertFrozen(403)
        }

    @Test
    fun `adding existing B before identification freezes B by login cookie only`() =
        runLoginTest {
            start(includeB = true)
            rejectLogin(414, "b", add = true)
            assertHealthyA()
            switchToBAndAssertFrozen(414)
        }

    @Test
    fun `different login without add flag cannot challenge A`() =
        runLoginTest {
            start(includeB = true)
            rejectLogin(403, "unknown")
            assertHealthyA()
            rejectLogin(414, "b")
            assertHealthyA()
            switchToBAndAssertFrozen(414)
        }

    @Test
    fun `confirmed identity takes precedence over conflicting cookies on both accounts`() =
        runLoginTest {
            start(includeB = true)
            rejectLogin(414, "a", uid = UID_B)
            assertHealthyA()
            rejectLogin(403, "b", uid = UID_C, add = true)
            assertHealthyA()
            switchToBAndAssertFrozen(414)
        }

    @Test
    fun `a confirmed new uid sharing the active cookie gets an independent account and database`() =
        runLoginTest {
            start()
            val original = store.listAccountsStrict().single()
            val previousScope = source.accountScope
            enqueueProbe(HTTP_INTERNAL_ERROR, UID_C)
            assertTrue(model.saveSession(session("a", 2L)))
            val accounts = store.listAccountsStrict()
            assertEquals(original.copy(active = false), accounts.single { !it.active })
            val current = accounts.single { it.active }
            assertTrue(current.id != original.id)
            assertEquals(UID_C, current.uid)
            assertEquals(UID_C, source.ownUid)
            assertTrue(previousScope != source.accountScope)
        }

    @Test
    fun `unavailable identity with a shared cookie keeps C active in its database`() =
        runLoginTest {
            val current = activateCWithSharedCookie()
            val original = store.listAccountsStrict().single { it.id == "a" }
            val retry = session("a", current.savedAtEpochMs + 1)
            enqueueProbe(HTTP_INTERNAL_ERROR, null)
            assertTrue(model.saveSession(retry))
            assertActiveC(current.copy(savedAtEpochMs = retry.savedAtEpochMs))
            assertEquals(original, store.listAccountsStrict().single { it.id == "a" })
        }

    @Test
    fun `identity challenge with a shared cookie freezes C and blocks further requests`() =
        runLoginTest {
            val current = activateCWithSharedCookie()
            rejectLogin(HTTP_FORBIDDEN, "a")
            assertActiveC(current)
            assertFrozen(HTTP_FORBIDDEN)
            model.switchAccount("a")
            awaitReady()
            assertHealthyA()
        }

    @Test
    fun `adding an ambiguous login neither freezes nor replaces a shared cookie owner`() =
        runLoginTest {
            val current = activateCWithSharedCookie()
            rejectLogin(HTTP_FORBIDDEN, "a", add = true)
            assertActiveC(current)
            assertNull(source.api.sessionChallenge.value)
            val before = store.listAccountsStrict()
            enqueueProbe(HTTP_INTERNAL_ERROR, null)
            assertTrue(model.saveSession(session("a"), addNewAccount = true))
            val accounts = store.listAccountsStrict()
            assertEquals(before.map { it.copy(active = false) }, accounts.filterNot { it.active })
            assertNull(accounts.single { it.active }.uid)
            model.switchAccount("a")
            awaitReady()
            assertHealthyA()
        }

    @Test
    fun `hydration cannot claim A and a shared cookie challenge freezes unconfirmed D and A`() =
        runLoginTest {
            val accountC = activateCWithSharedCookie()
            enqueueProbe(HTTP_INTERNAL_ERROR, null)
            assertTrue(model.saveSession(session("a"), addNewAccount = true))
            assertEquals("/ajax/config/get", server.takeRequest().path)
            val pending = store.listAccountsStrict().single { it.active }
            assertTrue(pending.id !in setOf("a", accountC.id))
            assertNull(pending.uid)

            val workspace = AppWorkspace(source, model, SnackbarHostState(), RuntimeEnvironment.getApplication()) {}
            enqueueIdentity(UID_A)
            enqueueProfileA()
            hydrateActiveAccountProfile(workspace, source)
            assertProbePaths()
            assertNull(source.ownUid)
            val hydratedAccounts = model.state.value.accounts
            assertEquals(pending, hydratedAccounts.single { it.active })
            val accounts = store.listAccountsStrict()
            assertEquals("a", accounts.single { it.uid == UID_A }.id)
            assertEquals(pending, accounts.single { it.active })

            rejectLogin(HTTP_FORBIDDEN, "a", uid = UID_A)
            assertEquals(pending, store.listAccountsStrict().single { it.active })
            assertNull(source.ownUid)
            val challenge = requireNotNull(source.api.sessionChallenge.value)
            assertEquals(HTTP_FORBIDDEN, challenge.status)
            val before = server.requestCount
            assertEquals(challenge, source.request { source.api.emoji() })
            assertEquals(before, server.requestCount)
            model.switchAccount("a")
            awaitReady()
            assertFrozen(HTTP_FORBIDDEN)
            model.switchAccount(accountC.id)
            awaitReady()
            assertActiveC(accountC)
            assertNull(source.api.sessionChallenge.value)
        }

    @Test
    fun `duplicate uid challenge freezes both owners and reauthentication updates only active D`() =
        runLoginTest {
            start()
            store.upsertAccount("d", UID_A, "丁", null, session("d"), makeActive = false)
            model.switchAccount("d")
            awaitReady()
            val original = store.listAccountsStrict().single { it.id == "a" }
            assertFalse(original.active)
            rejectLogin(HTTP_FORBIDDEN, "d", uid = UID_A)
            val challengedAccounts = model.state.value.accounts
            assertEquals("d", challengedAccounts.single { it.active }.id)
            assertFrozen(HTTP_FORBIDDEN)

            enqueueIdentity(UID_A)
            enqueueProfileA()
            assertTrue(model.saveSession(session("rotated", 2L)))
            val accounts = store.listAccountsStrict()
            assertEquals(original, accounts.single { it.id == "a" })
            val current = accounts.single { it.active }
            assertEquals("d", current.id)
            assertEquals(2L, current.savedAtEpochMs)
            assertEquals("甲", current.displayName)
            assertNull(source.api.sessionChallenge.value)
            model.switchAccount("a")
            awaitReady()
            assertFrozen(HTTP_FORBIDDEN)
        }

    @Test
    fun `inactive duplicate uid owners reuse unique cookie or latest owner without creating a third account`() =
        runLoginTest {
            start()
            store.upsertAccount("d", UID_A, "丁", null, session("d", 2L), makeActive = false)
            store.upsertAccount("c", UID_C, "丙", null, session("c", 3L), makeActive = false)
            model.switchAccount("c")
            awaitReady()
            for (add in listOf(false, true)) {
                enqueueIdentity(UID_A)
                enqueueProfileA()
                val stamp = if (add) 5L else 4L
                assertTrue(model.saveSession(session("d", stamp), addNewAccount = add))
                val accounts = store.listAccountsStrict()
                assertEquals(3, accounts.size)
                assertEquals(2, accounts.count { it.uid == UID_A })
                val active = accounts.single { it.active }
                assertEquals("d", active.id)
                assertEquals(stamp, active.savedAtEpochMs)
                model.switchAccount("c")
                awaitReady()
            }
            enqueueIdentity(UID_A)
            enqueueProfileA()
            assertTrue(model.saveSession(session("rotated", 6L), addNewAccount = false))
            val afterRotated = store.listAccountsStrict()
            assertEquals(3, afterRotated.size)
            assertEquals(2, afterRotated.count { it.uid == UID_A })
            assertEquals("d", afterRotated.single { it.active }.id)
        }

    @Test
    fun `adding a login explicitly challenged as active A freezes A`() =
        runLoginTest {
            start()
            rejectLogin(HTTP_FORBIDDEN, "rotated", uid = UID_A, add = true)
            assertRestoredA()
            assertFrozen(HTTP_FORBIDDEN)
        }

    @Test
    fun `hydration and direct profile sync cannot replace confirmed C with B`() =
        runLoginTest {
            val current = activateCWithSharedCookie()
            val app = RuntimeEnvironment.getApplication()
            val workspace = AppWorkspace(source, model, SnackbarHostState(), app) {}
            val before = server.requestCount
            enqueueProfileB()
            hydrateActiveAccountProfile(workspace, source)
            assertEquals(before + 1, server.requestCount)
            assertEquals("/ajax/profile/info?uid=$UID_C", server.takeRequest().path)
            assertActiveC(current)

            model.syncActiveAccountProfile(source, UID_B, "乙", null)
            assertActiveC(current)
        }

    @Test
    fun `unavailable identity probe cannot clear an existing challenge`() =
        runLoginTest {
            start()
            rejectLogin(HTTP_FORBIDDEN, "a")
            assertFrozen(HTTP_FORBIDDEN)
            val before = server.requestCount
            enqueueProbe(HTTP_INTERNAL_ERROR, null)
            assertTrue(model.saveSession(session("a", 2L)))
            assertEquals(before + 1, server.requestCount)
            assertEquals(UID_A, source.ownUid)
            assertFrozen(HTTP_FORBIDDEN)
        }

    @Test
    fun `only successful reauthentication clears the active challenge`() =
        runLoginTest {
            start()
            rejectLogin(403, "a", uid = UID_A)
            assertFrozen(403)
            enqueueProbe(500, UID_A)
            assertTrue(model.saveSession(session("rotated", 2L)))
            assertEquals(
                "a",
                model.state.value.accounts
                    .single { it.active }
                    .id,
            )
            assertEquals(2L, store.read()?.savedAtEpochMs)
            assertNull(source.api.sessionChallenge.value)
            assertEquals(4, server.requestCount)
        }

    @Test
    fun `adding with the active cookie never assigns a challenge to A`() =
        runLoginTest {
            start()
            rejectLogin(403, "a", add = true)
            assertHealthyA()
        }

    @Test
    fun `first login challenge keeps the vault empty and automatic requests disabled`() =
        runLoginTest {
            start(signedIn = false)
            rejectLogin(414, "new", uid = UID_B)
            val state = model.state.value
            assertTrue(state.online)
            assertFalse(state.loggedIn)
            assertFalse(state.canReadTimeline)
            assertFalse(needsActiveProfileSync(state, challenged = false))
            assertTrue(store.listAccountsStrict().isEmpty())
            assertNull(store.read())
            assertNull(source.api.sessionChallenge.value)
            assertEquals(2, server.requestCount)
        }

    private suspend fun activateCWithSharedCookie(): AccountSummary {
        start()
        val previousScope = source.accountScope
        enqueueIdentity(UID_C)
        enqueueProfileB()
        assertTrue(model.saveSession(session("a", 2L)))
        assertEquals(2, server.requestCount)
        assertEquals("/ajax/config/get", server.takeRequest().path)
        assertEquals("/ajax/profile/info?uid=$UID_C", server.takeRequest().path)
        val accounts = store.listAccountsStrict()
        assertEquals(UID_A, accounts.single { !it.active }.uid)
        val current = accounts.single { it.active }
        assertEquals("微博 $UID_C", current.displayName)
        assertTrue(previousScope != source.accountScope)
        assertActiveC(current)
        return current
    }

    private suspend fun assertActiveC(expected: AccountSummary) {
        assertEquals(UID_C, source.ownUid)
        assertEquals(UID_C, expected.uid)
        assertEquals(expected, store.listAccountsStrict().single { it.active })
        val accounts = model.state.value.accounts
        assertEquals(expected, accounts.single { it.active })
        assertEquals(accountDatabaseName(expected.id).removeSuffix(".db"), source.accountScope)
    }

    private fun enqueueProfileA() {
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"user":{"id":"$UID_A","screen_name":"甲"}}}"""))
    }

    private fun enqueueProfileB() {
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"user":{"id":"$UID_B","screen_name":"乙"}}}"""))
    }

    private suspend fun assertProfileChallenge(
        status: Int,
        response: MockResponse = MockResponse().setResponseCode(status),
    ) {
        val before = server.requestCount
        enqueueIdentity(UID_A)
        server.enqueue(response)
        val client = loopbackClient(session("a"), null)
        val probe = resolveSessionUid(session("a"), true) { _, _ -> client }
        assertTrue(probe is UidProbeResult.Challenged)
        probe as UidProbeResult.Challenged
        assertEquals(UID_A, probe.resolvedUid)
        assertEquals(status, probe.challenge.status)
        assertEquals(probe.challenge, client.sessionChallenge.value)
        assertEquals(probe.challenge, client.emoji())
        assertEquals(before + 2, server.requestCount)
        assertProbePaths()
    }

    private fun assertProbePaths() {
        assertEquals("/ajax/config/get", server.takeRequest().path)
        assertEquals("/ajax/profile/info?uid=$UID_A", server.takeRequest().path)
    }

    private fun redirect(location: String) =
        MockResponse().setResponseCode(HTTP_MOVED_TEMP).addHeader("Location", location)

    private suspend fun start(
        includeB: Boolean = false,
        signedIn: Boolean = true,
    ) {
        if (signedIn) store.upsertAccount("a", UID_A, "甲", null, session("a"))
        if (includeB) store.upsertAccount("b", UID_B, "乙", null, session("b"), makeActive = false)
        val factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val app = RuntimeEnvironment.getApplication()
                    val instance = WeiboAppViewModel(app, onlineClientFactory = ::loopbackClient) { store }
                    return requireNotNull(modelClass.cast(instance))
                }
            }
        model = ViewModelProvider(models, factory)[WeiboAppViewModel::class.java]
        model.initialize(forceLoopback = false)
        awaitReady()
        if (!model.state.value.online) {
            model.setSource(true)
            awaitReady()
        }
        assertTrue(model.state.value.online)
        assertEquals(signedIn, model.state.value.loggedIn)
    }

    private suspend fun rejectLogin(
        status: Int,
        owner: String,
        uid: String? = null,
        add: Boolean = false,
    ) {
        val before = server.requestCount
        enqueueProbe(status, uid)
        assertFalse(model.saveSession(session(owner, 2L), addNewAccount = add))
        assertEquals("需要完成风控验证，请在登录页继续验证", model.state.value.message)
        assertEquals(before + if (uid == null) 1 else 2, server.requestCount)
    }

    private suspend fun assertRestoredA() {
        assertEquals(
            "a",
            model.state.value.accounts
                .single { it.active }
                .id,
        )
        assertEquals(UID_A, source.ownUid)
        assertEquals(1L, store.read()?.savedAtEpochMs)
        assertTrue(model.state.value.loggedIn)
        assertFalse(model.state.value.busy)
    }

    private suspend fun assertHealthyA() {
        assertRestoredA()
        assertNull(source.api.sessionChallenge.value)
        val before = server.requestCount
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{}}"""))
        assertTrue(source.request { source.api.emoji() } is ApiResult.Success)
        assertEquals(before + 1, server.requestCount)
    }

    private suspend fun switchToBAndAssertFrozen(status: Int) {
        model.switchAccount("b")
        awaitReady()
        assertEquals(
            "b",
            model.state.value.accounts
                .single { it.active }
                .id,
        )
        assertEquals(1L, store.read()?.savedAtEpochMs)
        assertFrozen(status)
    }

    private suspend fun assertFrozen(status: Int) {
        val challenge = requireNotNull(source.api.sessionChallenge.value)
        assertEquals(status, challenge.status)
        assertFalse(needsActiveProfileSync(model.state.value, challenged = true))
        val before = server.requestCount
        source.request {
            assertEquals(challenge, source.api.emoji())
            assertEquals(WeiboResult.Failure(challenge), source.api.unreadSummary())
            assertEquals(challenge, source.api.userProfile(requireNotNull(source.ownUid)))
            assertEquals(challenge, source.api.friends())
        }
        assertEquals(before, server.requestCount)
    }

    private fun enqueueProbe(
        status: Int,
        uid: String?,
    ) {
        if (uid != null) enqueueIdentity(uid)
        server.enqueue(MockResponse().setResponseCode(status).setBody("""{"ok":0}"""))
    }

    private fun enqueueIdentity(uid: String) {
        server.enqueue(MockResponse().setBody("""{"ok":1,"data":{"uid":"$uid"}}"""))
    }

    private fun loopbackClient(
        session: Session?,
        challenge: ApiResult.SessionChallenge?,
    ) = WeiboAjaxClient("http://127.0.0.1:${server.port}", session, allowLoopback = true, initialChallenge = challenge)

    private fun session(
        owner: String,
        time: Long = 1L,
    ) = Session("SUB=synthetic-$owner", "", DESKTOP_USER_AGENT, time, true)

    private suspend fun awaitReady() {
        while (model.state.value.busy) delay(5)
        assertTrue(model.state.value.ready)
    }

    private fun runLoginTest(test: suspend () -> Unit) =
        runBlocking {
            withTimeout(15_000) {
                val task = async { test() }
                while (!task.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(5)
                }
                task.await()
            }
        }

    private object SyntheticCipher : VaultCipher {
        override fun encrypt(payload: ByteArray) = payload.reversedArray()

        override fun decrypt(bytes: ByteArray) = bytes.reversedArray()
    }

    private companion object {
        const val UID_A = "1001"
        const val UID_B = "2002"
        const val UID_C = "3003"
    }
}
