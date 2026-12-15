package com.tuneplayer.app.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.tuneplayer.app.R
import com.tuneplayer.app.data.model.LibrarySort
import com.tuneplayer.app.data.model.Track
import com.tuneplayer.app.data.db.SongEntity
import com.tuneplayer.app.data.db.insertLikeById
import com.tuneplayer.app.data.db.setLikeFlag
import com.tuneplayer.app.data.youtube.YouTubeSearchFilter
import com.tuneplayer.app.log.LogCatcher
import com.tuneplayer.app.ui.TunePlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.tuneplayer.app.ui.TunePlayerViewModel.Companion.TAG
import com.tuneplayer.app.data.prefs.SEARCH_HISTORY_LIMIT
import com.tuneplayer.app.data.prefs.updatedSearchHistory

internal fun TunePlayerViewModel.loadLocalMusic() {
    viewModelScope.launch {
        uiState = uiState.copy(isLoadingLocal = true, error = null)
        try {
            val tracks = localRepository.loadTracks()
            uiState = uiState.copy(localTracks = tracks, isLoadingLocal = false)
            refreshHistoryTracks()
            maybeRestoreQueue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.e(TAG, "Local music load failed", error)
            uiState = uiState.copy(
                isLoadingLocal = false,
                error = error.message ?: app.getString(R.string.error_local_failed),
            )
        } finally {
            localLoadCompleted = true
            maybeRestoreQueue()
        }
    }
}

/**
 * Resolves the recent-play list, from memory first and Room second.
 *
 * The prefs list is only ids. Resolving it against the in-memory library drops
 * every YouTube track that is not on screen, which is most of a real history --
 * the same defect fixed for stats and playlists in phase 1. Rows recorded by
 * `recordHistory` make those ids resolvable after a restart.
 */
internal fun TunePlayerViewModel.refreshHistoryTracks() {
    val ids = favoriteStore.history
    if (ids.isEmpty()) {
        historyJob?.cancel()
        uiState = uiState.copy(historyTracks = emptyList())
        return
    }
    // Cancelled and replaced on every call: the download-state flow calls this
    // on each progress tick, and a write-heavy history refresh must not queue
    // one database query per tick.
    historyJob?.cancel()
    historyJob = viewModelScope.launch {
        val known = (uiState.localTracks + uiState.searchResults + uiState.downloadedTracks)
            .associateBy { it.id }
        val missing = ids.filter { it !in known }
        val stored = if (missing.isEmpty()) {
            emptyMap()
        } else {
            runCatching { app.database.dao().songsByIds(missing) }
                .onFailure { LogCatcher.w(TAG, "history lookup failed", it) }
                .getOrDefault(emptyList())
                .associate { it.id to SongEntity.toTrack(it) }
        }
        // Ids that still resolve nowhere are dropped rather than shown as broken
        // rows; a deleted file has no row and no track.
        // Re-check the ids: a newer request may have replaced this job's list
        // while the query was in flight, and the cancellation is not instant.
        if (ids == favoriteStore.history) {
            uiState = uiState.copy(historyTracks = ids.mapNotNull { known[it] ?: stored[it] })
        }
    }
}

internal fun TunePlayerViewModel.updateLibraryQuery(query: String) {
    uiState = uiState.copy(libraryQuery = query)
}

internal fun TunePlayerViewModel.setLibrarySort(sort: LibrarySort) {
    uiState = uiState.copy(librarySort = sort)
    app.settingsStore.librarySort = sort
}

internal fun TunePlayerViewModel.toggleLibrarySortDirection() {
    val descending = !uiState.librarySortDescending
    uiState = uiState.copy(librarySortDescending = descending)
    app.settingsStore.librarySortDescending = descending
}

/**
 * Loads the liked set from Room, importing the legacy prefs set once.
 *
 * Likes used to live only in `tuneplayer_favorites`. Room is now the authority,
 * so an install that upgrades has to carry its existing likes across, and the
 * prefs set has to stop being written or the two would diverge again.
 *
 * The import is a plain id loop rather than a migration because it needs a
 * `song` row per liked id and those rows are created lazily; a liked track that
 * was never played has no row yet. `setLikeFlag` inserts it.
 */
