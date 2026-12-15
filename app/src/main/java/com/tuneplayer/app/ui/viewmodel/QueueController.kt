package com.tuneplayer.app.ui.viewmodel

import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import com.tuneplayer.app.data.lyrics.activeWordIndex
import com.tuneplayer.app.data.model.Track
import com.tuneplayer.app.data.db.SongEntity
import com.tuneplayer.app.log.LogCatcher
import com.tuneplayer.app.playback.nextUnresolvedQueueIndex
import com.tuneplayer.app.ui.TunePlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.tuneplayer.app.ui.TunePlayerViewModel.Companion.TAG

/** Appends [track] to the end of the queue without disturbing playback. */
internal fun TunePlayerViewModel.addToQueue(track: Track) {
    val wasEmpty = uiState.playbackQueue.isEmpty()
    val queue = uiState.playbackQueue
    if (queue.any { it.id == track.id }) return
    val newQueue = queue + track
    uiState = uiState.copy(playbackQueue = newQueue)
    if (wasEmpty) {
        playFromQueue(newQueue, 0)
    } else {
        // Appending must not disturb what is playing: setMediaItems resets
        // the playhead, so the new item is added to the player's own list.
        val uri = playbackUri(track)
        if (uri != null) {
            controller?.addMediaItem(buildMediaItem(track, uri, null))
        }
        persistQueue()
    }
}

internal fun TunePlayerViewModel.removeFromQueue(index: Int) {
    if (index !in uiState.playbackQueue.indices) return
    val playingId = uiState.currentTrack?.id
    val removingCurrent = index == uiState.queueIndex
    val newQueue = uiState.playbackQueue.filterIndexed { i, _ -> i != index }
    // Track the playing item by identity; fall back to index clamping.
    val newIndex = playingId
        ?.let { id -> newQueue.indexOfFirst { it.id == id } }
        ?.takeIf { it >= 0 }
        ?: uiState.queueIndex.coerceIn(0, newQueue.lastIndex)
    uiState = uiState.copy(
        playbackQueue = newQueue,
        queueIndex = newIndex,
    )
    if (newQueue.isEmpty()) {
        clearQueue()
        return
    }
    if (removingCurrent) {
        playFromQueue(newQueue, newIndex)
    } else {
        // Only the queue display changed: the player keeps its own list and
        // its playhead. setMediaItems resets playback to the start of an
        // item, so the removal is applied to the player's list in place.
        removePlayerItemForQueueIndex(index)
        persistQueue()
    }
}

/**
 * Drops the player item that backs [queueIndex], leaving playback running.
 *
 * The player list can be shorter than the queue because remote tracks
 * without a cached URI are skipped, so the item is found by media id rather
 * than by offset.
 */
internal fun TunePlayerViewModel.removePlayerItemForQueueIndex(queueIndex: Int) {
    val player = controller ?: return
    val track = uiState.playbackQueue.getOrNull(queueIndex) ?: return
    val playerIndex = (0 until player.mediaItemCount)
        .firstOrNull { player.getMediaItemAt(it).mediaId == track.id }
        ?: return
    if (playerIndex == player.currentMediaItemIndex) return
    player.removeMediaItem(playerIndex)
}

internal fun TunePlayerViewModel.clearQueue() {
    controller?.stop()
    controller?.clearMediaItems()
    queueStore.clear()
    uiState = uiState.copy(
        playbackQueue = emptyList(),
        queueIndex = 0,
        currentTrack = null,
        audioInfo = null,
        isPlaying = false,
        lyrics = null,
        syncedLyrics = emptyList(),
        activeLyricIndex = -1,
        activeWordIndex = -1,
        lyricsSource = null,
        isLoadingLyrics = false,
    )
    progress.reset()
    lyricsJob?.cancel()
    cancelSleepTimer()
    discordHold = null
    lastVisiblePresence = null
    publishWidgetState()
}

