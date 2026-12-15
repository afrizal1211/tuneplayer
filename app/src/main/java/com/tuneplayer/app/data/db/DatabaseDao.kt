package com.tuneplayer.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Playlist row plus its ordered song ids, resolved in one snapshot. */
data class PlaylistWithSongs(
    val playlist: PlaylistEntity,
    val songIds: List<String>,
)

@Dao
interface DatabaseDao {
    // --- Songs ---

    @Upsert
    suspend fun upsertSong(song: SongEntity)

    @Upsert
    suspend fun upsertSongs(songs: List<SongEntity>)

    /**
     * Refreshes the descriptive columns of an existing song without replacing
     * the row.
     *
     * Playback and playlist paths only know title/artist/uri; they must not
     * clear measured `playTime`, the `liked` flag, `inLibrary`, or
     * `dateAdded`, which a full [upsertSong] would reset to its defaults every
     * time the track played or was added to a playlist.
     */
    @Query(
        "UPDATE song SET title = :title, artist = :artist, album = :album, " +
            "durationMs = :durationMs, artworkUri = :artworkUri, " +
            "mediaUri = :mediaUri, videoId = :videoId WHERE id = :id",
    )
    suspend fun refreshSongMetadata(
        id: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        artworkUri: String,
        mediaUri: String,
        videoId: String,
    )

    /** Inserts [song] only when the id is new; never touches an existing row. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongIfAbsent(song: SongEntity)

    @Query("SELECT * FROM song WHERE id = :id")
    suspend fun song(id: String): SongEntity?

    /** Resolves a set of ids in one query; playlists and stats store only ids. */
    @Query("SELECT * FROM song WHERE id IN (:ids)")
    suspend fun songsByIds(ids: List<String>): List<SongEntity>

    @Query("UPDATE song SET liked = :liked WHERE id = :id")
    suspend fun setLiked(id: String, liked: Boolean)

    /**
     * Liked ids, newest row first.
     *
     * The `liked` column is the authority for likes; prefs held them alone
     * before, which is why they used to vanish with the prefs file.
     */
    @Query("SELECT id FROM song WHERE liked = 1 ORDER BY rowid DESC")
    suspend fun likedSongIds(): List<String>

    @Query("UPDATE song SET playTime = playTime + :deltaMs WHERE id = :id")
    suspend fun addPlayTime(id: String, deltaMs: Long)

    /** Last heard position for explicit replays; 0 resets to the start. */
    @Query("UPDATE song SET resumePositionMs = :positionMs WHERE id = :id")
    suspend fun setResumePosition(id: String, positionMs: Long)

    // --- Playlists ---

