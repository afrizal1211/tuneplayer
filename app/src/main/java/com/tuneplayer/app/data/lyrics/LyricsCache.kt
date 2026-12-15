package com.tuneplayer.app.data.lyrics

import android.content.Context

/**
 * Small on-device lyrics cache keyed by track id.
 *
 * Downloaded songs are expected to keep working without a network, so a lyric
 * lookup that succeeded once should not need YouTube or LRCLIB again. Values
 * live in SharedPreferences because lyrics are short text blobs and this avoids
 * a database migration for a feature that is read one track at a time.
 *
 * Entries are capped ([MAX_TRACKS] tracks, oldest first): without a bound the
 * file grows by a few KB per track ever played and is loaded whole into
 * memory on every cold start. Legacy entries have no timestamp and evict
 * first.
 */
class LyricsCache(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(trackId: String): LyricsLookup? {
        val text = prefs.getString("$trackId:text", null)?.takeIf { it.isNotBlank() }
            ?: return null
        val source = prefs.getString("$trackId:source", null)
            ?.let { name -> LyricsSource.entries.firstOrNull { it.name == name } }
            ?: LyricsSource.YouTube
        val synced = prefs.getBoolean("$trackId:synced", false)
        return LyricsLookup(text = text, synced = synced, source = source)
    }

    fun put(trackId: String, lookup: LyricsLookup) {
        prefs.edit()
            .putString("$trackId:text", lookup.text)
            .putString("$trackId:source", lookup.source.name)
            .putBoolean("$trackId:synced", lookup.synced)
            .putLong("$trackId:ts", System.currentTimeMillis())
            .apply()
        trimToCap()
    }

    fun remove(trackId: String) {
        prefs.edit()
            .remove("$trackId:text")
            .remove("$trackId:source")
            .remove("$trackId:synced")
            .remove("$trackId:ts")
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    /** Evicts oldest tracks (no timestamp counts as oldest) beyond the cap. */
    private fun trimToCap() {
        val all = prefs.all
        val ids = all.keys
            .filter { it.endsWith(TEXT_SUFFIX) }
            .map { it.removeSuffix(TEXT_SUFFIX) }
        if (ids.size <= MAX_TRACKS) return
        val oldestFirst = ids.sortedBy { trackId ->
            (all["$trackId$TS_SUFFIX"] as? Long) ?: 0L
        }
        val editor = prefs.edit()
        oldestFirst.take(ids.size - MAX_TRACKS).forEach { trackId ->
            editor
                .remove("$trackId$TEXT_SUFFIX")
                .remove("$trackId:source")
                .remove("$trackId:synced")
                .remove("$trackId$TS_SUFFIX")
        }
        editor.apply()
    }

    private companion object {
        const val PREFS = "tuneplayer_lyrics_cache"
        const val TEXT_SUFFIX = ":text"
        const val TS_SUFFIX = ":ts"
        const val MAX_TRACKS = 500
    }
}
