package com.tuneplayer.app.data.prefs

import android.content.Context

/**
 * Recent-play history, plus the legacy liked-id set.
 *
 * History is still an insertion-ordered list of ids here: it is read on the
 * track-change path through [history], and the ids are resolved to tracks in
 * the ViewModel.
 *
 * Likes moved to Room (`song.liked`) and [favorites] is now only a migration
 * seed. See `TunePlayerDatabase` and `DatabaseDao.likedSongIds`. The old set is
 * left readable so an install that upgrades keeps its likes; nothing writes it
 * any more except the one-time import.
 */
class FavoriteStore(context: Context) {

    private val prefs = context.getSharedPreferences("tuneplayer_favorites", Context.MODE_PRIVATE)

    /** Newest first. Capped at [HISTORY_LIMIT] entries. */
    var history: List<String>
        get() = prefs.getString(KEY_HISTORY, null)
            ?.split(SEP)
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        set(value) {
            prefs.edit()
                .putString(KEY_HISTORY, value.take(HISTORY_LIMIT).joinToString(SEP))
                .apply()
        }

    /** The pre-migration liked set. Read once, by [LegacyJsonMigrator]. */
    fun favorites(): Set<String> = prefs.getStringSet(KEY_FAVORITES, emptySet()).orEmpty()

    /** Clears the legacy set after it has been imported into `song.liked`. */
    fun clearLegacyFavorites() {
        prefs.edit().remove(KEY_FAVORITES).apply()
    }

    /** Moves [id] to the front of history, deduped. */
    fun recordPlay(id: String) {
        history = (listOf(id) + history.filter { it != id })
    }

    private companion object {
        const val KEY_FAVORITES = "favorites"
        const val KEY_HISTORY = "history"
        const val SEP = "\u001F"
        const val HISTORY_LIMIT = 100
    }
}
