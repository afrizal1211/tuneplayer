package com.tuneplayer.app.data.backup

import android.content.Context
import android.net.Uri
import com.tuneplayer.app.TunePlayerApp
import com.tuneplayer.app.data.db.PlayCountEntity
import com.tuneplayer.app.data.db.PlaylistEntity
import com.tuneplayer.app.data.db.PlaylistSongMap
import com.tuneplayer.app.data.db.SearchHistoryEntity
import com.tuneplayer.app.data.db.SongEntity
import com.tuneplayer.app.log.LogCatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Whole-app preferences backup as a single JSON document.
 *
 * Each SharedPreferences file is dumped key by key with an explicit type tag,
 * so restoring does not depend on the current schema: unknown keys survive a
 * round trip and missing ones fall back to defaults.
 *
 * ponytail: one flat document, no versioning beyond [VERSION]. Add per-file
 * migrations only if a key's type ever changes.
 */
object BackupManager {

    private const val VERSION = 2
    private const val TAG = "BackupManager"

    /** Credentials never belong in an export that users may share. */
    private val SENSITIVE_KEYS = setOf(
        "youtube_cookie",
        "youtube_data_sync_id",
        "discord_token",
    )

    /**
     * Everything worth carrying between installs, and nothing transient.
     *
     * `tuneplayer_credentials` is deliberately absent. It is encrypted with a
     * Keystore key that does not exist on another device, so an export would
     * only carry ciphertext nobody can read there. It must also stay out of the
     * restore loop, which clears a file before writing it: listing it would wipe
     * the local session on every import, including one on the same device.
     */
    private val PREF_FILES = listOf(
        "tuneplayer_settings",
        "tuneplayer_favorites",
        "tuneplayer_playlists",
        "tuneplayer_stats",
        "tuneplayer_queue",
        "tuneplayer_downloads",
    )


    suspend fun export(context: Context, uri: Uri): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val root = JSONObject().apply {
                    put("version", VERSION)
                    put("exportedAt", System.currentTimeMillis())
                    put("prefs", JSONObject())
                }
                val prefsJson = root.getJSONObject("prefs")

                var keys = 0
                PREF_FILES.forEach { file ->
                    val all = context.getSharedPreferences(file, Context.MODE_PRIVATE).all
                    val fileJson = JSONObject()
                    all.forEach { (key, value) ->
                        if (key in SENSITIVE_KEYS) return@forEach
                        encode(value)?.let {
                            fileJson.put(key, it)
                            keys++
                        }
                    }
                    prefsJson.put(file, fileJson)
                }

                // Room holds the library itself (playlists, likes, counts);
                // v1 exports were prefs-only. Events are skipped on purpose:
                // stats read counts/playTime, not the raw capped log.
                val dao = (context.applicationContext as? TunePlayerApp)?.database?.dao()
                if (dao != null) {
                    root.put(
                        "room",
                        JSONObject().apply {
                            put("songs", JSONArray().apply {
                                dao.allSongs().forEach { song ->
                                    put(JSONObject().apply {
                                        put("id", song.id)
                                        put("title", song.title)
                                        put("artist", song.artist)
                                        put("album", song.album)
                                        put("durationMs", song.durationMs)
                                        put("artworkUri", song.artworkUri)
                                        put("mediaUri", song.mediaUri)
                                        put("videoId", song.videoId)
                                        put("isLocal", song.isLocal)
                                        put("isVideo", song.isVideo)
                                        put("liked", song.liked)
                                        put("inLibrary", song.inLibrary)
                                        put("dateAdded", song.dateAdded)
                                        put("playTime", song.playTime)
                                        put("resumePositionMs", song.resumePositionMs)
                                    })
                                }
                            })
                            put("playlists", JSONArray().apply {
                                dao.playlistList().forEach { playlist ->
                                    put(JSONObject().apply {
                                        put("id", playlist.id)
                                        put("name", playlist.name)
                                        put("createdAt", playlist.createdAt)
                                        put("position", playlist.position)
                                    })
                                }
                            })
                            put("playlistSongs", JSONArray().apply {
                                dao.allPlaylistSongMaps().forEach { map ->
                                    put(JSONObject().apply {
                                        put("playlistId", map.playlistId)
                                        put("songId", map.songId)
                                        put("position", map.position)
                                    })
                                }
                            })
                            put("playCounts", JSONArray().apply {
                                dao.allPlayCounts().forEach { count ->
                                    put(JSONObject().apply {
                                        put("songId", count.songId)
                                        put("year", count.year)
                                        put("month", count.month)
                                        put("count", count.count)
                                    })
                                }
                            })
                            put("searchHistory", JSONArray().apply {
                                dao.allSearchHistory().forEach { entry ->
                                    put(JSONObject().apply {
                                        put("query", entry.query)
                                        put("timestamp", entry.timestamp)
                                    })
                                }
                            })
                        },
                    )
                }

