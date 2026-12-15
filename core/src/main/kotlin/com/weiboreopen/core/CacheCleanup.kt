package com.weiboreopen.core

import androidx.sqlite.db.SupportSQLiteDatabase

internal fun SupportSQLiteDatabase.clearCachedRows(includeAccountData: Boolean) {
    listOf(
        "FeedEntryEntity",
        "FeedGapEntity",
        "StatusEntity",
        "ReadAnchorEntity",
        "EmojiEntity",
        "MessageCacheEntity",
    ).forEach {
        execSQL("DELETE FROM $it")
    }
    execSQL("UPDATE FeedPreferenceEntity SET nextCursor = NULL, paginationInitialized = 0")
    if (includeAccountData) {
        execSQL("DELETE FROM DraftEntity")
        execSQL("DELETE FROM MuteRuleEntity")
        execSQL("DELETE FROM BrowseHistoryEntity")
        execSQL("DELETE FROM SearchHistoryEntity")
        execSQL("DELETE FROM SentCommentEntity")
    }
}
