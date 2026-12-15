package com.weiboreopen.core

import com.weiboreopen.core.engine.MuteRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface WeiboMuteRules {
    fun observeMuteRules(): Flow<List<MuteRule>>

    suspend fun putMuteRule(rule: MuteRule)

    suspend fun setMuteRuleEnabled(
        id: String,
        enabled: Boolean,
    )

    suspend fun deleteMuteRule(id: String)
}

internal class MuteRulesRepository(
    private val dao: MuteRuleDao,
) : WeiboMuteRules {
    override fun observeMuteRules(): Flow<List<MuteRule>> =
        dao.observeMuteRules().map { rows -> rows.mapNotNull(MuteRuleEntity::toRule) }

    override suspend fun putMuteRule(rule: MuteRule) = dao.putMuteRule(rule.toEntity())

    override suspend fun setMuteRuleEnabled(
        id: String,
        enabled: Boolean,
    ) = dao.setMuteRuleEnabled(id, enabled)

    override suspend fun deleteMuteRule(id: String) = dao.deleteMuteRule(id)
}
