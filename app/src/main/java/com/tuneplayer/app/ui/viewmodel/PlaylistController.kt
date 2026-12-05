package com.tuneplayer.app.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.tuneplayer.app.data.db.PlaylistEntity
import com.tuneplayer.app.data.db.SongEntity
import com.tuneplayer.app.data.db.recordSongMetadata
import com.tuneplayer.app.data.model.Track
import com.tuneplayer.app.log.LogCatcher
import com.tuneplayer.app.ui.ListeningStats
import com.tuneplayer.app.ui.TunePlayerViewModel
import kotlinx.coroutines.launch
import com.tuneplayer.app.ui.TunePlayerViewModel.Companion.TAG

internal fun TunePlayerViewModel.refreshPlaylists() {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            val snapshot = dao.playlistsSnapshot()
            // Only the rows playlists point at; loading the whole song table
            // on every playlist mutation would scale with the library, not
            // with the playlists.
            val referenced = snapshot.flatMap { it.songIds }.distinct()
            uiState = uiState.copy(
                playlists = snapshot.map { it.playlist },
                playlistTrackIds = snapshot.associate { it.playlist.id to it.songIds },
                songsById = if (referenced.isEmpty()) {
                    emptyMap()
                } else {
                    dao.songsByIds(referenced).associate { it.id to SongEntity.toTrack(it) }
                },
            )
        }.onFailure { LogCatcher.e(TAG, "refreshPlaylists failed", it) }
    }
}

internal fun TunePlayerViewModel.createPlaylist(name: String): PlaylistEntity? {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return null
    val id = "pl_${System.currentTimeMillis()}"
    viewModelScope.launch {
        runCatching {
            app.database.dao().insertPlaylist(
                PlaylistEntity(
                    id = id,
                    name = trimmed,
                    createdAt = System.currentTimeMillis(),
                    position = app.database.dao().nextPlaylistPosition(),
                ),
            )
            refreshPlaylists()
            LogCatcher.d(TAG, "createPlaylist: $trimmed")
        }.onFailure { LogCatcher.e(TAG, "createPlaylist failed", it) }
    }
    return PlaylistEntity(id = id, name = trimmed, createdAt = System.currentTimeMillis())
}

internal fun TunePlayerViewModel.deletePlaylist(id: String) {
    viewModelScope.launch {
        app.database.dao().deletePlaylist(id)
        refreshPlaylists()
    }
}

internal fun TunePlayerViewModel.renamePlaylist(id: String, name: String) {
    viewModelScope.launch {
        app.database.dao().renamePlaylist(id, name.trim())
        refreshPlaylists()
    }
}

internal fun TunePlayerViewModel.addToPlaylist(playlistId: String, track: Track) {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            // Metadata only, so adding a played track does not reset its stats.
            dao.recordSongMetadata(track)
            val next = (dao.maxPlaylistPosition(playlistId) ?: -1) + 1
            dao.insertPlaylistSongMaps(
                listOf(
                    com.tuneplayer.app.data.db.PlaylistSongMap(
                        playlistId = playlistId,
                        songId = track.id,
                        position = next,
                    ),
                ),
            )
            refreshPlaylists()
            LogCatcher.d(TAG, "addToPlaylist: ${track.title} -> $playlistId")
        }.onFailure { LogCatcher.e(TAG, "addToPlaylist failed", it) }
    }
}

internal fun TunePlayerViewModel.removeFromPlaylist(playlistId: String, trackId: String) {
    viewModelScope.launch {
        app.database.dao().removePlaylistSong(playlistId, trackId)
        refreshPlaylists()
    }
}

internal fun TunePlayerViewModel.moveInPlaylist(playlistId: String, from: Int, to: Int) {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            val ids = dao.playlistSongIds(playlistId).toMutableList()
            if (from !in ids.indices || to !in ids.indices) return@launch
            ids.add(to, ids.removeAt(from))
            dao.setPlaylistSongs(playlistId, ids)
            refreshPlaylists()
        }.onFailure { LogCatcher.e(TAG, "moveInPlaylist failed", it) }
    }
}

