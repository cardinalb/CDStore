// Copyright 2026 Paul Shaw
// SPDX-License-Identifier: Apache-2.0

package com.cdstore.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Primary Room SQLite database (`cdstore.db`) for CDStore.
 *
 * Schema history (v1 -> v8):
 * - **v1**: Initial `cds` and `tracks` tables (with `tracks.cdId -> cds.id` `ON DELETE CASCADE`).
 * - **v2** ([MIGRATION_1_2]): Local cover filename (`cds.localCoverFileName`) and `cd_photos` table.
 * - **v3** ([MIGRATION_2_3]): `cds.purchasePrice` column for collection spend tracking.
 * - **v4** ([MIGRATION_3_4]): Discogs ID, purchase/valuation fields, tags, wishlist flag, loans, and play counts.
 * - **v5** ([MIGRATION_4_5]): Index on `cds(addedAtEpochMs)` for newest-first collection queries.
 * - **v6** ([MIGRATION_5_6]): Pressing/grading/ripping fields (`sleeveCondition`, `packagingType`,
 *   `matrixRunout`, `ifpiCode`, `isRipped`, `ripFormat`, `rippedDate`) plus `play_history`,
 *   `portfolio_snapshots`, and `pending_scans` tables.
 * - **v7** ([MIGRATION_6_7]): External-content FTS4 virtual table `tracks_fts` with Room sync triggers
 *   and initial index rebuild.
 * - **v8** ([MIGRATION_7_8]): Secondary indices on `cds(isWishlist)`, `cds(discogsReleaseId)`, and
 *   `cds(location)`.
 *
 * Exported JSON schemas are kept under version control (`exportSchema = true`) to validate
 * incremental migrations. No destructive fallback is enabled so user collections are preserved.
 */
