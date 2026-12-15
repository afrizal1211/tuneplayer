package com.tuneplayer.app.data.local

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.tuneplayer.app.data.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LocalMusicRepository(private val context: Context) {

    /** Last loaded track per MediaStore id, keyed with its modification time. */
    private data class CachedTrack(val dateModified: Long, val track: Track)

    private val cacheLock = Any()
    private var cache: Map<Long, CachedTrack> = emptyMap()

    suspend fun loadTracks(): List<Track> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DATA,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        // Reuse the Track instance for rows MediaStore reports unchanged, so a
        // refresh over a large library only allocates for new/edited files.
        // The query itself still runs in full: it is what notices deletions.
        val previous = synchronized(cacheLock) { cache }
        val refreshed = mutableMapOf<Long, CachedTrack>()

        runCatching {
            context.contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val modifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                // RELATIVE_PATH exists only on API 29+; getColumnIndex (not the
                // OrThrow form) returns -1 there below, and DATA is the fallback.
                val relativePathColumn = cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                val dataColumn = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val dateModified = cursor.getLong(modifiedColumn)
                    val cached = previous[id]?.takeIf { it.dateModified == dateModified }
                    val track = cached?.track ?: Track(
                        id = "local:$id",
                        title = cursor.getString(titleColumn) ?: "Unknown title",
                        artist = cursor.getString(artistColumn) ?: "Unknown artist",
                        album = cursor.getString(albumColumn),
                        durationMs = cursor.getLong(durationColumn),
                        artworkUri = ContentUris
                            .withAppendedId(
                                MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI,
                                cursor.getLong(albumIdColumn),
                            )
                            .toString(),
                        mediaUri = ContentUris.withAppendedId(collection, id).toString(),
                        isLocal = true,
                        folder = resolveFolderLabel(
                            if (relativePathColumn >= 0) {
                                cursor.getString(relativePathColumn)
                            } else {
                                null
                            },
                            if (dataColumn >= 0) cursor.getString(dataColumn) else null,
                        ),
                    )
                    refreshed[id] = CachedTrack(dateModified, track)
                    tracks += track
                }
                synchronized(cacheLock) { cache = refreshed }
            }
        }
        tracks
    }

}

/**
 * Display label for the folder grouping header: relative folder tail when
 * the RELATIVE_PATH column exists, else the parent directory name.
 */
internal fun resolveFolderLabel(relativePath: String?, dataPath: String?): String? {
    val relative = relativePath?.trim()?.trimEnd('/')
    if (!relative.isNullOrEmpty()) return relative
    return dataPath
        ?.substringBeforeLast('/')
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotEmpty() }
}