                val stream = context.contentResolver.openOutputStream(uri)
                    ?: return@runCatching 0
                stream.use { it.write(root.toString().toByteArray()) }
                LogCatcher.d(TAG, "exported $keys keys to $uri")
                keys
            }
        }

    suspend fun restore(context: Context, uri: Uri): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?.toString(Charsets.UTF_8)
                    ?: return@runCatching 0
                val root = JSONObject(text)
                val version = root.optInt("version", 0)
                if (version !in 1..VERSION) {
                    error("Unsupported backup version $version")
                }
                val prefsJson = root.getJSONObject("prefs")

        var keys = 0
        PREF_FILES.forEach { file ->
            val fileJson = prefsJson.optJSONObject(file) ?: return@forEach
            val editor = context.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            editor.clear()
            val names = fileJson.keys()
            while (names.hasNext()) {
                val key = names.next()
                if (key in SENSITIVE_KEYS) continue
                val entry = fileJson.optJSONObject(key) ?: continue
                when (entry.optString("t")) {
                    "string" -> editor.putString(key, entry.optString("v"))
                    "int" -> editor.putInt(key, entry.optInt("v"))
                    "long" -> editor.putLong(key, entry.optLong("v"))
                    "float" -> editor.putFloat(key, entry.optDouble("v").toFloat())
                    "boolean" -> editor.putBoolean(key, entry.optBoolean("v"))
                    "stringSet" -> editor.putStringSet(
                        key,
                        entry.optJSONArray("v")?.let { array ->
                            (0 until array.length()).map { array.optString(it) }.toSet()
                        }.orEmpty(),
                    )
                    else -> continue
                }
                keys++
            }
            editor.commit()
        }
        val roomJson = root.optJSONObject("room")
        val dao = (context.applicationContext as? TunePlayerApp)?.database?.dao()
        if (roomJson != null && dao != null) {
            fun rows(name: String): List<JSONObject> {
                val array = roomJson.optJSONArray(name) ?: return emptyList()
                return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            }
            val songs = rows("songs").map { row ->
                SongEntity(
                    id = row.optString("id"),
                    title = row.optString("title"),
                    artist = row.optString("artist"),
                    album = row.optString("album"),
                    durationMs = row.optLong("durationMs"),
                    artworkUri = row.optString("artworkUri"),
                    mediaUri = row.optString("mediaUri"),
                    videoId = row.optString("videoId"),
                    isLocal = row.optBoolean("isLocal"),
                    isVideo = row.optBoolean("isVideo"),
                    liked = row.optBoolean("liked"),
                    inLibrary = row.optBoolean("inLibrary"),
                    dateAdded = row.optLong("dateAdded"),
                    playTime = row.optLong("playTime"),
                    resumePositionMs = row.optLong("resumePositionMs"),
                )
            }.filter { it.id.isNotBlank() }
            val playlists = rows("playlists").map { row ->
                PlaylistEntity(
                    id = row.optString("id"),
                    name = row.optString("name"),
                    createdAt = row.optLong("createdAt"),
                    position = row.optInt("position"),
                )
            }.filter { it.id.isNotBlank() }
            val songIds = songs.mapTo(HashSet()) { it.id }
            val playlistIds = playlists.mapTo(HashSet()) { it.id }
            val maps = rows("playlistSongs").map { row ->
                PlaylistSongMap(
                    playlistId = row.optString("playlistId"),
                    songId = row.optString("songId"),
                    position = row.optInt("position"),
                )
            }.filter { it.playlistId in playlistIds && it.songId in songIds }
            val counts = rows("playCounts").map { row ->
                PlayCountEntity(
                    songId = row.optString("songId"),
                    year = row.optInt("year"),
                    month = row.optInt("month"),
                    count = row.optInt("count"),
                )
            }.filter { it.songId in songIds }
            val history = rows("searchHistory").map { row ->
                SearchHistoryEntity(
                    query = row.optString("query"),
                    timestamp = row.optLong("timestamp"),
                )
            }.filter { it.query.isNotBlank() }
            dao.replaceLibraryBackup(songs, playlists, maps, counts, history)
        }

        LogCatcher.d(TAG, "imported $keys keys from $uri")
        keys
            }
        }

    private fun encode(value: Any?): JSONObject? = when (value) {
        is String -> JSONObject().put("t", "string").put("v", value)
        is Int -> JSONObject().put("t", "int").put("v", value)
        is Long -> JSONObject().put("t", "long").put("v", value)
        is Float -> JSONObject().put("t", "float").put("v", value.toDouble())
        is Boolean -> JSONObject().put("t", "boolean").put("v", value)
        is Set<*> -> JSONObject()
            .put("t", "stringSet")
            .put("v", JSONArray(value.mapNotNull { it as? String }))
        else -> null
    }
}
