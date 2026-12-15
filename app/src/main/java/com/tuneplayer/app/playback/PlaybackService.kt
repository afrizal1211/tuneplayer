package com.tuneplayer.app.playback

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.tuneplayer.app.TunePlayerApp
import com.tuneplayer.app.data.prefs.SettingsStore
import com.tuneplayer.app.log.LogCatcher
import com.tuneplayer.app.playback.smart.TempoEstimator
import com.tuneplayer.app.playback.smart.TransitionPlan
import com.tuneplayer.app.playback.smart.TransitionPlanner
import com.tuneplayer.app.playback.smart.TransitionStyle
import com.tuneplayer.app.playback.smart.TransitionTrackInfo
import com.tuneplayer.app.ui.AudioEffects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Whether two media items belong to the same album by the same artist. */
internal fun sameAlbum(left: MediaItem, right: MediaItem): Boolean {
    val leftAlbum = left.mediaMetadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
    val rightAlbum = right.mediaMetadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
    if (leftAlbum == null || rightAlbum == null || leftAlbum != rightAlbum) return false
    val leftArtist = left.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }
    val rightArtist = right.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }
    return leftArtist == null || rightArtist == null || leftArtist == rightArtist
}

/**
 * Merges the player's real queue order with the ids saved before the process
 * died, and returns the resulting order plus the index of the current item.
 *
 * The player's list is authoritative for order because shuffle reorders its
 * timeline. Ids it does not hold are kept after it: a remote track with no
 * cached URI is in the user's queue but never reached the player, and dropping
 * it would delete part of that queue.
 */
internal fun mergeSavedQueueOrder(
    played: List<String>,
    saved: List<String>,
    currentId: String?,
    currentIndex: Int = 0,
): Pair<List<String>, Int> {
    if (played.isEmpty()) return saved to currentIndex.coerceIn(0, saved.lastIndex.coerceAtLeast(0))
    val playedIds = played.toSet()
    // A remote track that was never resolved is queued but not in the player,
    // so the player holds a subsequence of the saved order rather than a
    // permutation of it. Appending the leftovers would move every remote track
    // behind the local ones and scramble the queue; keep the saved order.
    val merged = if (isSubsequenceOf(played, saved)) saved else played + saved.filterNot { it in playedIds }
    val index = currentId?.let(merged::indexOf)?.takeIf { it >= 0 } ?: currentIndex
    return merged to index.coerceIn(0, merged.lastIndex)
}

/** True when [candidate] appears in [source] in the same order, gaps allowed. */
internal fun isSubsequenceOf(candidate: List<String>, source: List<String>): Boolean {
    if (candidate.isEmpty()) return true
    var cursor = 0
    for (id in source) {
        if (id == candidate[cursor]) {
            cursor += 1
            if (cursor == candidate.size) return true
        }
    }
    return false
}

/**
 * Index of the next queue entry the player cannot play yet.
 *
 * The player only receives items whose stream URI is already known, so a queue
 * of remote tracks is handed over in pieces. This finds the next id that is
 * still missing from the player, which is the entry to resolve before the
 * player runs out of items.
 */
internal fun nextUnresolvedQueueIndex(
    queueIds: List<String>,
    playerIds: Collection<String>,
    currentQueueIndex: Int,
): Int? {
    val played = playerIds.toSet()
    return (currentQueueIndex + 1 until queueIds.size)
        .firstOrNull { queueIds[it] !in played }
}

/**
 * Keys shared between the ViewModel that builds the queue and the playback
 * service that reads it.
 */
object PlaybackKeys {
    /**
     * MediaItem extras key carrying the track's duration in milliseconds.
     * Crossfade planning needs the incoming track's length before the service
     * has prepared it, and ExoPlayer only knows the length once it has.
     */
    const val EXTRA_TRACK_DURATION_MS = "com.tuneplayer.app.TRACK_DURATION_MS"
}

