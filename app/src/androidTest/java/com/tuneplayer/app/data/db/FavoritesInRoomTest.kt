package com.tuneplayer.app.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tuneplayer.app.data.model.Track
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Likes were stored only in a preferences string set, so they vanished with the
 * prefs file and could not be joined with songs. `song.liked` is the authority
 * now; these cases pin the read path and the toggle.
 */
@RunWith(AndroidJUnit4::class)
class FavoritesInRoomTest {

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

    private fun track(id: String) = Track(id = id, title = "T$id", artist = "A")

    @Test
    fun likedSongIdsReturnsOnlyLikedTracks() = runBlocking {
        dao.setLikeFlag(track("a"), liked = true)
        dao.setLikeFlag(track("b"), liked = false)
        dao.setLikeFlag(track("c"), liked = true)
        assertEquals(setOf("a", "c"), dao.likedSongIds().toSet())
    }

    @Test
    fun unlikeRemovesTheTrack() = runBlocking {
        dao.setLikeFlag(track("a"), liked = true)
        dao.setLikeFlag(track("a"), liked = false)
        assertTrue(dao.likedSongIds().isEmpty())
    }

    @Test
    fun likingKeepsPlayHistory() = runBlocking {
        // Liking a track that already played must not reset its measured time.
        dao.recordSongMetadata(track("a"))
        dao.addPlayTime("a", 30_000L)
        dao.setLikeFlag(track("a"), liked = true)
        assertEquals(30_000L, dao.song("a")?.playTime)
        assertEquals(setOf("a"), dao.likedSongIds().toSet())
    }

    @Test
    fun legacyImportMarksAnUnknownId() = runBlocking {
        // A liked id from the old prefs set has no metadata and possibly no row.
        dao.insertLikeById("legacy:1")
        assertEquals(setOf("legacy:1"), dao.likedSongIds().toSet())
        // The placeholder must not claim to be in the library.
        assertFalse(dao.song("legacy:1")!!.inLibrary)
    }
}