/** Bulk-adds everything currently queued; used by the playlist screen. */
internal fun TunePlayerViewModel.addQueueToPlaylist(playlistId: String) {
    val tracks = uiState.playbackQueue
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            tracks.forEach { dao.recordSongMetadata(it) }
            var next = (dao.maxPlaylistPosition(playlistId) ?: -1) + 1
            val existing = dao.playlistSongIds(playlistId).toSet()
            val additions = tracks.filter { it.id !in existing }
                .map { PlaylistSongMapLite(playlistId, it.id) }
            dao.insertPlaylistSongMaps(
                additions.mapIndexed { i, item ->
                    com.tuneplayer.app.data.db.PlaylistSongMap(
                        playlistId = item.playlistId,
                        songId = item.songId,
                        position = next + i,
                    )
                },
            )
            refreshPlaylists()
        }.onFailure { LogCatcher.e(TAG, "addQueueToPlaylist failed", it) }
    }
}

private data class PlaylistSongMapLite(val playlistId: String, val songId: String)

/** Resolves playlist ids against the local library, downloads, and current search results. */
internal fun TunePlayerViewModel.tracksForPlaylist(playlist: PlaylistEntity): List<Track> {
    val known = (uiState.localTracks + uiState.downloadedTracks + uiState.searchResults)
        .associateBy { it.id }
    return uiState.playlistTrackIds[playlist.id].orEmpty()
        .mapNotNull { known[it] ?: uiState.songsById[it] }
}

internal fun TunePlayerViewModel.playPlaylist(playlist: PlaylistEntity, startIndex: Int = 0) {
    val ids = uiState.playlistTrackIds[playlist.id].orEmpty()
    if (ids.isEmpty()) return
    viewModelScope.launch {
        val known = (uiState.localTracks + uiState.downloadedTracks + uiState.searchResults)
            .associateBy { it.id }
        // Playlist rows outlive the session that added them, so ids not in
        // memory are read back from Room rather than dropped.
        val missing = ids.filter { it !in known }
        val stored = if (missing.isEmpty()) {
            emptyMap()
        } else {
            app.database.dao().songsByIds(missing)
                .associate { it.id to SongEntity.toTrack(it) }
        }
        val resolved = ids.mapNotNull { known[it] ?: stored[it] }
        if (resolved.isEmpty()) return@launch
        val index = startIndex.coerceIn(resolved.indices)
        uiState = uiState.copy(playbackQueue = resolved, queueIndex = index)
        pushQueueToPlayer(resolved, index)
        val first = resolved[index]
        startTrack(first)
    }
}

/**
 * Loads the Stats tab's numbers on a background thread.
 *
 * This used to run `runBlocking` straight from composition, which blocked the
 * main thread on every recomposition of the screen. The reads are now one
 * suspend pass and the result lands in [TunePlayerUiState.stats].
 */
internal fun TunePlayerViewModel.loadListeningStats(limit: Int = 20) {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            val topIds = dao.topSongIds(limit)
            // Rows are the source the counts came from, so they resolve every
            // id even after a restart or a cleared library scan.
            val rows = if (topIds.isEmpty()) {
                emptyMap()
            } else {
                dao.songsByIds(topIds).associate { it.id to SongEntity.toTrack(it) }
            }
            ListeningStats(
                totalPlays = dao.totalPlays(),
                distinctTracks = dao.countDistinctPlayedSongs(),
                listenedMs = dao.totalListenedMs(),
                topTracks = topIds.mapNotNull { knownTrack(it) ?: rows[it] },
            )
        }.onSuccess { stats ->
            uiState = uiState.copy(stats = stats)
        }.onFailure { error ->
            LogCatcher.e(TAG, "loadListeningStats failed", error)
        }
    }
}

/** A track id resolved against everything the app already knows about. */
internal fun TunePlayerViewModel.knownTrack(id: String): Track? =
    (uiState.localTracks + uiState.downloadedTracks + uiState.searchResults)
        .firstOrNull { it.id == id }
        ?: uiState.songsById[id]