    @Query("SELECT * FROM playlist ORDER BY position ASC, createdAt DESC")
    fun playlists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist ORDER BY position ASC, createdAt DESC")
    suspend fun playlistList(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist WHERE id = :id")
    suspend fun playlist(id: String): PlaylistEntity?

    @Upsert
    suspend fun insertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlist WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @Query("UPDATE playlist SET name = :name WHERE id = :id")
    suspend fun renamePlaylist(id: String, name: String)

    @Query("SELECT songId FROM playlist_song_map WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun playlistSongIds(playlistId: String): List<String>

    @Query("SELECT MAX(position) FROM playlist_song_map WHERE playlistId = :playlistId")
    suspend fun maxPlaylistPosition(playlistId: String): Int?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylistSongMaps(maps: List<PlaylistSongMap>)

    @Query("DELETE FROM playlist_song_map WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun removePlaylistSong(playlistId: String, songId: String)

    @Query("SELECT * FROM playlist_song_map WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun playlistSongMaps(playlistId: String): List<PlaylistSongMap>

    /** Snapshot of every playlist with its ordered song ids, for UI state. */
    @Transaction
    suspend fun playlistsSnapshot(): List<PlaylistWithSongs> {
        val all = playlistList()
        return all.map { pl -> PlaylistWithSongs(pl, playlistSongIds(pl.id)) }
    }

    @Query("DELETE FROM playlist_song_map WHERE playlistId = :playlistId")
    suspend fun clearPlaylistSongs(playlistId: String)

    @Transaction
    suspend fun setPlaylistSongs(playlistId: String, songIds: List<String>) {
        // Full rewrite is the simplest correct reorder; playlists are small.
        deletePlaylistSongs(playlistId)
        insertPlaylistSongMaps(
            songIds.mapIndexed { i, songId -> PlaylistSongMap(playlistId = playlistId, songId = songId, position = i) },
        )
    }

    @Query("DELETE FROM playlist_song_map WHERE playlistId = :playlistId")
    suspend fun deletePlaylistSongs(playlistId: String)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM playlist")
    suspend fun nextPlaylistPosition(): Int

    // --- Play counts ---

    @Query(
        """
        INSERT INTO play_count (songId, year, month, count) VALUES (:songId, :year, :month, 1)
        ON CONFLICT(songId, year, month) DO UPDATE SET count = count + 1
        """,
    )
    suspend fun incrementPlayCount(songId: String, year: Int, month: Int)

    @Query("SELECT COALESCE(SUM(count), 0) FROM play_count")
    suspend fun totalPlays(): Int

    @Query("SELECT COUNT(DISTINCT songId) FROM play_count")
    suspend fun countDistinctPlayedSongs(): Int

    /** Real measured listening time, accumulated per song by the playback poll. */
    @Query("SELECT COALESCE(SUM(playTime), 0) FROM song")
    suspend fun totalListenedMs(): Long

    @Query("SELECT songId FROM play_count GROUP BY songId ORDER BY SUM(count) DESC, songId ASC LIMIT :limit")
    suspend fun topSongIds(limit: Int): List<String>

    // --- Search history ---

    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    /** Recent searches, newest first. The authority for the suggestions list. */
    @Query("SELECT query FROM search_history ORDER BY timestamp DESC LIMIT :limit")
    suspend fun recentSearchQueries(limit: Int = 20): List<String>

    @Insert
    suspend fun insertSearchHistory(entry: SearchHistoryEntity)

    @Query(
        "DELETE FROM search_history WHERE id NOT IN " +
            "(SELECT id FROM search_history ORDER BY timestamp DESC LIMIT :keep)",
    )
    suspend fun trimSearchHistory(keep: Int = 50)

    // --- Backup restore (manual export/import) ---

    @Query("SELECT * FROM song")
    suspend fun allSongs(): List<SongEntity>

    @Query("SELECT * FROM playlist_song_map ORDER BY playlistId ASC, position ASC")
    suspend fun allPlaylistSongMaps(): List<PlaylistSongMap>

    @Query("SELECT * FROM play_count")
    suspend fun allPlayCounts(): List<PlayCountEntity>

    @Query("SELECT * FROM search_history ORDER BY timestamp DESC")
    suspend fun allSearchHistory(): List<SearchHistoryEntity>

    @Upsert
    suspend fun upsertPlayCounts(counts: List<PlayCountEntity>)

    @Insert
    suspend fun insertSearchHistoryAll(entries: List<SearchHistoryEntity>)

    @Query("DELETE FROM playlist_song_map")
    suspend fun clearPlaylistSongMaps()

    @Query("DELETE FROM play_count")
    suspend fun clearPlayCounts()

    @Query("DELETE FROM playlist")
    suspend fun clearPlaylists()

    @Query("DELETE FROM song")
    suspend fun clearSongs()

    /**
     * Replaces the whole library with an imported backup. Children clear
     * before parents (maps cascade from both sides); inserts run parents
     * first so foreign keys hold at every step.
     */
    @Transaction
    suspend fun replaceLibraryBackup(
        songs: List<SongEntity>,
        playlists: List<PlaylistEntity>,
        maps: List<PlaylistSongMap>,
        counts: List<PlayCountEntity>,
        history: List<SearchHistoryEntity>,
    ) {
        clearPlaylistSongMaps()
        clearPlayCounts()
        clearPlaylists()
        clearSongs()
        clearSearchHistory()
        upsertSongs(songs)
        playlists.forEach { insertPlaylist(it) }
        insertPlaylistSongMaps(maps)
        upsertPlayCounts(counts)
        insertSearchHistoryAll(history)
    }

    // --- Events (play log) ---

    @Insert
    suspend fun insertEvent(event: EventEntity)

    /** Keeps only the newest [keep] events; stats screens read at most 100. */
    @Query(
        "DELETE FROM event WHERE id NOT IN " +
            "(SELECT id FROM event ORDER BY timestamp DESC LIMIT :keep)",
    )
    suspend fun pruneEvents(keep: Int = 5000)
}