internal fun TunePlayerViewModel.loadFavoriteIds() {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            val legacy = favoriteStore.favorites()
            if (legacy.isNotEmpty()) {
                // Seed rows so a like from a search result survives the restart
                // even though the track never played.
                val known = (uiState.localTracks + uiState.downloadedTracks).associateBy { it.id }
                legacy.forEach { id ->
                    val track = known[id]
                    if (track != null) dao.setLikeFlag(track, liked = true) else dao.insertLikeById(id)
                }
                favoriteStore.clearLegacyFavorites()
                LogCatcher.d(TAG, "imported ${legacy.size} legacy likes into Room")
            }
            val likedIds = dao.likedSongIds()
            uiState = uiState.copy(
                favoriteIds = likedIds.toSet(),
                // Rows are the authority, so resolve them here rather than
                // filtering whatever happens to be on screen: a liked YouTube
                // track is not in the library, downloads, or a search result
                // after a restart, and the Liked tab used to lose it.
                favoriteTracks = if (likedIds.isEmpty()) {
                    emptyList()
                } else {
                    dao.songsByIds(likedIds).map(SongEntity::toTrack)
                },
            )
        }.onFailure { LogCatcher.e(TAG, "loadFavoriteIds failed", it) }
    }
}

/**
 * Toggles a like.
 *
 * `song.liked` is the authority. The in-memory set updates immediately so the
 * heart redraws without waiting for a database round trip, and the write is
 * what makes it survive a restart.
 */
internal fun TunePlayerViewModel.toggleFavorite(track: Track) {
    val ids = uiState.favoriteIds.toMutableSet()
    val added = if (track.id in ids) {
        ids -= track.id
        false
    } else {
        ids += track.id
        true
    }
    uiState = uiState.copy(favoriteIds = ids)
    viewModelScope.launch {
        runCatching { app.database.dao().setLikeFlag(track, added) }
            .onFailure {
                LogCatcher.w(TAG, "favourite write failed", it)
                // The database rejected it, so the optimistic UI is a lie.
                val reverted = uiState.favoriteIds.toMutableSet()
                if (added) reverted -= track.id else reverted += track.id
                uiState = uiState.copy(favoriteIds = reverted)
            }
    }
}

internal fun TunePlayerViewModel.updateQuery(query: String) {
    val changed = query.trim() != uiState.query.trim()
    if (changed) {
        searchJob?.cancel()
        searchJob = null
    }
    uiState = uiState.copy(
        query = query,
        searchResults = if (changed) emptyList() else uiState.searchResults,
        searchTopResult = if (changed) null else uiState.searchTopResult,
        searchCommitted = if (changed) false else uiState.searchCommitted,
        isSearching = if (changed) false else uiState.isSearching,
        error = if (changed) null else uiState.error,
        searchSuggestions = if (changed) emptyList() else uiState.searchSuggestions,
        searchRecommendations = if (changed) emptyList() else uiState.searchRecommendations,
    )
    scheduleSearchSuggestions(query)
    if (query.isBlank()) loadHomeRecommendations()
}

/**
 * Home-feed picks for the empty search tab.
 *
 * Guarded so switching tabs does not refetch a loaded shelf, while a failed
 * or empty response can be retried by opening or clearing the search tab.
 */
