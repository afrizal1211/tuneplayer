package com.tuneplayer.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [
        SongEntity::class,
        PlaylistEntity::class,
        PlaylistSongMap::class,
        PlayCountEntity::class,
        SearchHistoryEntity::class,
        EventEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class TunePlayerDatabase : androidx.room.RoomDatabase() {
    abstract fun dao(): DatabaseDao

    companion object {
        @Volatile
        private var instance: TunePlayerDatabase? = null

        fun get(context: android.content.Context): TunePlayerDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    TunePlayerDatabase::class.java,
                    "tuneplayer.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                    .build().also { instance = it }
            }

        /**
         * v2: index event.timestamp for the recents query and cap the log.
         * Room auto-creates the new indices during migration; the prune
         * keeps old installs from carrying an ever-growing event table.
         */
        /**
         * v5: per-track resume position.
         *
         * `song.resumePositionMs` remembers where an explicit replay should
         * start. It is a measured column like `playTime`: descriptive
         * refreshes never touch it.
         */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE song ADD COLUMN resumePositionMs INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /**
         * v4: drop the `format` and `lyrics` tables.
         *
         * Both were declared, exported, and never written or read by the running
         * app. Lyrics live in `LyricsCache` (a preferences file read
         * synchronously when the track changes, which a suspend DAO read could
         * not do); stream format details come from the player's own `Tracks`
         * callback and are not cached at all. Keeping empty tables made a reader
         * believe both were supported.
         */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                // No data can be lost: nothing in these tables was ever written.
                db.execSQL("DROP TABLE IF EXISTS `format`")
                db.execSQL("DROP TABLE IF EXISTS `lyrics`")
            }
        }

        /**
         * v3: index the `playlist_song_map.songId` foreign key.
         *
         * The key cascades on delete, and SQLite has to find the child rows for
         * every deleted song. Without an index that is a full scan of the map.
         * The index is created from the entity now, so the exported schema
         * already describes it; this statement upgrades existing installs.
         */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_playlist_song_map_songId " +
                        "ON playlist_song_map(songId)",
                )
            }
        }

        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_event_timestamp ON event(timestamp)")
                // Keep the newest 5,000 events; the stats screens read at most 100.
                db.execSQL(
                    "DELETE FROM event WHERE id NOT IN " +
                        "(SELECT id FROM event ORDER BY timestamp DESC LIMIT 5000)",
                )
            }
        }
    }
}