@Database(
    entities = [
        CdEntity::class,
        TrackEntity::class,
        CdPhotoEntity::class,
        PlayHistoryEntity::class,
        PortfolioSnapshotEntity::class,
        PendingScanEntity::class,
        TrackFtsEntity::class
    ],
    version = 8,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class CdDatabase : RoomDatabase() {
    abstract fun cdDao(): CdDao

    companion object {
        const val DATABASE_VERSION = 8

        @Volatile
        private var INSTANCE: CdDatabase? = null

        /**
         * v1 -> v2: Adds offline cover art tracking (`cds.localCoverFileName`) and the `cd_photos`
         * child table with an `ON DELETE CASCADE` foreign key to `cds(id)` and `cdId` index.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cds ADD COLUMN localCoverFileName TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cd_photos` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `cdId` INTEGER NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `caption` TEXT NOT NULL,
                        `addedAtEpochMs` INTEGER NOT NULL,
                        FOREIGN KEY(`cdId`) REFERENCES `cds`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cd_photos_cdId` ON `cd_photos` (`cdId`)")
            }
        }

        /** v2 -> v3: Adds nullable `cds.purchasePrice` for tracking acquisition cost. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cds ADD COLUMN purchasePrice REAL")
            }
        }

        /**
         * v3 -> v4: Adds Discogs release linkage, purchase date/store, estimated market value,
         * comma-separated tags, wishlist flag, loan tracking, and aggregate play counters.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cds ADD COLUMN discogsReleaseId INTEGER")
                db.execSQL("ALTER TABLE cds ADD COLUMN purchaseDate TEXT")
                db.execSQL("ALTER TABLE cds ADD COLUMN purchaseStore TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN estimatedValue REAL")
                db.execSQL("ALTER TABLE cds ADD COLUMN tags TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN isWishlist INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE cds ADD COLUMN loanedTo TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN loanedDate TEXT")
                db.execSQL("ALTER TABLE cds ADD COLUMN playCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE cds ADD COLUMN lastPlayedEpochMs INTEGER")
            }
        }

        /** v4 -> v5: Indexes `cds(addedAtEpochMs)` to speed up default newest-first listing queries. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cds_addedAtEpochMs` ON `cds` (`addedAtEpochMs`)")
            }
        }

        /**
         * v5 -> v6: Adds collector pressing/grading/ripping columns to `cds` and creates the
         * `play_history` (with `ON DELETE CASCADE` to `cds`), `portfolio_snapshots`, and
         * `pending_scans` tables along with their query indices.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cds ADD COLUMN sleeveCondition TEXT NOT NULL DEFAULT 'UNSPECIFIED'")
                db.execSQL("ALTER TABLE cds ADD COLUMN packagingType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN matrixRunout TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN ifpiCode TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN isRipped INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE cds ADD COLUMN ripFormat TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cds ADD COLUMN rippedDate TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `play_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `cdId` INTEGER NOT NULL,
                        `playedAtEpochMs` INTEGER NOT NULL,
                        `note` TEXT NOT NULL,
                        FOREIGN KEY(`cdId`) REFERENCES `cds`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_history_cdId` ON `play_history` (`cdId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_history_playedAtEpochMs` ON `play_history` (`playedAtEpochMs`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `portfolio_snapshots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `recordedAtEpochMs` INTEGER NOT NULL,
                        `ownedCount` INTEGER NOT NULL,
                        `totalSpent` REAL NOT NULL,
                        `totalEstimatedValue` REAL NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_portfolio_snapshots_recordedAtEpochMs` ON `portfolio_snapshots` (`recordedAtEpochMs`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_scans` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `barcode` TEXT NOT NULL,
                        `normalizedBarcode` TEXT NOT NULL,
                        `scannedAtEpochMs` INTEGER NOT NULL,
                        `defaultCondition` TEXT NOT NULL,
                        `defaultLocation` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `lastError` TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pending_scans_normalizedBarcode` ON `pending_scans` (`normalizedBarcode`)")
            }
        }

        /**
         * v6 -> v7: Creates the external-content FTS4 virtual table `tracks_fts` backed by
         * `tracks`, installs Room's four content-sync triggers so SQLite keeps the index updated
         * on track inserts/updates/deletes, and runs the FTS4 `'rebuild'` command to populate the
         * index from pre-existing `tracks` rows.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // External-content FTS4 mirrors `tracks` by docid/rowid without duplicating text.
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `tracks_fts` USING FTS4(`title` TEXT NOT NULL, content=`tracks`)")
                // Trigger names and definitions must match Room's generated FTS content-sync schema.
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_BEFORE_UPDATE
                    BEFORE UPDATE ON `tracks` BEGIN
                        DELETE FROM `tracks_fts` WHERE `docid`=OLD.`rowid`;
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_BEFORE_DELETE
                    BEFORE DELETE ON `tracks` BEGIN
                        DELETE FROM `tracks_fts` WHERE `docid`=OLD.`rowid`;
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_AFTER_UPDATE
                    AFTER UPDATE ON `tracks` BEGIN
                        INSERT INTO `tracks_fts`(`docid`, `title`) VALUES (NEW.`rowid`, NEW.`title`);
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_tracks_fts_AFTER_INSERT
                    AFTER INSERT ON `tracks` BEGIN
                        INSERT INTO `tracks_fts`(`docid`, `title`) VALUES (NEW.`rowid`, NEW.`title`);
                    END
                    """.trimIndent()
                )
                // Backfill the FTS4 index for tracks that existed prior to v7.
                db.execSQL("INSERT INTO `tracks_fts`(`tracks_fts`) VALUES('rebuild')")
            }
        }

        /**
         * v7 -> v8: Adds indices on `cds(isWishlist)`, `cds(discogsReleaseId)`, and `cds(location)`
         * to speed up collection/wishlist tabs, Discogs deduplication, and shelf filtering.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cds_isWishlist` ON `cds` (`isWishlist`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cds_discogsReleaseId` ON `cds` (`discogsReleaseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_cds_location` ON `cds` (`location`)")
            }
        }

        /**
         * Returns the process-wide [CdDatabase] singleton, creating it with double-checked locking
         * and registering all explicit v1 -> v8 migrations.
         */
        fun getInstance(context: Context): CdDatabase {
            return INSTANCE ?: synchronized(this) {
                // Use applicationContext so the singleton never leaks an Activity reference.
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    CdDatabase::class.java,
                    "cdstore.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8
                    )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
