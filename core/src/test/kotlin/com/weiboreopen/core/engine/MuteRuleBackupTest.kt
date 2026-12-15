package com.weiboreopen.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteRuleBackupTest {
    @Test
    fun `backup roundtrips all rule types and normalizes duplicates`() {
        val rules = MuteRuleType.entries.map { MuteRule(it.name, it, "Demo", enabled = false, createdAtMs = 123) }
        val withDuplicates =
            rules + MuteRule("new", MuteRuleType.KEYWORD, " demo ") + MuteRule("blank", MuteRuleType.SOURCE, "  ")
        assertEquals(rules, MuteRuleBackup.importJson(MuteRuleBackup.exportJson(withDuplicates)).getOrThrow())
        assertEquals(emptyList<MuteRule>(), MuteRuleBackup.importJson("[]").getOrThrow())
    }

    @Test
    fun `malformed backups and unsupported rule types fail`() {
        assertTrue(MuteRuleBackup.importJson("bad json").isFailure)
        assertTrue(MuteRuleBackup.importJson("{}").isFailure)
        assertTrue(MuteRuleBackup.importJson("""[{"id":"bad","type":"UNKNOWN","pattern":"x"}]""").isFailure)
    }
}
