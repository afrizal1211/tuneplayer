package com.tuneplayer.app.data.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks the v1 to v2 migration against a real SQLite database.
 *
 * This is the one class of bug the JVM suite cannot catch: the migration ran
 * in every install that upgraded, but was only ever reasoned about. The test
 * builds the v1 schema from the exported JSON, opens it through the migration,
 * and checks that the queue/stats data survives.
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
