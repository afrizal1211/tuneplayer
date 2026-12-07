package com.tuneplayer.app.ui.viewmodel

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tuneplayer.app.TunePlayerApp
import com.tuneplayer.app.data.db.SongEntity
import com.tuneplayer.app.ui.TunePlayerViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks that a saved queue of remote tracks is rebuilt from Room rather than
 * dropped when the tracks are not in the current search results.
 *
 * This does not kill the process: the pref file and the song rows are what a
 * new process would see, and the ViewModel under test is created after both are
 * seeded. The real process-death path still needs a device.
 */
@RunWith(AndroidJUnit4::class)
class QueueRestoreTest {

    private lateinit var app: TunePlayerApp
    private lateinit var ids: List<String>

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext() as TunePlayerApp
        val stamp = System.currentTimeMillis()
        ids = listOf("yt:restore-$stamp-a", "yt:restore-$stamp-b")
    }

    @After
    fun tearDown() {
        onMain { app.queueStore.clear() }
    }

    @Test
    fun restoresRemoteQueueFromRoomInSavedOrder() {
        runBlocking {
            ids.forEach { id ->
                app.database.dao().insertSongIfAbsent(
                    SongEntity(
                        id = id,
                        title = "Restored $id",
                        artist = "Artist",
                        videoId = id.removePrefix("yt:"),
                    ),
                )
            }
        }
        onMain {
            app.queueStore.ids = ids
            app.queueStore.index = 0
            app.queueStore.positionMs = 0L
        }

        lateinit var viewModel: TunePlayerViewModel
        onMain { viewModel = TunePlayerViewModel(app) }
        try {
            await("controller connection") {
                var connected = false
                onMain { connected = viewModel.controller != null }
                connected
            }

            // A remote queue waits for the local scan; the scan has no meaning
            // in this test, so mark it done and trigger the same restore path.
            onMain {
                viewModel.localLoadCompleted = true
                viewModel.maybeRestoreQueue()
            }

            await("queue restored from the saved ids") {
                var restored = emptyList<String>()
                onMain { restored = viewModel.uiState.playbackQueue.map { it.id } }
                restored == ids
            }
            var current: String? = null
            var index = -1
            onMain {
                current = viewModel.uiState.currentTrack?.id
                index = viewModel.uiState.queueIndex
            }
            assertEquals(ids[0], current)
            assertEquals(0, index)
        } finally {
            // onCleared() is protected on AndroidViewModel; release the client
            // the same way the ViewModel does when its owner is destroyed.
            onMain { viewModel.controller?.release() }
        }
    }

    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private fun await(what: String, timeoutMs: Long = 20_000, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting for: $what")
    }
}
