package com.tuneplayer.app.data.lyrics

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsCacheTest {

    private lateinit var cache: LyricsCache

    @Before
    fun setUp() {
        cache = LyricsCache(ApplicationProvider.getApplicationContext())
        cache.clear()
    }

    @Test
    fun putGetRoundTripsAndRemoveWorks() {
        val lookup = LyricsLookup(
            text = "[00:01.00] hello",
            synced = true,
            source = LyricsSource.Lrclib,
        )
        cache.put("track-1", lookup)
        assertEquals(lookup, cache.get("track-1"))

        cache.remove("track-1")
        assertNull(cache.get("track-1"))
    }

    @Test
    fun capEvictsOldestBeyondLimit() {
        repeat(501) { index ->
            cache.put(
                "track-$index",
                LyricsLookup(
                    text = "lyric $index",
                    synced = false,
                    source = LyricsSource.YouTube,
                ),
            )
        }
        val present = (0 until 501).count { cache.get("track-$it") != null }
        assertEquals(500, present)
        assertNotNull(cache.get("track-500"))
    }
}
