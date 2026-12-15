package com.weiboreopen.core.engine

import kotlinx.serialization.json.Json

object MuteRuleBackup {
    private val json = Json { ignoreUnknownKeys = true }

    fun exportJson(rules: List<MuteRule>): String = json.encodeToString(rules)

    fun decodeJson(raw: String): Result<List<MuteRule>> = runCatching { json.decodeFromString<List<MuteRule>>(raw) }

    fun importJson(raw: String): Result<List<MuteRule>> =
        runCatching {
            json
                .decodeFromString<List<MuteRule>>(raw)
                .map { it.copy(pattern = it.pattern.trim()) }
                .filter { it.pattern.isNotBlank() }
                .distinctBy { it.type to it.pattern.lowercase() }
        }
}
