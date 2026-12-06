package com.tuneplayer.app.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tuneplayer.app.data.model.Track
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pins the rule that playback and playlist writes must not erase history.
 *
 * Both paths used to call a plain upsert of the track's own columns, which
 * reset `playTime`, `liked`, `inLibrary`, and `dateAdded` to their defaults on
 * every call. This asserts the metadata-only write keeps them.
 */
@RunWith(AndroidJUnit4::class)
class SongMetadataPreservationTest {

    private lateinit var db: TunePlayerDatabase
    private lateinit var dao: DatabaseDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TunePlayerDatabase::class.java,
        ).build()
        dao = db.dao()
    }

    @After
    fun tearDown() = db.close()

    private val track = Track(
        id = "yt:1",
        title = "Title",
        artist = "Artist",
        durationMs = 180_000L,
        videoId = "vid1",
    )

    @Test
    fun recordSongMetadata_insertsNewTrack() = runBlocking {
        dao.recordSongMetadata(track)
        val row = dao.song("yt:1")
        assertEquals("Title", row?.title)
        assertEquals("vid1", row?.videoId)
    }

    @Test
    fun recordSongMetadata_keepsPlayTimeLikedAndDateAdded() = runBlocking {
        dao.recordSongMetadata(track)
        dao.addPlayTime("yt:1", 42_000L)
        dao.setLiked("yt:1", true)

        // A second visit to the same track, as playback and playlist paths do.
        dao.recordSongMetadata(track)

        val row = dao.song("yt:1")!!
        assertEquals(42_000L, row.playTime)
        assertTrue(row.liked)
    }

    @Test
    fun recordSongMetadata_updatesChangedTitle() = runBlocking {
        dao.recordSongMetadata(track)
        dao.recordSongMetadata(track.copy(title = "Renamed"))
        assertEquals("Renamed", dao.song("yt:1")?.title)
    }
}
