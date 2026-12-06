package com.tuneplayer.app.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks the migrations against a real SQLite database.
 *
 * This is the one class of bug the JVM suite cannot catch: the migrations run
 * in every install that upgraded, but were only ever reasoned about. Each test
 * builds the old schema from the exported JSON, opens it through the migration,
 * and checks that user data survives.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        TunePlayerDatabase::class.java,
    )

    private val dbName = "migration-test.db"

    @Test
    fun migrate2To3_keepsPlaylistRowsAndAddsSongIndex() {
        helper.createDatabase(dbName, 2).use { v2 ->
            v2.execSQL(
                "INSERT INTO song (id, title, artist, album, durationMs, artworkUri, " +
                    "mediaUri, videoId, isLocal, isVideo, liked, inLibrary, dateAdded, playTime) " +
                    "VALUES ('yt:1', 'Title', 'Artist', '', 180000, '', '', 'vid1', 0, 0, 0, 0, 0, 0)",
            )
            v2.execSQL("INSERT INTO playlist (id, name, createdAt, position) VALUES ('p1', 'Mix', 1, 0)")
            v2.execSQL(
                "INSERT INTO playlist_song_map (playlistId, songId, position) VALUES ('p1', 'yt:1', 0)",
            )
        }

        helper.runMigrationsAndValidate(
            dbName,
            3,
            true,
            TunePlayerDatabase.MIGRATION_1_2,
            TunePlayerDatabase.MIGRATION_2_3,
        ).use { v3 ->
            // The row must survive the rebuild Room validates the schema against.
            v3.query("SELECT position FROM playlist_song_map WHERE songId = 'yt:1'").use { cursor ->
                assertEquals(1, cursor.count)
                cursor.moveToFirst()
                assertEquals(0, cursor.getInt(0))
            }
            // The point of the migration: the cascading FK child column is indexed.
            v3.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' " +
                    "AND name = 'index_playlist_song_map_songId'",
            ).use { cursor ->
                assertEquals(1, cursor.count)
            }
        }
    }

    @Test
    fun migrate3To4_dropsTheUnusedTablesAndKeepsEverythingElse() {
        helper.createDatabase(dbName, 3).use { v3 ->
            v3.execSQL(
                "INSERT INTO song (id, title, artist, album, durationMs, artworkUri, " +
                    "mediaUri, videoId, isLocal, isVideo, liked, inLibrary, dateAdded, playTime) " +
                    "VALUES ('yt:1', 'Title', 'Artist', '', 180000, '', '', 'vid1', 0, 0, 1, 0, 0, 5000)",
            )
            // The tables being dropped; a row shows the drop does not fail with
            // data present, which is the case a plain DELETE would miss.
            v3.execSQL("INSERT INTO lyrics (songId, source, timed, content, syncedBy) VALUES ('yt:1', 'YouTube', 0, 'text', '')")
            v3.execSQL(
                "INSERT INTO format (id, itag, mimeType, codecs, bitrate, sampleRate, contentLength, playbackUrl) " +
                    "VALUES ('yt:1', 251, 'audio/webm', 'opus', 128000, 48000, 1, NULL)",
            )
        }

        helper.runMigrationsAndValidate(
            dbName,
            4,
            true,
            TunePlayerDatabase.MIGRATION_3_4,
        ).use { v4 ->
            v4.query(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('lyrics', 'format')",
            ).use { cursor ->
                assertEquals(0, cursor.count)
            }
            // A dropped table must not take the song or its history with it.
            v4.query("SELECT liked, playTime FROM song WHERE id = 'yt:1'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
                assertEquals(5000L, cursor.getLong(1))
            }
        }
    }

    @Test
    fun migrate1To2_keepsPlayDataAndAddsEventIndex() {
        helper.createDatabase(dbName, 1).use { v1 ->
            v1.execSQL(
                "INSERT INTO song (id, title, artist, album, durationMs, artworkUri, " +
                    "mediaUri, videoId, isLocal, isVideo, liked, inLibrary, dateAdded, playTime) " +
                    "VALUES ('yt:1', 'Title', 'Artist', '', 180000, '', '', 'vid1', 0, 0, 1, 1, 111, 42000)",
            )
            v1.execSQL(
                "INSERT INTO event (songId, timestamp, playTime) VALUES ('yt:1', 1000, 0)",
            )
        }

        helper.runMigrationsAndValidate(
            dbName,
            2,
            true,
            TunePlayerDatabase.MIGRATION_1_2,
        ).use { v2 ->
            v2.query("SELECT liked, inLibrary, playTime FROM song WHERE id = 'yt:1'").use { cursor ->
                cursor.moveToFirst()
                assertEquals(1, cursor.getInt(0))
                assertEquals(1, cursor.getInt(1))
                assertEquals(42_000L, cursor.getLong(2))
            }
            // The index the migration adds must exist and be used for recents.
            v2.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_event_timestamp'",
            ).use { cursor ->
                assertEquals(1, cursor.count)
            }
        }
    }
}
