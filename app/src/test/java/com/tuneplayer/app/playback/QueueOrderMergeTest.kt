package com.tuneplayer.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The service mirrors the player's order back into the saved queue. These cases
 * pin the two rules that matter: the player decides the order, and ids the
 * player never received are not deleted.
 */
class QueueOrderMergeTest {

    @Test
    fun `player order wins over saved order`() {
        val (ids, index) = mergeSavedQueueOrder(
            played = listOf("c", "a", "b"),
            saved = listOf("a", "b", "c"),
            currentId = "a",
            currentIndex = 1,
        )
        assertEquals(listOf("c", "a", "b"), ids)
        assertEquals(1, index)
    }

    @Test
    fun `ids the player never received are kept after the played ones`() {
        // "yt:remote" was queued but had no URI, so it never reached the player.
        val (ids, index) = mergeSavedQueueOrder(
            played = listOf("local:2"),
            saved = listOf("local:1", "local:2", "yt:remote"),
            currentId = "local:2",
            currentIndex = 0,
        )
        // The player holds a subsequence of the queue, not a permutation, so
        // the saved order is already correct and must not be rearranged.
        assertEquals(listOf("local:1", "local:2", "yt:remote"), ids)
        // The current item is tracked by id, so the index follows the track.
        assertEquals(1, index)
    }

    @Test
    fun `a shuffled player override still wins over the saved order`() {
        // Shuffle makes the player hold every id, reordered; that order is real.
        val (ids, _) = mergeSavedQueueOrder(
            played = listOf("b", "c", "a"),
            saved = listOf("a", "b", "c"),
            currentId = "c",
            currentIndex = 1,
        )
        assertEquals(listOf("b", "c", "a"), ids)
    }

    @Test
    fun `subsequence check ignores gaps`() {
        assertTrue(isSubsequenceOf(listOf("a", "c"), listOf("a", "b", "c")))
        assertFalse(isSubsequenceOf(listOf("c", "a"), listOf("a", "b", "c")))
    }

    @Test
    fun `next unresolved index skips ids the player already holds`() {
        assertEquals(
            1,
            nextUnresolvedQueueIndex(
                queueIds = listOf("a", "b", "c"),
                playerIds = listOf("a"),
                currentQueueIndex = 0,
            ),
        )
        // Nothing ahead of the cursor is missing.
        assertNull(
            nextUnresolvedQueueIndex(
                queueIds = listOf("a", "b"),
                playerIds = listOf("a", "b"),
                currentQueueIndex = 0,
            ),
        )
    }

    @Test
    fun `empty player keeps the saved queue and its index`() {
        val (ids, index) = mergeSavedQueueOrder(
            played = emptyList(),
            saved = listOf("a", "b", "c"),
            currentId = null,
            currentIndex = 2,
        )
        assertEquals(listOf("a", "b", "c"), ids)
        assertEquals(2, index)
    }

    @Test
    fun `unknown current id falls back to the player index`() {
        val (_, index) = mergeSavedQueueOrder(
            played = listOf("a", "b"),
            saved = listOf("a", "b"),
            currentId = "gone",
            currentIndex = 1,
        )
        assertEquals(1, index)
    }

    @Test
    fun `index stays inside the merged list`() {
        val (ids, index) = mergeSavedQueueOrder(
            played = emptyList(),
            saved = emptyList(),
            currentId = "a",
            currentIndex = 7,
        )
        assertEquals(emptyList<String>(), ids)
        assertEquals(0, index)
    }
}
