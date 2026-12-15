package com.tuneplayer.app.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tuneplayer.app.TunePlayerApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Starts the real service, connects a real controller, and plays a generated
 * WAV file.
 *
 * Everything about playback in this repository was reasoned from the Media3
 * contract. This is the smallest test that exercises the session, the player,
 * the audio sink and the state callbacks together: if the player never reaches
 * READY, or never reports playing, the engine is broken in a way the unit tests
 * cannot see.
 *
 * The file is generated in the test rather than shipped as an asset so it stays
 * self-contained, and silent so the assertions are about state, not sound.
 *
 * Controller calls run on the main thread. MediaController verifies that it is
 * used from its application thread, so a call from the instrumentation thread
 * throws; values the test polls are copied into volatile fields first.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceSmokeTest {

    private lateinit var context: Context
    private lateinit var wav: File
    private var controller: MediaController? = null

    @Volatile private var isPlaying = false
    @Volatile private var currentMediaId: String? = null
    @Volatile private var mediaItemCount = 0

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        wav = File(context.cacheDir, "smoke-test.wav").apply {
            writeSilentWav(this, seconds = 2)
        }
    }

    @After
    fun tearDown() {
        val connected = controller
        if (connected != null) {
            onMain { connected.release() }
        }
        controller = null
        wav.delete()
    }

    @Test
    fun playsAFileAndReportsPlayingAndPaused() {
        val mediaController = connect()

        onMain {
            mediaController.setMediaItem(itemFor(wav, "smoke-1"))
            mediaController.prepare()
            mediaController.play()
        }

        await("player reports playing") { isPlaying }
        onMain { mediaController.pause() }
        await("player reports paused") { !isPlaying }
    }

    @Test
    fun queueAdvanceMovesToTheNextItem() {
        val mediaController = connect()

        onMain {
            mediaController.setMediaItems(
                listOf(itemFor(wav, "smoke-1"), itemFor(wav, "smoke-2")),
                0,
                0L,
            )
            mediaController.prepare()
        }

        await("two items are queued") { mediaItemCount == 2 }
        assertEquals("smoke-1", currentMediaId)

        // Skipping is a player operation, so this is the service's own queue
        // behaviour and does not involve the ViewModel.
        onMain { mediaController.seekToNextMediaItem() }
        await("advanced to the second item") { currentMediaId == "smoke-2" }
    }

    @Test
    fun crossfadeEnabledStillAdvancesQueue() {
        val settings = (context.applicationContext as TunePlayerApp).settingsStore
        val trackFile = File(context.cacheDir, "smoke-crossfade.wav").apply {
            writeSilentWav(this, seconds = 3)
        }
        onMain {
            settings.crossfadeEnabled = true
            settings.crossfadeDurationSeconds = 1f
            settings.automixEnabled = false
        }
        PlaybackService.crossfadeHandoffSynchronousForTest = true
        try {
            val mediaController = connect()
            onMain {
                mediaController.setMediaItems(
                    listOf(itemFor(trackFile, "crossfade-1"), itemFor(trackFile, "crossfade-2")),
                    0,
                    0L,
                )
                mediaController.prepare()
                mediaController.play()
            }

            // This asserts the session-level handoff only. It does not claim
            // anything about audible blend quality or the secondary decoder.
            await("crossfade advanced to the second item", timeoutMs = 20_000) {
                currentMediaId == "crossfade-2"
            }
            assertEquals("crossfade-2", currentMediaId)
            // The transition fires when the primary takes the item; the
            // handoff ramp and cleanup run right after, so poll for the
            // secondary being released instead of asserting it instantly.
            await("secondary player released after handoff", timeoutMs = 10_000) {
                serviceRef()?.secondaryPlayerForTest() == null
            }
            // Once the second track is current the service must not arm another
            // blend for a nonexistent third item.
            assertEquals("crossfade-2", currentMediaId)
        } finally {
            PlaybackService.crossfadeHandoffSynchronousForTest = false
            onMain {
                settings.crossfadeEnabled = false
                settings.crossfadeDurationSeconds = 5f
            }
            trackFile.delete()
        }
    }

    /** The running service instance, for assertions on state the controller does not expose. */
    private fun serviceRef(): PlaybackService? = PlaybackService.lastInstance

    /** Runs [block] on the main thread, rethrowing whatever it threw. */
    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private fun connect(): MediaController {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val connected = MediaController.Builder(context, token).buildAsync()
            .get(15, TimeUnit.SECONDS)
        controller = connected
        connected.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                currentMediaId = mediaItem?.mediaId
            }

            override fun onEvents(player: Player, events: Player.Events) {
                // Snapshot on main so the test thread reads coherent values.
                mediaItemCount = player.mediaItemCount
            }
        })
        return connected
    }

    private fun itemFor(file: File, id: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setUri(Uri.fromFile(file).toString())
            .build()

    private fun await(what: String, timeoutMs: Long = 15_000, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting for: $what")
    }

    internal companion object {
        /**
         * Writes a minimal 16-bit mono PCM WAV of silence.
         *
         * 44-byte canonical header plus zero samples. Silence is deliberate: the
         * assertions are about player state, and an emulator has no audio route
         * worth asserting.
         */
        fun writeSilentWav(file: File, seconds: Int, sampleRate: Int = 44_100) {
            val dataBytes = sampleRate * seconds * 2
            RandomAccessFile(file, "rw").use { out ->
                out.writeBytes("RIFF")
                out.writeIntLe(36 + dataBytes)
                out.writeBytes("WAVE")
                out.writeBytes("fmt ")
                out.writeIntLe(16)              // PCM chunk size
                out.writeShortLe(1)             // PCM
                out.writeShortLe(1)             // mono
                out.writeIntLe(sampleRate)
                out.writeIntLe(sampleRate * 2)  // byte rate
                out.writeShortLe(2)             // block align
                out.writeShortLe(16)            // bits per sample
                out.writeBytes("data")
                out.writeIntLe(dataBytes)
                out.setLength(44L + dataBytes)
            }
        }

        fun RandomAccessFile.writeIntLe(value: Int) {
            write(
                byteArrayOf(
                    (value and 0xFF).toByte(),
                    ((value shr 8) and 0xFF).toByte(),
                    ((value shr 16) and 0xFF).toByte(),
                    ((value shr 24) and 0xFF).toByte(),
                ),
            )
        }

        fun RandomAccessFile.writeShortLe(value: Int) {
            write(
                byteArrayOf(
                    (value and 0xFF).toByte(),
                    ((value shr 8) and 0xFF).toByte(),
                ),
            )
        }
    }
}
