package com.tuneplayer.app.playback

import org.junit.Assert.assertEquals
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
        assertEquals(listOf("local:2", "local:1", "yt:remote"), ids)
        assertEquals(0, index)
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
