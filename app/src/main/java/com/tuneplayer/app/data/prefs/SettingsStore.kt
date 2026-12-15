package com.tuneplayer.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.tuneplayer.app.data.model.LibrarySort
import com.tuneplayer.app.data.model.YouTubeAudioQuality

enum class AppTheme { System, Light, Dark }

/**
 * How much search history is kept.
 *
 * Shared with the Room read path so the prefs import and the SQL query cannot
 * disagree about the cap.
 */
const val SEARCH_HISTORY_LIMIT = 20

/**
 * The suggestion list after committing [query].
 *
 * Newest first, case-insensitive dedupe, capped. Pure so the rule the search
 * screen relies on is testable without prefs or a database.
 */
fun updatedSearchHistory(existing: List<String>, query: String): List<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return existing
    return (listOf(trimmed) + existing.filterNot { it.equals(trimmed, ignoreCase = true) })
        .take(SEARCH_HISTORY_LIMIT)
}

/**
 * Player settings backed by SharedPreferences.
 *
 * A single prefs file is enough here; migrate to DataStore if settings grow
 * beyond simple scalars that need asynchronous observation.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("tuneplayer_settings", Context.MODE_PRIVATE)

    /**
     * Credentials live in their own file, encrypted with a Keystore key, so
     * the rest of the settings stay readable and the two bearer tokens are not
     * plaintext on disk.
     */
    private val vault = CredentialVault(context)

    /** True when a stored credential fell back to plaintext (Keystore rejected the key). */
    val credentialsDegraded: Boolean get() = vault.degraded

    var theme: AppTheme
        get() = runCatching { AppTheme.valueOf(prefs.getString(KEY_THEME, null).orEmpty()) }
            .getOrDefault(AppTheme.System)
        set(value) {
            prefs.edit().putString(KEY_THEME, value.name).apply()
        }

    var equalizerEnabled: Boolean
        get() = prefs.getBoolean(KEY_EQ_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_EQ_ENABLED, value).apply()
        }

    var bassBoostLevel: Int
        get() = prefs.getInt(KEY_BASS, 0).coerceIn(0, 100)
        set(value) {
            prefs.edit().putInt(KEY_BASS, value.coerceIn(0, 100)).apply()
        }

    var virtualizerLevel: Int
        get() = prefs.getInt(KEY_VIRTUALIZER, 0).coerceIn(0, 100)
        set(value) {
            prefs.edit().putInt(KEY_VIRTUALIZER, value.coerceIn(0, 100)).apply()
        }

    var librarySort: LibrarySort
        get() = LibrarySort.fromName(prefs.getString(KEY_LIBRARY_SORT, null))
        set(value) {
            prefs.edit().putString(KEY_LIBRARY_SORT, value.name).apply()
        }

    var librarySortDescending: Boolean
        get() = prefs.getBoolean(KEY_LIBRARY_SORT_DESC, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LIBRARY_SORT_DESC, value).apply()
        }

    /** Equalizer band levels in millibels, custom order matches the device bands. */
    var eqBands: List<Int>
        get() = prefs.getString(KEY_EQ_BANDS, null)
            ?.split(',')
            ?.mapNotNull { it.toIntOrNull() }
            .orEmpty()
        set(value) {
            prefs.edit().putString(KEY_EQ_BANDS, value.joinToString(",")).apply()
        }

    /** Index into the preset list, or -1 when the bands were tuned by hand. */
    var eqPreset: Int
        get() = prefs.getInt(KEY_EQ_PRESET, -1)
        set(value) {
            prefs.edit().putInt(KEY_EQ_PRESET, value).apply()
        }

    var dynamicColor: Boolean
        get() = prefs.getBoolean(KEY_DYNAMIC_COLOR, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()
        }

    var pureBlack: Boolean
        get() = prefs.getBoolean(KEY_PURE_BLACK, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PURE_BLACK, value).apply()
        }

    /** Manual accent override as a #RRGGBB string, or null for default. */
    var accentColor: String?
        get() = prefs.getString(KEY_ACCENT, null).takeIf { it?.matches(Regex("#[0-9A-Fa-f]{6}")) == true }
        set(value) {
            prefs.edit().putString(KEY_ACCENT, value).apply()
        }

    var gridLayout: Boolean
        get() = prefs.getBoolean(KEY_GRID_LAYOUT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_GRID_LAYOUT, value).apply()
        }

    /** Skips silent passages during playback (ExoPlayer silence skipping). */
    var skipSilence: Boolean
        get() = prefs.getBoolean(KEY_SKIP_SILENCE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SKIP_SILENCE, value).apply()
        }

    /** Blends the end of one track into the start of the next. */
    var crossfadeEnabled: Boolean
        get() = prefs.getBoolean(KEY_CROSSFADE_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CROSSFADE_ENABLED, value).apply()
        }

    /** Blend length in seconds; 0 disables the feature even when [crossfadeEnabled]. */
    var crossfadeDurationSeconds: Float
        get() = prefs.getFloat(KEY_CROSSFADE_SECONDS, 5f).coerceIn(0f, 12f)
        set(value) {
            prefs.edit().putFloat(KEY_CROSSFADE_SECONDS, value.coerceIn(0f, 12f)).apply()
        }

    /** Blend length in milliseconds, derived from [crossfadeDurationSeconds]. */
    val crossfadeDurationMs: Long
        get() = (crossfadeDurationSeconds * 1000).toLong()

    /**
     * Beat-aware blending, on top of the plain crossfade.
     *
     * When on, transitions are planned from each track's tempo instead of
     * being a fixed-length blend. Automix needs an audio decode to estimate
     * tempo, so it falls back to the plain crossfade whenever that fails.
     */
    var automixEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTOMIX_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTOMIX_ENABLED, value).apply()
        }

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false)
        set(value) {
            prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()
        }

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_HAPTICS, value).apply()
        }

    /** YouTube Music session captured from the in-app WebView login. */
    var youtubeCookie: String?
        // The prefs fallback reads a plaintext value left by an older version;
        // a read hit migrates it into the vault and deletes the plaintext copy
        // immediately, instead of waiting for the first write.
        get() = vault.read(KEY_YOUTUBE_COOKIE) ?: migrateLegacyPlaintext(KEY_YOUTUBE_COOKIE)
        set(value) {
            if (prefs.contains(KEY_YOUTUBE_COOKIE)) prefs.edit().remove(KEY_YOUTUBE_COOKIE).apply()
            vault.write(KEY_YOUTUBE_COOKIE, value)
        }

    /**
     * Part of the YouTube session identity: `X-Goog-DataSyncId` ties a request to
     * the account the cookie belongs to. It travels with the cookie, so it is
     * stored with it rather than in plain settings.
     */
    var youtubeDataSyncId: String?
        get() = vault.read(KEY_YOUTUBE_DATA_SYNC_ID)
            ?: migrateLegacyPlaintext(KEY_YOUTUBE_DATA_SYNC_ID)?.takeIf { it.isNotBlank() }
        set(value) {
            if (prefs.contains(KEY_YOUTUBE_DATA_SYNC_ID)) {
                prefs.edit().remove(KEY_YOUTUBE_DATA_SYNC_ID).apply()
            }
            vault.write(KEY_YOUTUBE_DATA_SYNC_ID, value)
        }

    /** Auth-user index for the session; not a secret, but part of the same set. */
    var youtubeAuthUser: String
        get() = vault.read(KEY_YOUTUBE_AUTH_USER)
            ?: migrateLegacyPlaintext(KEY_YOUTUBE_AUTH_USER).orEmpty().ifBlank { "0" }
        set(value) {
            if (prefs.contains(KEY_YOUTUBE_AUTH_USER)) prefs.edit().remove(KEY_YOUTUBE_AUTH_USER).apply()
            vault.write(KEY_YOUTUBE_AUTH_USER, value.filter { it.isDigit() }.ifBlank { "0" })
        }

    var youtubeAudioQuality: YouTubeAudioQuality
        get() = runCatching {
            YouTubeAudioQuality.valueOf(prefs.getString(KEY_YOUTUBE_QUALITY, null).orEmpty())
        }.getOrDefault(YouTubeAudioQuality.High)
        set(value) {
            prefs.edit().putString(KEY_YOUTUBE_QUALITY, value.name).apply()
        }

    /** Shift applied to synced lyric timestamps, in milliseconds. */
    var lyricsOffsetMs: Long
        get() = prefs.getLong(KEY_LYRICS_OFFSET, 0L).coerceIn(-5_000L, 5_000L)
        set(value) {
            prefs.edit().putLong(KEY_LYRICS_OFFSET, value.coerceIn(-5_000L, 5_000L)).apply()
        }

    /** Discord gateway presence is opt-in because it needs a user token. */
    var discordRpcEnabled: Boolean
        get() = prefs.getBoolean(KEY_DISCORD_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DISCORD_ENABLED, value).apply()
        }

    /**
     * Keep the presence card visible while paused.
     *
     * Mirrors ArchiveTune's "Show RPC when paused" switch: when off, the card
     * disappears on pause instead of showing a paused track.
     */
    var discordShowWhenPaused: Boolean
        get() = prefs.getBoolean(KEY_DISCORD_SHOW_WHEN_PAUSED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_DISCORD_SHOW_WHEN_PAUSED, value).apply()
        }

    var discordToken: String?
        get() = vault.read(KEY_DISCORD_TOKEN) ?: migrateLegacyPlaintext(KEY_DISCORD_TOKEN)
        set(value) {
            if (prefs.contains(KEY_DISCORD_TOKEN)) prefs.edit().remove(KEY_DISCORD_TOKEN).apply()
            vault.write(KEY_DISCORD_TOKEN, value)
        }

    /**
     * Discord application id that owns the presence artwork.
     *
     * Artwork cannot be published without one: Discord silently drops the
     * `assets` object from an activity that carries no `application_id`, so the
     * card renders text-only no matter what URL is supplied. The user creates
     * the application at discord.com/developers and pastes its id here, because
     * an app id this project does not own would break the moment its owner
     * revokes it.
     */
    var discordApplicationId: String?
        get() = prefs.getString(KEY_DISCORD_APP_ID, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_DISCORD_APP_ID, value?.filter(Char::isDigit)?.takeIf { it.isNotBlank() }).apply()
        }

    fun clearDiscordToken() {
        // The token lives in the vault now; removing the prefs key alone would
        // leave the encrypted copy readable and the user still signed in.
        vault.remove(KEY_DISCORD_TOKEN)
        prefs.edit().remove(KEY_DISCORD_TOKEN).putBoolean(KEY_DISCORD_ENABLED, false).apply()
    }

    fun clearYouTubeSession() {
        // The cookie lives in the vault now; removing the prefs key alone would
        // leave the encrypted copy readable, so signing out would not sign out.
        vault.remove(KEY_YOUTUBE_COOKIE)
        vault.remove(KEY_YOUTUBE_DATA_SYNC_ID)
        vault.remove(KEY_YOUTUBE_AUTH_USER)
        prefs.edit()
            .remove(KEY_YOUTUBE_COOKIE)
            .remove(KEY_YOUTUBE_DATA_SYNC_ID)
            .remove(KEY_YOUTUBE_AUTH_USER)
            .apply()
    }

    /**
     * The pre-migration search list.
     *
     * Room (`search_history`) is the read path; this is imported once by
     * `loadSearchHistory()` and then cleared. It stays readable so an install
     * that upgrades keeps the queries the user already ran.
     */
    var searchHistory: List<String>
        get() = prefs.getString(KEY_SEARCH_HISTORY, null)
            ?.split(SEP)
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SEARCH_HISTORY, value.take(SEARCH_HISTORY_LIMIT).joinToString(SEP)).apply()
        }

    fun clearSearchHistory() {
        searchHistory = emptyList()
    }

    /**
     * Reads a plaintext credential left in prefs by an older version, moves it
     * into the vault, and deletes the plaintext copy in the same step.
     */
    private fun migrateLegacyPlaintext(key: String): String? {
        val legacy = prefs.getString(key, null) ?: return null
        vault.write(key, legacy)
        prefs.edit().remove(key).apply()
        return legacy
    }

    /** Let the playback service react to effect changes made by the UI. */
    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_EQ_ENABLED = "eq_enabled"
        const val KEY_BASS = "bass_boost"
        const val KEY_VIRTUALIZER = "virtualizer"
        const val KEY_LIBRARY_SORT = "library_sort"
        const val KEY_LIBRARY_SORT_DESC = "library_sort_desc"
        const val KEY_GRID_LAYOUT = "grid_layout"
        const val KEY_EQ_BANDS = "eq_bands"
        const val KEY_EQ_PRESET = "eq_preset"
        const val KEY_DYNAMIC_COLOR = "dynamic_color"
        const val KEY_PURE_BLACK = "pure_black"
        const val KEY_ACCENT = "accent_color"
        const val KEY_SKIP_SILENCE = "skip_silence"
        const val KEY_CROSSFADE_ENABLED = "crossfade_enabled"
        const val KEY_CROSSFADE_SECONDS = "crossfade_seconds"
        const val KEY_AUTOMIX_ENABLED = "automix_enabled"
        const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        const val KEY_HAPTICS = "haptics"
        const val KEY_SEARCH_HISTORY = "search_history"
        const val KEY_YOUTUBE_COOKIE = "youtube_cookie"
        const val KEY_YOUTUBE_DATA_SYNC_ID = "youtube_data_sync_id"
        const val KEY_YOUTUBE_AUTH_USER = "youtube_auth_user"
        const val KEY_YOUTUBE_QUALITY = "youtube_audio_quality"
        const val KEY_LYRICS_OFFSET = "lyrics_offset_ms"
        const val KEY_DISCORD_ENABLED = "discord_rpc_enabled"
        const val KEY_DISCORD_TOKEN = "discord_token"
        const val KEY_DISCORD_SHOW_WHEN_PAUSED = "discord_show_when_paused"
        const val KEY_DISCORD_APP_ID = "discord_application_id"
        const val SEP = "\u001F"
    }
}