internal fun TunePlayerViewModel.playFromQueue(queue: List<Track>, index: Int) {
    if (index !in queue.indices) return
    val track = queue[index]
    uiState = uiState.copy(playbackQueue = queue, queueIndex = index)
    playJob?.cancel()
    playJob = viewModelScope.launch {
        uiState = uiState.copy(error = null, isSearching = false)
        pushQueueToPlayer(queue, index)
        startTrack(track)
    }
}

/**
 * Loads [queue] into ExoPlayer so the platform handles auto-advance,
 * shuffle, and repeat. Remote tracks without a cached URI are skipped, so
 * the player's item list can be shorter than [queue]; matching back by
 * media id keeps uiState aligned with what is actually playing.
 */
internal fun TunePlayerViewModel.pushQueueToPlayer(queue: List<Track>, startIndex: Int) {
    val player = controller ?: return
    val items = mutableListOf<MediaItem>()
    // Hand the player the contiguous run of playable entries around
    // [startIndex] and no more. A YouTube queue has no cached URI on the first
    // pass, so the whole list cannot be loaded; skipping the gaps while
    // keeping every other entry would also reorder the player's timeline
    // against the queue. The rest is appended by [prefetchNextQueueEntry].
    var first = startIndex.coerceIn(queue.indices)
    while (first - 1 in queue.indices && playbackUri(queue[first - 1]) != null) first -= 1
    var last = startIndex.coerceIn(queue.indices)
    while (last + 1 in queue.indices && playbackUri(queue[last + 1]) != null) last += 1
    for (index in first..last) {
        val uri = playbackUri(queue[index]) ?: break
        items += buildMediaItem(queue[index], uri, null)
    }
    if (items.isEmpty()) return
    player.setMediaItems(items, startIndex - first, 0L)
    persistQueue()
}

/**
 * Resolves the next queue entry and appends it to the player.
 *
 * The player only ever holds a contiguous run of playable entries, so a
 * YouTube queue plays through without resolving the whole list up front.
 * Only the immediately following entry is resolved: appending a later one
 * would put it ahead of the entries still missing.
 */
internal fun TunePlayerViewModel.prefetchNextQueueEntry() {
    val player = controller ?: return
    val queue = uiState.playbackQueue
    if (queue.isEmpty()) return
    val playerIds = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
    val next = nextUnresolvedQueueIndex(
        queueIds = queue.map { it.id },
        playerIds = playerIds,
        currentQueueIndex = uiState.queueIndex,
    ) ?: return
    if (next != uiState.queueIndex + 1) return
    val track = queue[next]
    val videoId = track.videoId ?: return
    if (!resolvingQueueIds.add(track.id)) return
    viewModelScope.launch {
        try {
            val audio = youTubeRepository.resolveAudio(videoId, uiState.youtubeAudioQuality)
            cacheResolvedUri(track.id, audio.url)
            if (uiState.playbackQueue.getOrNull(uiState.queueIndex + 1)?.id != track.id) {
                return@launch
            }
            controller?.addMediaItem(buildMediaItem(track, audio.url, audio.mimeType))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.w(TAG, "queue prefetch failed for ${track.id}", error)
        } finally {
            resolvingQueueIds.remove(track.id)
        }
    }
}

/**
 * Rebuilds the last queue once, as soon as both the controller and the
 * library are available.
 *
 * Only ids that still resolve are kept; a queue of deleted files restores
 * as empty rather than as a list of broken rows. Nothing autoplays: the
 * saved item becomes current and the saved position is restored, so the
 * user decides when to resume.
 */
