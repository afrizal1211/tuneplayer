package com.tuneplayer.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Progress lives outside the big UI state object so the 4 Hz position poll
 * does not copy it. These cases pin the rules the poll and the seek path
 * depend on: an update sets both fields, a reset clears them, and a seek can
 * move the position without touching the duration.
 */
class PlaybackProgressTest {

    @Test
    fun `update sets position and duration`() {
        val progress = PlaybackProgress()
        progress.update(positionMs = 12_000L, durationMs = 180_000L)
        assertEquals(12_000L, progress.positionMs)
        assertEquals(180_000L, progress.durationMs)
    }

    @Test
    fun `reset clears both fields`() {
        val progress = PlaybackProgress()
        progress.update(positionMs = 5L, durationMs = 6L)
        progress.reset()
        assertEquals(0L, progress.positionMs)
        assertEquals(0L, progress.durationMs)
    }

    @Test
    fun `position can be moved alone by a seek`() {
        val progress = PlaybackProgress()
        progress.update(positionMs = 1_000L, durationMs = 60_000L)
        progress.positionMs = 30_000L
        assertEquals(30_000L, progress.positionMs)
        assertEquals(60_000L, progress.durationMs)
    }
}