internal fun TunePlayerViewModel.loadHomeRecommendations() {
    if (uiState.isLoadingHomeRecommendations || uiState.homeShelves.isNotEmpty()) return
    uiState = uiState.copy(isLoadingHomeRecommendations = true)
    viewModelScope.launch {
        try {
            val shelves = youTubeRepository.homeShelves()
            val flat = shelves.firstOrNull()?.tracks.orEmpty()
            uiState = uiState.copy(
                homeShelves = shelves,
                homeRecommendations = flat,
                isLoadingHomeRecommendations = false,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.d(TAG, "YouTube recommendations failed: ${error.message}")
            uiState = uiState.copy(isLoadingHomeRecommendations = false)
        }
    }
}

/**
 * Debounced YouTube Music typeahead.
 *
 * Partial queries are never recorded in search history; only [search]
 * commits a term. Signed-in users get the account-aware dropdown, while
 * guests still receive YouTube's public query completions and song rows.
 */
/**
 * Tracks for an artist/album browseId. Route "artist:<id>" / "album:<id>" opens it.
 */
internal fun TunePlayerViewModel.loadDetailTracks(browseId: String, title: String) {
    if (uiState.isLoadingDetail) return
    uiState = uiState.copy(isLoadingDetail = true, detailTitle = title)
    viewModelScope.launch {
        try {
            val tracks = youTubeRepository.browseTracks(browseId)
            uiState = uiState.copy(detailTracks = tracks, isLoadingDetail = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.d(TAG, "browse detail failed: ${error.message}")
            uiState = uiState.copy(isLoadingDetail = false)
        }
    }
}

/**
 * Shelves for a browse category (Charts, Explore, Mood & Genres).
 * Route "category:<browseId>" opens it; title is the human label.
 * Cached by browseId (LRU cap 8) so re-opening a tab is instant.
 */
internal fun TunePlayerViewModel.loadBrowseCategory(browseId: String, title: String) {
    categoryCache[browseId]?.let { cached ->
        uiState = uiState.copy(
            categoryShelves = cached,
            categoryTitle = title,
            isLoadingCategory = false,
        )
        return
    }
    if (uiState.isLoadingCategory) return
    uiState = uiState.copy(isLoadingCategory = true, categoryTitle = title)
    viewModelScope.launch {
        try {
            val shelves = youTubeRepository.browseShelves(browseId)
            if (categoryCache.size >= 8) categoryCache.entries.firstOrNull()?.key?.let { categoryCache.remove(it) }
            categoryCache[browseId] = shelves
            uiState = uiState.copy(categoryShelves = shelves, isLoadingCategory = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.d(TAG, "browse category failed: ${error.message}")
            uiState = uiState.copy(isLoadingCategory = false)
        }
    }
}

internal fun TunePlayerViewModel.scheduleSearchSuggestions(rawQuery: String) {
    searchSuggestionsJob?.cancel()
    val query = rawQuery.trim()
    if (query.isEmpty()) {
        uiState = uiState.copy(
            searchSuggestions = emptyList(),
            searchRecommendations = emptyList(),
            isLoadingSuggestions = false,
        )
        return
    }
    uiState = uiState.copy(isLoadingSuggestions = true)
    searchSuggestionsJob = viewModelScope.launch {
        delay(300)
        try {
            val suggestions = youTubeRepository.searchSuggestions(
                input = query,
                signedIn = uiState.youtubeSignedIn,
            )
            if (uiState.query.trim() == query) {
                uiState = uiState.copy(
                    searchSuggestions = suggestions.queries,
                    searchRecommendations = suggestions.tracks,
                    isLoadingSuggestions = false,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.d(TAG, "YouTube suggestions failed: ${error.message}")
            if (uiState.query.trim() == query) {
                uiState = uiState.copy(
                    searchSuggestions = emptyList(),
                    searchRecommendations = emptyList(),
                    isLoadingSuggestions = false,
                )
            }
        }
    }
}

internal fun TunePlayerViewModel.search() {
    val query = uiState.query.trim()
    if (query.isEmpty()) return
    // The in-memory list updates now so the chip appears without waiting for
    // the write; Room is the authority and is re-read below.
    uiState = uiState.copy(searchHistory = updatedSearchHistory(uiState.searchHistory, query))
    recordSearchInDatabase(query)
    runSearch(query, uiState.searchFilter)
}

/**
 * Reads the recent searches from Room, importing the prefs list once.
 *
 * `search_history` was mirrored from preferences and never read, so a cleared
 * prefs file lost the list while the table kept it. Room is the read path now;
 * the prefs string survives one version as a migration seed.
 */
internal fun TunePlayerViewModel.loadSearchHistory() {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            val legacy = app.settingsStore.searchHistory
            if (legacy.isNotEmpty()) {
                val newest = dao.recentSearchQueries(SEARCH_HISTORY_LIMIT).toSet()
                legacy.filterNot { it in newest }.forEach { query ->
                    dao.insertSearchHistory(
                        com.tuneplayer.app.data.db.SearchHistoryEntity(query = query),
                    )
                }
                dao.trimSearchHistory()
                app.settingsStore.clearSearchHistory()
            }
            uiState = uiState.copy(
                searchHistory = dao.recentSearchQueries(SEARCH_HISTORY_LIMIT),
            )
        }.onFailure { LogCatcher.e(TAG, "loadSearchHistory failed", it) }
    }
}

/**
 * Writes a committed search to Room, which is now the read path.
 *
 * The visible list was already updated optimistically, so a failure here costs
 * the entry after the next restart rather than the chip in front of the user.
 */
private fun TunePlayerViewModel.recordSearchInDatabase(query: String) {
    viewModelScope.launch {
        runCatching {
            val dao = app.database.dao()
            dao.insertSearchHistory(
                com.tuneplayer.app.data.db.SearchHistoryEntity(
                    query = query,
                    timestamp = System.currentTimeMillis(),
                ),
            )
            dao.trimSearchHistory()
        }.onFailure { LogCatcher.w(TAG, "search history mirror failed", it) }
    }
}

/**
 * Switches YouTube's search category. The filter row is only visible after
 * a committed search, so an active query always has a result set to reload.
 */
internal fun TunePlayerViewModel.setSearchFilter(filter: YouTubeSearchFilter) {
    if (filter == uiState.searchFilter) return
    val query = uiState.query.trim()
    val committed = uiState.searchCommitted
    uiState = uiState.copy(searchFilter = filter)
    if (committed && query.isNotEmpty()) runSearch(query, filter)
}

internal fun TunePlayerViewModel.runSearch(query: String, filter: YouTubeSearchFilter) {
    searchSuggestionsJob?.cancel()
    searchSuggestionsJob = null
    searchJob?.cancel()
    uiState = uiState.copy(
        searchFilter = filter,
        searchCommitted = true,
        isSearching = true,
        searchResults = emptyList(),
        searchTopResult = null,
        searchSuggestions = emptyList(),
        searchRecommendations = emptyList(),
        isLoadingSuggestions = false,
        isLoadingMoreResults = false,
        error = null,
    )
    searchJob = viewModelScope.launch {
        try {
            val results = youTubeRepository.search(query, filter)
            if (uiState.query.trim() == query && uiState.searchFilter == filter) {
                uiState = uiState.copy(
                    searchResults = results.tracks,
                    searchTopResult = results.topResult,
                    searchContinuation = results.continuation,
                    isSearching = false,
                )
                refreshHistoryTracks()
            }
        } catch (cancelled: CancellationException) {
            // A newer query or filter owns the screen now.
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.e(TAG, "YouTube search failed", error)
            if (uiState.query.trim() == query && uiState.searchFilter == filter) {
                uiState = uiState.copy(
                    isSearching = false,
                    error = error.message ?: app.getString(R.string.error_search_failed),
                )
            }
        }
    }
}

/**
 * Loads the next page of search results and appends them to the existing list.
 *
 * Continuation state is kept separate from the playback queue: the token only
 * advances the result list, and the queue is rebuilt from the appended list so
 * manual entries keep their position ahead of later pages.
 */
internal fun TunePlayerViewModel.loadMoreSearchResults() {
    if (searchJob?.isActive == true) return
    val token = uiState.searchContinuation ?: return
    val query = uiState.query.trim()
    if (query.isEmpty()) return
    val filter = uiState.searchFilter
    val existing = uiState.searchResults
    if (existing.isEmpty()) return

    uiState = uiState.copy(isLoadingMoreResults = true, error = null)
    viewModelScope.launch {
        try {
            val results = youTubeRepository.search(query, filter, continuation = token)
            if (uiState.query.trim() != query || uiState.searchFilter != filter) {
                return@launch
            }
            val added = results.tracks.filterNot { added -> existing.any { it.id == added.id } }
            uiState = uiState.copy(
                searchResults = existing + added,
                searchContinuation = results.continuation,
                isLoadingMoreResults = false,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogCatcher.e(TAG, "load more search results failed", error)
            if (uiState.query.trim() == query && uiState.searchFilter == filter) {
                uiState = uiState.copy(
                    isLoadingMoreResults = false,
                    error = error.message ?: app.getString(R.string.error_search_failed),
                )
            } else {
                uiState = uiState.copy(isLoadingMoreResults = false)
            }
        }
    }
}

internal fun TunePlayerViewModel.clearSearchHistory() {
    app.settingsStore.clearSearchHistory()
    uiState = uiState.copy(searchHistory = emptyList())
    viewModelScope.launch {
        runCatching { app.database.dao().clearSearchHistory() }
            .onFailure { LogCatcher.w(TAG, "search history clear failed", it) }
    }
}
