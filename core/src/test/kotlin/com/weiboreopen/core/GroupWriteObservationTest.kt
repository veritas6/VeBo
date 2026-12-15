package com.weiboreopen.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class GroupWriteObservationTest {
    @Test
    fun `group write observation counts every request independently of its result`() =
        runBlocking {
            val log = CopyOnWriteArrayList<String>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = { log.add(it) }) { root.resolve(it).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                val unobserved = social.createFriendGroup("合成未启用观测").value()
                assertTrue(social.renameFriendGroup(unobserved.id, "合成未观测改名").success)
                assertTrue(social.deleteFriendGroup(unobserved.id).success)
                assertTrue(log.isEmpty())

                server.configureWriteDiagnostics(true)
                val before = groups(api, payloads)
                val group = social.createFriendGroup("合成计数创建").value()
                assertTrue(groups(api, payloads).any { it.id == group.id })
                assertTrue(social.renameFriendGroup(group.id, "合成计数改名").success)
                assertEquals("合成计数改名", groups(api, payloads).single { it.id == group.id }.name)
                assertTrue(social.deleteFriendGroup(group.id).success)
                assertEquals(before, groups(api, payloads))

                assertFalse(social.renameFriendGroup("503", "合成拒绝改名").success)
                assertFalse(social.deleteFriendGroup("503").success)
                assertEquals(before, groups(api, payloads))
                assertEquals(
                    listOf(
                        "draft_write_observation=enabled",
                        "group_write_observation=enabled",
                        "group_write=create",
                        "group_write=rename",
                        "group_write=delete",
                        "group_write=rename",
                        "group_write=delete",
                    ),
                    log,
                )
            }
        }

    @Test
    fun `allowed group rename can be rejected once without changing server state`() =
        runBlocking {
            val log = CopyOnWriteArrayList<String>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = { log.add(it) }) { root.resolve(it).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                server.configureWriteDiagnostics(true)
                val group = social.createFriendGroup("合成允许改名").value()
                val before = groups(api, payloads)
                server.failOnce("group-rename")
                assertFalse(social.renameFriendGroup(group.id, "合成新名").success)
                assertEquals(before, groups(api, payloads))
                assertEquals(1, log.count { it == "group_write=rename" })
                assertTrue(social.renameFriendGroup(group.id, "合成新名").success)
                assertEquals("合成新名", groups(api, payloads).single { it.id == group.id }.name)
                assertEquals(2, log.count { it == "group_write=rename" })
                assertEquals(
                    before.map { if (it.id == group.id) it.copy(name = "合成新名") else it },
                    groups(api, payloads),
                )
                assertEquals(1, log.count { it == "group_write_rejected=update" })
            }
        }

    @Test
    fun `create and delete reject only the matching operation once`() =
        runBlocking {
            val log = CopyOnWriteArrayList<String>()
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer(onDiagnostic = { log.add(it) }) { root.resolve(it).readBytes() }.use { server ->
                val api = WeiboAjaxClient(server.origin, allowLoopback = true)
                val social = SocialRepository(api)
                val payloads = WeiboPayloads(server.origin)
                server.configureWriteDiagnostics(true)
                val before = groups(api, payloads)
                server.failOnce("group-create")
                assertFalse(social.createFriendGroup("合成新组") is WeiboResult.Success)
                assertEquals(before, groups(api, payloads))
                val group = social.createFriendGroup("合成新组").value()
                assertEquals(2, log.count { it == "group_write=create" })
                assertEquals(1, log.count { it == "group_write_rejected=create" })
                server.failOnce("group-delete")
                assertTrue(social.renameFriendGroup(group.id, "合成改名").success)
                val renamed = groups(api, payloads)
                assertFalse(social.deleteFriendGroup(group.id).success)
                assertEquals(renamed, groups(api, payloads))
                assertTrue(social.deleteFriendGroup(group.id).success)
                assertEquals(before, groups(api, payloads))
                assertEquals(2, log.count { it == "group_write=delete" })
                assertEquals(1, log.count { it == "group_write_rejected=destroy" })
            }
        }

    @Test
    fun `group rejection requires write observation and can be reset`() =
        runBlocking {
            val root = File("../fixtures/sanitized")
            LoopbackFixtureServer { root.resolve(it).readBytes() }.use { server ->
                val social = SocialRepository(WeiboAjaxClient(server.origin, allowLoopback = true))
                server.failOnce("group-create")
                val group = social.createFriendGroup("合成普通组").value()
                server.configureWriteDiagnostics(true)
                server.failOnce("group-delete")
                server.failOnce(null)
                assertTrue(social.deleteFriendGroup(group.id).success)
            }
        }

    private suspend fun groups(
        api: WeiboAjaxClient,
        payloads: WeiboPayloads,
    ) = payloads.groups((api.groups() as ApiResult.Success).payload)

    private fun <T> WeiboResult<T>.value(): T = (this as WeiboResult.Success).value
}