class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private var playbackErrorHandler: PlaybackErrorHandler? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var secondaryPlayer: ExoPlayer? = null
    private var crossfadeJob: Job? = null
    private var crossfadeTriggerJob: Job? = null
    private var isCrossfading = false
    private var crossfadeTargetIndex = C.INDEX_UNSET
    private var crossfadeTargetMediaId: String? = null
    private var crossfadeOutgoingMediaId: String? = null
    private var crossfadeBaseVolume = 1f
    private var crossfadePlaybackRequested = false
    /** In-flight tempo decodes, keyed by media id so the two tracks of a pair do not cancel each other. */
    private val tempoWarmJobs = mutableMapOf<String, Job>()

    private val settingsStore: SettingsStore
        get() = (application as TunePlayerApp).settingsStore

    /**
     * Effects live here, not in the UI: the ExoPlayer session belongs to this
     * service and keeps playing while the activity is gone. The UI only writes
     * preferences; this listener applies them to the live session.
     */
    private val audioSettingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applyAudioSettings() }

    /**
     * Lets the system (media button, Android Auto) resume the saved queue
     * after this process died, without opening the UI first. Items are
     * rebuilt from QueueStore ids resolved against downloads and Room;
     * unresolved remote entries are skipped rather than queued broken.
     */
    @OptIn(UnstableApi::class)
    private val sessionCallback = object : MediaSession.Callback {
        override fun onPlaybackResumption(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            scope.launch {
                runCatching { buildResumptionItems() }
                    .onSuccess { items ->
                        if (!future.isDone) future.set(items)
                    }
                    .onFailure { error ->
                        if (!future.isDone) future.setException(error)
                    }
            }
            // If the service dies while building, complete the future or
            // the system waits on a resumption that will never arrive.
            scope.coroutineContext[Job]?.invokeOnCompletion {
                if (!future.isDone) future.cancel(false)
            }
            return future
        }
    }

    private val youtubeIdRegex = Regex("^[A-Za-z0-9_-]{11}$")

    /** Fresh stream URL for a queued remote track, or null if unresolvable. */
    private suspend fun resolveRemoteUri(
        app: TunePlayerApp,
        song: com.tuneplayer.app.data.db.SongEntity?,
        queueId: String,
    ): String? {
        val videoId = song?.videoId?.takeIf { it.isNotBlank() }
            ?: queueId.takeIf { youtubeIdRegex.matches(it) }
            ?: return null
        return runCatching {
            val resolved = app.youTubeMusicRepository.resolveAudio(
                videoId,
                settingsStore.youtubeAudioQuality,
            )
            StreamHeaders.put(resolved.url, resolved.headers)
            resolved.url
        }.getOrNull()
    }

    private suspend fun buildResumptionItems(): MediaSession.MediaItemsWithStartPosition {
        val empty = MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0L)
        val app = application as TunePlayerApp
        val ids = app.queueStore.ids
        if (ids.isEmpty()) return empty
        val savedIndex = app.queueStore.index.coerceIn(0, ids.lastIndex)
        val savedPosition = app.queueStore.positionMs.coerceAtLeast(0L)
        val songs = runCatching {
            // Chunked: a library-sized queue can exceed SQLite's bind
            // variable limit in a single IN (...) query.
            ids.chunked(500).flatMap { chunk -> app.database.dao().songsByIds(chunk) }
        }
            .getOrDefault(emptyList())
            .associateBy { it.id }
        val items = mutableListOf<MediaItem>()
        val resolveDeadline = SystemClock.elapsedRealtime() + REMOTE_RESOLVE_BUDGET_MS
        var remoteResolved = 0
        for (id in ids) {
            val song = songs[id]
            val localUri = app.offlineDownloadManager.localUri(id)
                ?: song?.mediaUri?.takeIf { it.isNotBlank() }
            // Remote entries have no durable URI: resolve fresh, bounded by
            // count and time so resumption cannot hang on a long queue.
            val uri = localUri ?: if (remoteResolved < MAX_REMOTE_RESOLVES &&
                SystemClock.elapsedRealtime() < resolveDeadline
            ) {
                resolveRemoteUri(app, song, id)?.also { remoteResolved++ }
            } else {
                null
            }
            if (uri == null) continue
            items += MediaItem.Builder()
                .setMediaId(id)
                .setUri(uri)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(song?.title?.takeIf { it.isNotBlank() } ?: id)
                        .setArtist(song?.artist?.takeIf { it.isNotBlank() })
                        .setAlbumTitle(song?.album?.takeIf { it.isNotBlank() })
                        .setArtworkUri(
                            song?.artworkUri?.takeIf { it.isNotBlank() }?.let(Uri::parse),
                        )
                        .build(),
                )
                .build()
        }
        if (items.isEmpty()) return empty
        val startIndex = items.indexOfFirst { it.mediaId == ids[savedIndex] }
            .takeIf { it >= 0 } ?: 0
        val startPosition =
            if (items[startIndex].mediaId == ids[savedIndex]) savedPosition else 0L
        return MediaSession.MediaItemsWithStartPosition(items, startIndex, startPosition)
    }

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyAudioSettings()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // Saved queue order must follow what the listener actually hears;
            // a restored queue should come back in the same order.
            syncQueueOrderFromPlayer()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            syncQueueOrderFromPlayer()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            // Covers an item being skipped or removed by the error handler:
            // the timeline shrinks while the UI's queue keeps its own list.
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                syncQueueOrderFromPlayer()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            scheduleCrossfade()
            syncQueueOrderFromPlayer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) scheduleCrossfade()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) scheduleCrossfade()
        }

        override fun onPlayerError(error: PlaybackException) {
            // YouTube stream URLs are short-lived: a 403 mid-queue is almost
            // always an expired URL, not a dead track. Re-resolve once; if
            // that still fails, skip forward instead of stalling the queue.
            val handler = playbackErrorHandler
                ?: PlaybackErrorHandler(this@PlaybackService, playerRef = { player })
                    .also { playbackErrorHandler = it }
            handler.handle(error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        lastInstance = this

        // A previous service instance may have died without releasing its
        // effects. Start from a clean slate; sessions can be reused.
        AudioEffects.release()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(createMediaSourceFactory())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Keeps the CPU/network awake during screen-off streaming so a
            // sleeping device cannot stall playback mid-track.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        this.player = player
        player.addListener(playerListener)
        settingsStore.registerListener(audioSettingsListener)
        applyAudioSettings()

        mediaSession = MediaSession.Builder(this, player)
            .setCallback(sessionCallback)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, com.tuneplayer.app.MainActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        addCategory(Intent.CATEGORY_LAUNCHER)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
    }

    /**
     * The media source both the session player and the crossfade peer read
     * from: HTTP with YouTube's headers, plus content://, file:// and
     * https:// for local files.
     */
    private fun createMediaSourceFactory(): DefaultMediaSourceFactory {
        // A streaming URL is signed against the exact headers it was minted
        // with, and those differ per client identity. Sending one hardcoded
        // User-Agent for every URL gets the others refused, so the headers the
        // resolver captured are attached per URL; only URLs with no captured
        // headers fall back to these.
        val defaultHeaders = mapOf(
            "Referer" to "https://music.youtube.com/",
            "Origin" to "https://music.youtube.com",
            "Accept-Language" to "en-US,en;q=0.9",
        )
        val http = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(defaultHeaders)
            .setAllowCrossProtocolRedirects(true)
        return DefaultMediaSourceFactory(
            DefaultDataSource.Factory(this, streamHeaderDataSourceFactory(http)),
        )
    }

    /**
     * Reads the shared settings and pushes them into the live player.
     *
     * Called after the session is created, when the platform changes the
     * audio session, and whenever the UI writes a preference. Calls before
     * the audio session exists are harmless: [AudioEffects.apply] releases
     * and waits for the next session callback.
     */
    private fun applyAudioSettings() {
        val player = player ?: return
        val settings = settingsStore
        player.skipSilenceEnabled = settings.skipSilence
        AudioEffects.apply(
            sessionId = player.audioSessionId,
            enabled = settings.equalizerEnabled,
            bass = settings.bassBoostLevel,
            virtualizerLevel = settings.virtualizerLevel,
            bands = settings.eqBands,
        )
    }

    // ---- Crossfade ----------------------------------------------------------

    /**
     * Arms the next transition once the current track is inside the blend
     * window of its end.
     *
     * A second ExoPlayer is prepared with the incoming track so both are
     * audible at once; one player can only fade to silence, which is a dip,
     * not a crossfade. The handoff then seeks the session player onto the
     * incoming track at the secondary's own position and reverse-ramps, so
     * the queue, shuffle and repeat keep working on the player the session
     * and notification already point at.
     */
    private fun scheduleCrossfade() {
        val player = player ?: return
        crossfadeTriggerJob?.cancel()
        crossfadeTriggerJob = null
        if (isCrossfading) return
        if (!settingsStore.crossfadeEnabled || settingsStore.crossfadeDurationSeconds <= 0f) return
        if (!player.playWhenReady || player.mediaItemCount == 0) return

        val durationMs = settingsStore.crossfadeDurationMs
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return

        val targetIndex = player.nextMediaItemIndex
        if (targetIndex == C.INDEX_UNSET || targetIndex !in 0 until player.mediaItemCount) return
        val target = player.getMediaItemAt(targetIndex)

        val outgoingMediaId = player.currentMediaItem?.mediaId ?: return
        val currentItem = player.currentMediaItem ?: return

        // Warm the tempo cache as soon as a track starts, not when its blend
        // opens. Both decodes take a few seconds; doing them up front means the
        // plan is usually ready by the time it is needed, and a cache miss at
        // blend time costs one decode rather than the blend's timing.
        if (settingsStore.automixEnabled) {
            warmTempoCache(currentItem, outgoingMediaId)
            warmTempoCache(target, target.mediaId)
        }

        crossfadeTriggerJob = scope.launch {
            // Automix plans the blend from each track's tempo. The decode has
            // usually already run during the warm-up, so this normally only
            // reads the cache; when it does miss, the plain crossfade is used.
            val automix = settingsStore.automixEnabled
            var plan: TransitionPlan? = null
            val blendMs = if (automix) {
                val tempoEstimator = TempoEstimator(this@PlaybackService)
                val outgoingBpm = tempoEstimator.estimate(currentItem, outgoingMediaId)
                val incomingBpm = tempoEstimator.estimate(target, target.mediaId)
                plan = TransitionPlanner.planTransition(
                    current = TransitionTrackInfo(
                        id = outgoingMediaId,
                        durationMs = duration,
                    ),
                    next = TransitionTrackInfo(
                        id = target.mediaId,
                        // Duration travels in the item's extras because the
                        // service cannot read the real length until it has
                        // prepared the incoming track.
                        durationMs =
                            target.mediaMetadata.extras?.getLong(PlaybackKeys.EXTRA_TRACK_DURATION_MS) ?: 0L,
                    ),
                    currentBpm = outgoingBpm,
                    nextBpm = incomingBpm,
                    // Gapless belongs to an album played through, which the
                    // listener can recognise by the two tracks sharing an album.
                    // Both titles come from the item metadata, so this needs no
                    // extra plumbing and is simply false when either is unknown.
                    albumSequential = sameAlbum(currentItem, target),
                    currentTime = player.currentPosition / 1000.0,
                    duration = duration / 1000.0,
                    fadeSeconds = durationMs / 1000.0,
                )
                if (plan.shouldStart && !plan.blocked) plan.fadeMs else durationMs
            } else {
                durationMs
            }

            val triggerAt = duration - blendMs - CROSSFADE_END_GUARD_MS
            var prepared = false
            while (isActive) {
                // Exits after the peer was prepared must drop it, or a stale
                // secondary leaks until the next blend arms. An active
                // crossfade owns its peer, so never release under it.
                if (!settingsStore.crossfadeEnabled || isCrossfading) {
                    if (!isCrossfading) releaseSecondaryPlayer()
                    return@launch
                }
                if (player.currentMediaItem?.mediaId != outgoingMediaId) {
                    releaseSecondaryPlayer()
                    return@launch
                }
                if (player.playbackState == Player.STATE_IDLE ||
                    player.playbackState == Player.STATE_ENDED
                ) {
                    releaseSecondaryPlayer()
                    return@launch
                }

                val remaining = triggerAt - player.currentPosition
                if (!prepared && remaining <= CROSSFADE_PREPARE_AHEAD_MS) {
                    prepareSecondaryPlayer(target)
                    prepared = true
                }
                if (remaining <= 0L) {
                    val adjusted = (duration - player.currentPosition - CROSSFADE_END_GUARD_MS)
                        .coerceAtMost(blendMs)
                    if (adjusted >= MIN_CROSSFADE_MS) {
                        startCrossfade(targetIndex, target.mediaId, adjusted, plan)
                    } else {
                        // Trigger woke too late to blend: drop the prepared
                        // peer instead of leaking it at full volume-0.
                        releaseSecondaryPlayer()
                    }
                    return@launch
                }

                val sleep = when {
                    remaining > 5_000L -> 1_000L
                    remaining > 1_000L -> 250L
                    else -> 50L
                }.coerceAtMost(remaining).coerceAtLeast(1L)
                delay(sleep)
            }
        }
    }

    /**
     * Decodes [mediaItem] in the background so its tempo is cached before the
     * blend needs it.
     *
     * A track's tempo never changes, so one decode per track is enough. The job
     * is cancelled rather than awaited when the next track starts, which is
     * safe: the cache is keyed by media id and a miss is answered by falling
     * back to the plain crossfade.
     */
    private fun warmTempoCache(mediaItem: MediaItem, cacheKey: String) {
        tempoWarmJobs.remove(cacheKey)?.cancel()
        tempoWarmJobs[cacheKey] = scope.launch {
            try {
                TempoEstimator(this@PlaybackService).estimate(mediaItem, cacheKey)
            } finally {
                tempoWarmJobs.remove(cacheKey)
            }
        }
    }

    /** Builds the idle peer and loads the incoming track onto it, silent. */
    private fun prepareSecondaryPlayer(target: MediaItem): ExoPlayer? {
        releaseSecondaryPlayer()
        val secondary = ExoPlayer.Builder(this)
            .setMediaSourceFactory(createMediaSourceFactory())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        secondary.setMediaItem(target)
        secondary.playbackParameters = player?.playbackParameters ?: secondary.playbackParameters
        secondary.volume = 0f
        secondary.prepare()
        secondaryPlayer = secondary
        return secondary
    }

    private fun startCrossfade(
        targetIndex: Int,
        targetMediaId: String,
        durationMs: Long,
        plan: TransitionPlan? = null,
    ) {
        val player = player ?: return
        val secondary = secondaryPlayer ?: return
        if (isCrossfading) return

        // Test-only synchronous handoff: move the session straight onto the
        // target without the volume ramp, so instrumentation does not depend on
        // blend timing on an emulator.
        if (crossfadeHandoffSynchronousForTest) {
            isCrossfading = true
            crossfadeTargetIndex = targetIndex
            crossfadeOutgoingMediaId = player.currentMediaItem?.mediaId
            player.seekTo(targetIndex, secondary.currentPosition.coerceAtLeast(0L))
            player.playWhenReady = crossfadePlaybackRequested
            finishCrossfadeCleanup()
            scheduleCrossfade()
            return
        }

        crossfadeJob?.cancel()
        crossfadeJob = scope.launch {
            isCrossfading = true
            crossfadeTargetIndex = targetIndex
            crossfadeTargetMediaId = targetMediaId
            crossfadeOutgoingMediaId = player.currentMediaItem?.mediaId
            crossfadeBaseVolume = player.volume.takeIf { it > 0f } ?: 1f
            crossfadePlaybackRequested = player.playWhenReady

            try {
                if (!awaitSecondaryReady(secondary)) {
                    cancelCrossfade(resetVolume = true)
                    return@launch
                }
                if (player.currentMediaItem?.mediaId != crossfadeOutgoingMediaId) {
                    cancelCrossfade(resetVolume = true)
                    return@launch
                }
                val remaining = (player.duration - player.currentPosition - CROSSFADE_END_GUARD_MS)
                    .coerceIn(MIN_CROSSFADE_MS, durationMs)

                // The planner's cue point is where in the incoming track the
                // blend should open — a beat boundary rather than the top of the
                // song. A plan without one (plain crossfade, or no tempo) starts
                // the incoming track at zero.
                val cueMs = plan?.incomingCueTime?.takeIf { it > 0.0 }
                    ?.let { (it * 1000.0).toLong() }
                    ?: 0L
                if (cueMs > 0L) secondary.seekTo(cueMs)

                // The incoming track is stretched up to the outgoing tempo so
                // the two grids line up across the overlap.
                val rate = plan?.incomingPlaybackRate?.takeIf { it > 0.0 && it != 1.0 }
                    ?.toFloat()
                    ?: 1f
                if (rate != 1f) secondary.setPlaybackSpeed(rate)

                secondary.playWhenReady = crossfadePlaybackRequested
                if (crossfadePlaybackRequested) secondary.play()

                // Gapless is not a blend: the album is meant to be heard
                // straight through, so the incoming track simply takes over.
                if (plan?.transitionStyle == TransitionStyle.GAPLESS) {
                    finishCrossfade(secondary)
                    return@launch
                }

                var elapsed = 0L
                var lastTick = SystemClock.elapsedRealtime()
                while (isActive && elapsed < remaining) {
                    if (player.currentMediaItem?.mediaId != crossfadeOutgoingMediaId) {
                        cancelCrossfade(resetVolume = true)
                        return@launch
                    }
                    val now = SystemClock.elapsedRealtime()
                    elapsed = (elapsed + (now - lastTick)).coerceAtMost(remaining)
                    val progress = elapsed.toFloat() / remaining.toFloat()
                    applyCrossfadeVolumes(progress, player, secondary)
                    lastTick = now
                    delay(CROSSFADE_FRAME_MS)
                }
                finishCrossfade(secondary)
            } catch (cancelled: CancellationException) {
                // A cancelled blend must still drop its peer; rethrowing
                // bare leaves secondaryPlayer set on the service forever.
                cancelCrossfade(resetVolume = true)
                throw cancelled
            } catch (error: Exception) {
                LogCatcher.w(TAG, "crossfade failed: ${error.message}")
                cancelCrossfade(resetVolume = true)
            }
        }
    }

    private suspend fun CoroutineScope.awaitSecondaryReady(secondary: ExoPlayer): Boolean {
        val deadline = SystemClock.elapsedRealtime() + CROSSFADE_READY_TIMEOUT_MS
        while (isActive && SystemClock.elapsedRealtime() < deadline) {
            when (secondary.playbackState) {
                Player.STATE_READY -> return true
                Player.STATE_IDLE -> secondary.prepare()
                Player.STATE_ENDED -> return false
                else -> Unit
            }
            delay(50L)
        }
        return secondary.playbackState == Player.STATE_READY
    }

    /**
     * Moves the session onto the incoming track and reverse-ramps the pair.
     *
     * The primary is silenced and seeked to the secondary's live position, so
     * the two are aligned; the pair then fades the other way over
     * [CROSSFADE_HANDOFF_MS] and the secondary is released.
     */
    private suspend fun CoroutineScope.finishCrossfade(secondary: ExoPlayer) {
        val player = player ?: return
        val targetIndex = crossfadeTargetIndex
        if (targetIndex == C.INDEX_UNSET) {
            cancelCrossfade(resetVolume = true)
            return
        }
        val incomingPosition = secondary.currentPosition.coerceAtLeast(0L)
        val shouldContinue = crossfadePlaybackRequested

        player.volume = 0f
        player.seekTo(targetIndex, incomingPosition)
        player.playWhenReady = shouldContinue

        if (!shouldContinue) {
            secondary.pause()
            finishCrossfadeCleanup()
            return
        }

        val readyDeadline = SystemClock.elapsedRealtime() + CROSSFADE_HANDOFF_TIMEOUT_MS
        while (isActive && SystemClock.elapsedRealtime() < readyDeadline) {
            if (player.playbackState == Player.STATE_READY &&
                player.currentMediaItemIndex == targetIndex
            ) {
                break
            }
            if (player.playbackState == Player.STATE_IDLE ||
                player.playbackState == Player.STATE_ENDED
            ) {
                break
            }
            delay(25L)
        }

        if (player.currentMediaItemIndex == targetIndex &&
            player.playbackState == Player.STATE_READY
        ) {
            if (needsCorrectiveCrossfadeSeek(
                    primaryPositionMs = player.currentPosition,
                    secondaryPositionMs = secondary.currentPosition,
                    maximumDriftMs = CROSSFADE_MAX_DRIFT_MS,
                )
            ) {
                player.seekTo(targetIndex, secondary.currentPosition.coerceAtLeast(0L))
            }

            var elapsed = 0L
            var lastTick = SystemClock.elapsedRealtime()
            while (isActive && elapsed < CROSSFADE_HANDOFF_MS) {
                val now = SystemClock.elapsedRealtime()
                elapsed = (elapsed + (now - lastTick)).coerceAtMost(CROSSFADE_HANDOFF_MS)
                val progress = elapsed.toFloat() / CROSSFADE_HANDOFF_MS.toFloat()
                applyCrossfadeVolumes(progress, secondary, player)
                lastTick = now
                delay(CROSSFADE_FRAME_MS)
            }
        }

        finishCrossfadeCleanup()
        scheduleCrossfade()
    }

    /**
     * Applies the equal-power pair.
     *
     * Both arguments are in playback order — the outgoing player first — so
     * the same call drives both the forward blend and the reverse handoff.
     */
    private fun applyCrossfadeVolumes(progress: Float, outgoing: ExoPlayer, incoming: ExoPlayer) {
        val gains = equalPowerGains(progress)
        outgoing.volume = (crossfadeBaseVolume * gains.outgoing).coerceIn(0f, 1f)
        incoming.volume = (crossfadeBaseVolume * gains.incoming).coerceIn(0f, 1f)
    }

    private fun finishCrossfadeCleanup() {
        val player = player ?: return
        player.volume = crossfadeBaseVolume.coerceIn(0f, 1f)
        isCrossfading = false
        crossfadeTargetIndex = C.INDEX_UNSET
        crossfadeTargetMediaId = null
        crossfadeOutgoingMediaId = null
        crossfadePlaybackRequested = false
        crossfadeJob = null
        releaseSecondaryPlayer()
    }

    private fun cancelCrossfade(resetVolume: Boolean) {
        val player = player
        if (resetVolume && player != null) {
            player.volume = crossfadeBaseVolume.coerceIn(0f, 1f)
        }
        crossfadeJob?.cancel()
        crossfadeJob = null
        isCrossfading = false
        crossfadeTargetIndex = C.INDEX_UNSET
        crossfadeTargetMediaId = null
        crossfadeOutgoingMediaId = null
        crossfadePlaybackRequested = false
        releaseSecondaryPlayer()
    }

    private fun releaseSecondaryPlayer() {
        secondaryPlayer?.release()
        secondaryPlayer = null
    }

    /**
     * Persists the queue order the listener is actually hearing.
     *
     * Shuffle lives in ExoPlayer, so its shuffled timeline is the truth once
     * it is on. Saving the pre-shuffle order would restore a queue that does
     * not match what was playing.
     *
     * The player's list can be shorter than the saved queue: a remote track
     * with no cached URI is queued but never handed to the player. Those ids
     * are kept, after the ones the player actually holds, so syncing the order
     * does not silently delete part of the user's queue.
     */
    private fun syncQueueOrderFromPlayer() {
        val player = player ?: return
        val played = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (played.isEmpty()) return
        val store = (application as TunePlayerApp).queueStore
        val (merged, index) = mergeSavedQueueOrder(
            played = played,
            saved = store.ids,
            currentId = player.currentMediaItem?.mediaId,
            currentIndex = player.currentMediaItemIndex,
        )
        store.ids = merged
        store.index = index
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    /** Test hook: the crossfade peer, null once the handoff released it. */
    internal fun secondaryPlayerForTest(): ExoPlayer? = secondaryPlayer

    /** Test hook: the live session for assertions about the service instance. */
    internal fun sessionForTest(): MediaSession? = mediaSession

    override fun onDestroy() {
        settingsStore.unregisterListener(audioSettingsListener)
        tempoWarmJobs.values.forEach { it.cancel() }
        tempoWarmJobs.clear()
        playbackErrorHandler?.cancel()
        playbackErrorHandler = null
        player?.removeListener(playerListener)
        cancelCrossfade(resetVolume = false)
        scope.cancel()
        AudioEffects.release()
        mediaSession?.run {
            player.release()
            release()
        }
        player = null
        mediaSession = null
        super.onDestroy()
    }

    internal companion object {
        const val TAG = "Crossfade"

        /** Bounded fresh resolves while rebuilding a resumption queue. */
        const val MAX_REMOTE_RESOLVES = 20
        const val REMOTE_RESOLVE_BUDGET_MS = 10_000L

        /** Test hook: the most recently created service instance. */
        internal var lastInstance: PlaybackService? = null
            private set

        /** Test hook: when true, crossfades hand off synchronously without the ramp. */
        internal var crossfadeHandoffSynchronousForTest = false

        /** Leave a sliver of the outgoing track audible after the blend. */
        const val CROSSFADE_END_GUARD_MS = 250L

        /** Build the secondary player this far before the blend opens. */
        const val CROSSFADE_PREPARE_AHEAD_MS = 2_000L

        /** Shortest blend worth performing; anything less is a hard cut. */
        const val MIN_CROSSFADE_MS = 1_000L

        const val CROSSFADE_FRAME_MS = 50L
        const val CROSSFADE_READY_TIMEOUT_MS = 5_000L

        /** Reverse ramp after the primary takes over the incoming track. */
        const val CROSSFADE_HANDOFF_MS = 500L
        const val CROSSFADE_HANDOFF_TIMEOUT_MS = 3_000L

        /** Drift the two decoders may carry before a corrective seek. */
        const val CROSSFADE_MAX_DRIFT_MS = 75L
    }
}
