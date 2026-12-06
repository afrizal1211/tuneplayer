package com.tuneplayer.app.data.db

import com.tuneplayer.app.data.model.Track

/**
 * Records a track's existence without disturbing the columns that belong to
 * the user.
 *
 * [SongEntity.fromTrack] carries defaults for `playTime`, `liked`,
 * `inLibrary`, and `dateAdded`, so a full upsert of that object resets real
 * history every time it runs. Both playback and playlist paths call this for
 * tracks that may already have history, so the insert and the update are kept
 * separate: insert only a missing row, then refresh descriptive columns only.
 */
internal suspend fun DatabaseDao.recordSongMetadata(track: Track) {
    insertSongIfAbsent(SongEntity.fromTrack(track))
    refreshSongMetadata(
        id = track.id,
        title = track.title,
        artist = track.artist,
        album = track.album ?: "",
        durationMs = track.durationMs,
        artworkUri = track.artworkUri ?: "",
        mediaUri = track.mediaUri ?: "",
        videoId = track.videoId ?: "",
    )
}

/**
 * Mirrors a favourite toggle into the `song.liked` column.
 *
 * The row is created first when the track was never played: a like from a
 * search result should record the track, not fail on a missing foreign key.
 * The user-owned columns are left alone, so liking a track that has history
 * keeps its play time.
 */
internal suspend fun DatabaseDao.setLikeFlag(track: Track, liked: Boolean) {
    insertSongIfAbsent(SongEntity.fromTrack(track))
    setLiked(track.id, liked)
}

/**
 * Marks an id as liked without a [Track] to describe it.
 *
 * Used by the one-time import of the legacy prefs set: the id is known but the
 * metadata is not, and a placeholder row is enough for `likedSongIds` to return
 * it. Playing the track later fills the row in.
 */
internal suspend fun DatabaseDao.insertLikeById(id: String) {
    insertSongIfAbsent(SongEntity(id = id, title = "", artist = ""))
    setLiked(id, true)
}
