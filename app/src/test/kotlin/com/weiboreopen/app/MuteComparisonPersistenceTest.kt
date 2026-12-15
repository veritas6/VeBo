package com.weiboreopen.app

import android.app.Application
import com.weiboreopen.core.LoopbackFixtureServer
import com.weiboreopen.core.WeiboAjaxClient
import com.weiboreopen.core.WeiboDatabase
import com.weiboreopen.core.WeiboPayloads
import com.weiboreopen.core.WeiboRepository
import com.weiboreopen.core.WeiboResult
import com.weiboreopen.core.engine.MuteRule
import com.weiboreopen.core.engine.MuteRuleType
import com.weiboreopen.core.engine.TimelineEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MuteComparisonPersistenceTest {
    @Test
    fun `each rule filters only its target after database reopen and restores on deletion`() =
        runBlocking {
            val app = RuntimeEnvironment.getApplication()
            val databaseName = "mute-comparison-test.db"
            LoopbackFixtureServer(app.assets).use { server ->
                server.configureMuteComparison(true)
                try {
                    for (rule in comparisonRules()) {
                        withRoom(app, databaseName) { database ->
                            val repository = repository(server, database)
                            assertTrue(repository.refresh(FEED) is WeiboResult.Success)
                            repository.awaitVisible(ALL)
                            repository.putMuteRule(rule)
                            repository.awaitVisible(CONTROLS)
                            repository.setMuteRuleEnabled(rule.id, false)
                            repository.awaitVisible(ALL)
                            repository.setMuteRuleEnabled(rule.id, true)
                            repository.awaitVisible(CONTROLS)
                        }
                        withRoom(app, databaseName) { database ->
                            val repository = repository(server, database)
                            val restored = repository.observeMuteRules().first().single()
                            assertEquals(rule.type, restored.type)
                            assertEquals(rule.pattern, restored.pattern)
                            assertTrue(restored.enabled)
                            repository.awaitVisible(CONTROLS)
                            repository.deleteMuteRule(rule.id)
                            repository.awaitVisible(ALL)
                            assertTrue(repository.observeMuteRules().first().isEmpty())
                        }
                    }
                } finally {
                    app.deleteDatabase(databaseName)
                }
            }
        }

    private suspend fun withRoom(
        app: Application,
        name: String,
        block: suspend (WeiboDatabase) -> Unit,
    ) {
        val database = WeiboDatabase.open(app, name)
        try {
            block(database)
        } finally {
            database.close()
        }
    }

    private fun repository(
        server: LoopbackFixtureServer,
        database: WeiboDatabase,
    ) = WeiboRepository(WeiboAjaxClient(server.origin, allowLoopback = true), database, WeiboPayloads(server.origin))

    private suspend fun WeiboRepository.awaitVisible(expected: Set<String>) {
        withTimeout(5_000) {
            observeFeed(FEED).first { feed ->
                val visible = feed.entries.filterIsInstance<TimelineEntry.Post>().map { it.status.id }
                visible.size == expected.size && visible.toSet() == expected
            }
        }
    }

    private fun comparisonRules() =
        listOf(
            MuteRule("source", MuteRuleType.SOURCE, "离线来源甲"),
            MuteRule("name", MuteRuleType.USER_NAME, "规则样本"),
            MuteRule("id", MuteRuleType.USER_ID, "7605"),
            MuteRule("blocked", MuteRuleType.BLOCKED_USER, "7605"),
            MuteRule("topic", MuteRuleType.TOPIC, "规则主题"),
        )

    private companion object {
        const val FEED = "mute-comparison"
        val ALL = setOf("7803", "7802", "7801")
        val CONTROLS = setOf("7802", "7801")
    }
}
