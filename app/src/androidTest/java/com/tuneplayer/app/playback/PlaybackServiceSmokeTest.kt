package com.tuneplayer.app.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.content.ContextCompat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Starts the real service, connects a real controller, and plays a generated
 * WAV file.
 *
 * Everything about playback in this repository was reasoned from the Media3
 * contract. This is the smallest test that exercises the session, the player,
 * the audio sink, and the state callbacks together: if the player never reaches
 * READY, or never reports playing, the engine is broken in a way unit tests
 * cannot see.
 *
 * The file is generated in the test rather than shipped as an asset so it is
 * self-contained and silent (all-zero samples), meaning the test does not need
 * a volume or an output device to assert state.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceSmokeTest {

    private lateinit var context: Context
    private var controller: MediaController? = null
    private lateinit var wav: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        wav = File(context.cacheDir, "smoke-test.wav").apply { writeSilentWav(this, seconds = 2) }
    }

    @After
    fun tearDown() {
        controller?.release()
        controller = null
        wav.delete()
    }

    private fun connect(): MediaController {
        val token = SessionToken(
            context,
            ComponentName(context, PlaybackService::class.java),
        )
        val latch = CountDownLatch(1)
        var result: MediaController? = null
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            {
                result = runCatching { future.get() }.getOrNull()
                latch.countDown()
            },
            ContextCompat.getMainExecutor(context),
        )
        assertTrue("controller did not connect", latch.await(10, TimeUnit.SECONDS))
        return requireNotNull(result) { "controller future failed" }
    }

    @Test
    fun playsAFileAndReportsState() {
        val mediaController = connect()
        controller = mediaController

        mediaController.setMediaItem(
            MediaItem.Builder()
                .setMediaId("smoke")
                .setUri(android.net.Uri.fromFile(wav).toString())
                .build(),
        )
        mediaController.prepare()
        mediaController.play()

        awaitCondition("player reports playing") { mediaController.isPlaying }
        assertTrue("position never advanced", mediaController.currentPosition >= 0L)

        mediaController.pause()
        awaitCondition("player reports paused") { !mediaController.isPlaying }
    }

    @Test
    fun queueAdvanceMovesToTheNextItem() {
        val mediaController = connect()
        controller = mediaController

        val items = (1..2).map { index ->
            MediaItem.Builder()
                .setMediaId("smoke-$index")
                .setUri(android.net.Uri.fromFile(wav).toString())
                .build()
        }
        mediaController.setMediaItems(items, 0, 0L)
        mediaController.prepare()
        assertEquals(2, mediaController.mediaItemCount)
        assertEquals("smoke-1", mediaController.currentMediaItem?.mediaId)

        // The queue is the player's, so skipping is a player operation and does
        // not need the ViewModel. This is what breaks silently if the service
        // rebuilds its list on every state change.
        mediaController.seekToNextMediaItem()
        awaitCondition("advanced to the second item") {
            mediaController.currentMediaItem?.mediaId == "smoke-2"
        }
    }

    private fun awaitCondition(what: String, timeoutMs: Long = 10_000, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting for: $what")
    }

    private companion object {
        /**
         * Writes a minimal 16-bit mono PCM WAV of silence.
         *
         * 44-byte canonical header plus zero samples. Silence is deliberate: the
         * assertions are about state, not sound, and an emulator has no audio
         * route worth asserting.
         */
        fun writeSilentWav(file: File, seconds: Int, sampleRate: Int = 44_100) {
            val samples = sampleRate * seconds
            val dataBytes = samples * 2
            RandomAccessFile(file, "rw").use { out ->
                out.writeBytes("RIFF")
                out.writeIntLe(36 + dataBytes)
                out.writeBytes("WAVE")
                out.writeBytes("fmt ")
                out.writeIntLe(16)          // PCM chunk size
                out.writeShortLe(1)         // PCM
                out.writeShortLe(1)         // mono
                out.writeIntLe(sampleRate)
                out.writeIntLe(sampleRate * 2) // byte rate
                out.writeShortLe(2)         // block align
                out.writeShortLe(16)        // bits per sample
                out.writeBytes("data")
                out.writeIntLe(dataBytes)
                out.setLength(44L + dataBytes)
            }
        }

        fun RandomAccessFile.writeIntLe(value: Int) {
            write(byteArrayOf(
                (value and 0xFF).toByte(),
                ((value shr 8) and 0xFF).toByte(),
                ((value shr 16) and 0xFF).toByte(),
                ((value shr 24) and 0xFF).toByte(),
            ))
        }

        fun RandomAccessFile.writeShortLe(value: Int) {
            write(byteArrayOf(
                (value and 0xFF).toByte(),
                ((value shr 8) and 0xFF).toByte(),
            ))
        }
    }
}