internal fun TunePlayerViewModel.maybeRestoreQueue() {
    if (restoreAttempted) return
    if (controller == null) return
    // Wait for the local scan so file-backed queue entries are not mistaken
    // for stale ids. A queue made entirely of downloads can restore now.
    if (!localLoadCompleted) {
        val pendingIds = queueStore.ids
        if (pendingIds.isEmpty()) return
        if (pendingIds.any { app.offlineDownloadManager.localUri(it) == null }) return
    }
    if (uiState.playbackQueue.isNotEmpty()) {
        // Something is already queued (shortcut, widget). Do not clobber it.
        restoreAttempted = true
        return
    }
    restoreAttempted = true
    val ids = queueStore.ids
    if (ids.isEmpty()) return
    val savedIndex = queueStore.index
    val savedPosition = queueStore.positionMs
    // The ids are all that survives process death, so they have to be turned
    // back into tracks. Local and downloaded entries are in memory; a YouTube
    // track that was never downloaded is only in the song table, because
    // recordHistory upserts a row for every track that played.
    viewModelScope.launch {
        val known = (uiState.localTracks + uiState.searchResults + uiState.downloadedTracks)
            .associateBy { it.id }
        val missing = ids.filter { it !in known }
        val stored = if (missing.isEmpty()) {
            emptyMap()
        } else {
            runCatching { app.database.dao().songsByIds(missing) }
                .onFailure { LogCatcher.w(TAG, "queue restore lookup failed", it) }
                .getOrDefault(emptyList())
                .associate { it.id to SongEntity.toTrack(it) }
        }
        val queue = ids.mapNotNull { known[it] ?: stored[it] }
        if (queue.isEmpty()) {
            queueStore.clear()
            return@launch
        }
        val index = savedIndex.coerceIn(queue.indices)
        uiState = uiState.copy(
            playbackQueue = queue,
            queueIndex = index,
            currentTrack = queue[index],
        )
        progress.positionMs = savedPosition
        pushQueueToPlayer(queue, index)
        if (savedPosition > 0) controller?.seekTo(savedPosition)
        prefetchLyrics(queue[index])
        publishWidgetState()
        LogCatcher.d(TAG, "restored queue: ${queue.size} tracks at $index")
    }
}

/** Mirrors the queue into prefs; called on every queue mutation. */
internal fun TunePlayerViewModel.persistQueue() {
    queueStore.ids = uiState.playbackQueue.map { it.id }
    queueStore.index = uiState.queueIndex
}

internal fun TunePlayerViewModel.moveInQueue(fromIndex: Int, toIndex: Int) {
    val queue = uiState.playbackQueue
    if (fromIndex !in queue.indices || toIndex !in queue.indices || fromIndex == toIndex) return
    val playingId = queue.getOrNull(uiState.queueIndex)?.id
    val newQueue = queue.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
    val newIndex = playingId
        ?.let { id -> newQueue.indexOfFirst { it.id == id } }
        ?.takeIf { it >= 0 }
        ?: uiState.queueIndex.coerceIn(0, newQueue.lastIndex)
    uiState = uiState.copy(playbackQueue = newQueue, queueIndex = newIndex)
    // Move the item in the player as well. The service mirrors the player's
    // order back into the saved queue on every track change, so a
    // persistence-only reorder would be overwritten by the next transition.
    // moveMediaItem keeps the current item playing, unlike setMediaItems.
    val fromPlayerIndex = playerIndexOf(queue[fromIndex].id)
    val toPlayerIndex = playerIndexOf(queue[toIndex].id)
    if (fromPlayerIndex != null && toPlayerIndex != null) {
        controller?.moveMediaItem(fromPlayerIndex, toPlayerIndex)
    }
    persistQueue()
}

/** Offset of [trackId] in the player's list, or null when it has no URI. */
private fun TunePlayerViewModel.playerIndexOf(trackId: String): Int? {
    val player = controller ?: return null
    return (0 until player.mediaItemCount)
        .firstOrNull { player.getMediaItemAt(it).mediaId == trackId }
}

internal fun TunePlayerViewModel.playbackUri(track: Track): String? =
    track.mediaUri ?: app.offlineDownloadManager.localUri(track.id) ?: resolvedUris[track.id]
