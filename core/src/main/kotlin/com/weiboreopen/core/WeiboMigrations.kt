package com.weiboreopen.core

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

val MIGRATION_6_7: Migration =
    object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DELETE FROM `FeedEntryEntity` WHERE `feedKey` LIKE 'group:%'")
            db.execSQL("DELETE FROM `FeedGapEntity` WHERE `feedKey` LIKE 'group:%'")
            db.execSQL("DELETE FROM `ReadAnchorEntity` WHERE `feedKey` LIKE 'group:%'")
            db.execSQL(
                "UPDATE `FeedPreferenceEntity` SET `nextCursor` = NULL, `paginationInitialized` = 0 " +
                    "WHERE `feedKey` LIKE 'group:%'",
            )
        }
    }

val MIGRATION_5_6: Migration =
    object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `MessageCacheEntity` (`cacheKey` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, " +
                    "`updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`cacheKey`))",
            )
        }
    }

val MIGRATION_4_5: Migration =
    object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `SentCommentEntity` (`id` TEXT NOT NULL, `statusId` TEXT NOT NULL, " +
                    "`text` TEXT NOT NULL, `sentAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
        }
    }

val MIGRATION_3_4: Migration =
    object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE `BrowseHistoryEntity` (`statusId` TEXT NOT NULL, `viewedAtMs` INTEGER NOT NULL, " +
                    "`statusJson` TEXT NOT NULL, PRIMARY KEY(`statusId`))",
            )
            db.execSQL(
                "CREATE TABLE `SearchHistoryEntity` (`query` TEXT NOT NULL, `searchedAtMs` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`query`))",
            )
        }
    }

val MIGRATION_2_3: Migration =
    object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `DraftEntity` ADD COLUMN `optionsJson` TEXT")
        }
    }

val MIGRATION_1_2: Migration =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `StatusEntity` ADD COLUMN `statusJson` TEXT")
            db.execSQL("ALTER TABLE `FeedGapEntity` ADD COLUMN `nextCursor` TEXT")
            db.execSQL("ALTER TABLE `FeedGapEntity` ADD COLUMN `gapId` TEXT")
            db.execSQL("ALTER TABLE `ReadAnchorEntity` ADD COLUMN `updatedAtMs` INTEGER NOT NULL DEFAULT 0")
            db.execSQL(
                "CREATE TABLE `MuteRuleEntity` (`id` TEXT NOT NULL, `type` TEXT NOT NULL, `pattern` TEXT NOT NULL, " +
                    "`enabled` INTEGER NOT NULL, `createdAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE TABLE `DraftEntity` (`id` TEXT NOT NULL, `mode` TEXT NOT NULL, `targetStatusId` TEXT, " +
                    "`targetCommentId` TEXT, `text` TEXT NOT NULL, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            db.execSQL(
                "CREATE TABLE `FeedPreferenceEntity` (`feedKey` TEXT NOT NULL, `sortOrder` TEXT NOT NULL, " +
                    "`filterAds` INTEGER NOT NULL, `nextCursor` TEXT, " +
                    "`paginationInitialized` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`feedKey`))",
            )
        }
    }
