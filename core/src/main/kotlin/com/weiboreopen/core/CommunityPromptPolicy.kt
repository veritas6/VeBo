package com.weiboreopen.core

import java.time.LocalDate

private const val MINIMUM_AGE_MS = 7L * 86_400_000L
private const val MINIMUM_ACTIVE_DAYS = 3

data class CommunityPromptPolicy(
    val activeDays: Int = 0,
    val lastActive: LocalDate? = null,
    val dismissed: Boolean = false,
) {
    fun foreground(date: LocalDate): CommunityPromptPolicy =
        if (dismissed || (lastActive != null && !date.isAfter(lastActive))) {
            this
        } else {
            copy(activeDays = activeDays + 1, lastActive = date)
        }

    fun eligible(
        loggedIn: Boolean,
        installationAgeMs: Long,
    ): Boolean = loggedIn && !dismissed && activeDays >= MINIMUM_ACTIVE_DAYS && installationAgeMs >= MINIMUM_AGE_MS
}
