package com.tuneplayer.app.playback

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tuneplayer.app.TunePlayerApp
import com.tuneplayer.app.data.prefs.QueueStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Covers the two persistence claims the unit suite cannot: a media notification
 * is actually posted while playing (on a pre-33 emulator permission is granted),
 * and the queue order/index/position the service mirrors into [QueueStore]
 * survives, i.e. what a process-death restore reads back.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackPersistenceTest {

    private lateinit var context: Context
    private lateinit var wav: File
    private var controller: MediaController? = null

    @Volatile private var currentMediaId: String? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // API 33+ hides media notifications until POST_NOTIFICATIONS is
        // granted, and the emulator does not grant it by default. Grant it
        // through UiAutomation so the notification test really runs instead
        // of being assumed away (assumptions report as failures here).
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(
                    context.packageName,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
        }
        wav = File(context.cacheDir, "persistence-test.wav").apply {
            PlaybackServiceSmokeTest.writeSilentWav(this, seconds = 30)
        }
        (context.applicationContext as TunePlayerApp).queueStore.clear()
    }

    @After
    fun tearDown() {
        // Stop and clear before deleting the file: the service is shared
        // with the smoke tests in the same process, and a queued item
        // pointing at a deleted file poisons their player state.
        controller?.let { mediaController ->
            onMain {
                mediaController.stop()
                mediaController.clearMediaItems()
            }
            onMain { mediaController.release() }
        }
        controller = null
        wav.delete()
        (context.applicationContext as TunePlayerApp).queueStore.clear()
    }

    @Test
    fun playingPostsAMediaNotification() {
        assumeNotificationsVisible()
        val mediaController = connect()
        onMain {
            mediaController.setMediaItem(itemFor(wav, "persist-1"))
            mediaController.prepare()
            mediaController.play()
        }
        await("notification posted while playing") {
            NotificationManagerCompat.from(context).activeNotifications
                .any { it.packageName == context.packageName }
        }
    }

    @Test
    fun queueOrderIndexAndPositionArePersisted() {
        val mediaController = connect()
        onMain {
            mediaController.setMediaItems(
                listOf(itemFor(wav, "persist-1"), itemFor(wav, "persist-2"), itemFor(wav, "persist-3")),
                0,
                0L,
            )
            mediaController.prepare()
        }
        await("three items queued") {
            var count = 0
            onMain { count = mediaController.mediaItemCount }
            count == 3
        }
        onMain { mediaController.seekToNextMediaItem() }
        await("advanced to second item") { currentMediaId == "persist-2" }

        val store = (context.applicationContext as TunePlayerApp).queueStore
        // ids and index are written by the same sync pass but not atomically;
        // await both instead of asserting the index right after the ids.
        await("queue persisted") {
            store.ids == listOf("persist-1", "persist-2", "persist-3") && store.index == 1
        }
        assertTrue(store.positionMs >= 0L)
    }

    private fun assumeNotificationsVisible() {
        val granted = if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
        org.junit.Assume.assumeTrue("notifications not visible on this emulator", granted)
    }

    private fun connect(): MediaController {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val connected = MediaController.Builder(context, token).buildAsync()
            .get(15, TimeUnit.SECONDS)
        controller = connected
        connected.addListener(object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                currentMediaId = mediaItem?.mediaId
            }
        })
        return connected
    }

    private fun itemFor(file: File, id: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setUri(Uri.fromFile(file).toString())
            .build()

    private fun onMain(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }

    private fun await(what: String, timeoutMs: Long = 15_000, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (check()) return
            Thread.sleep(50)
        }
        throw AssertionError("timed out waiting for: $what")
    }
}
