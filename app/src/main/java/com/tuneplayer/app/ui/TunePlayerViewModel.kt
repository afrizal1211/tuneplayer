package com.tuneplayer.app.ui

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.tuneplayer.app.TunePlayerApp
import com.tuneplayer.app.log.LogCatcher
import com.tuneplayer.app.data.prefs.PlayStatsStore
import com.tuneplayer.app.data.db.PlaylistEntity
import com.tuneplayer.app.R
import com.tuneplayer.app.data.model.AudioInfo
import com.tuneplayer.app.data.model.Track
import com.tuneplayer.app.data.model.LibrarySort
import com.metrolist.innertubex.extraction.StreamResolveException
import com.tuneplayer.app.data.model.YouTubeAudioQuality
import com.tuneplayer.app.data.model.applySort
import com.tuneplayer.app.data.model.matchesQuery
import com.tuneplayer.app.data.youtube.YouTubeSearchFilter
import com.tuneplayer.app.data.discord.ActiveHoldState
import com.tuneplayer.app.data.discord.DiscordAssetRegistrar
import com.tuneplayer.app.data.discord.DiscordHoldContext
import com.tuneplayer.app.data.discord.DiscordPresenceDecision
import com.tuneplayer.app.data.discord.DiscordPresenceInputs
import com.tuneplayer.app.data.discord.LastAppliedVisiblePresence
import com.tuneplayer.app.data.discord.derivePlaybackSemanticState
import com.tuneplayer.app.data.discord.deriveRawDiscordPresenceDecision
import com.tuneplayer.app.data.discord.resolveDiscordPresenceDecision
import com.tuneplayer.app.data.prefs.AppTheme
import com.tuneplayer.app.data.prefs.FavoriteStore
import com.tuneplayer.app.data.lyrics.LyricsLine
import com.tuneplayer.app.data.lyrics.LyricsParser
import com.tuneplayer.app.data.lyrics.KuGouLyricsRepository
import com.tuneplayer.app.data.lyrics.activeLineIndex
import com.tuneplayer.app.data.lyrics.activeWordIndex
import com.tuneplayer.app.data.lyrics.LyricsLookup
import com.tuneplayer.app.data.lyrics.LyricsSource
import com.tuneplayer.app.playback.AudioEffects
import com.tuneplayer.app.playback.PlaybackService
import com.tuneplayer.app.playback.PlaybackKeys
import com.tuneplayer.app.playback.QueueBuilder
import com.tuneplayer.app.widget.NowPlayingWidget
import com.tuneplayer.app.ui.viewmodel.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal const val DEFAULT_SLEEP_MINUTES = 30

/** How long a buffering track may keep the last Discord card before hiding it. */
internal const val DISCORD_HOLD_TIMEOUT_MS = 8_000L

data class TunePlayerUiState(
    val localTracks: List<Track> = emptyList(),
    val searchResults: List<Track> = emptyList(),
    val searchTopResult: Track? = null,
    val searchFilter: YouTubeSearchFilter = YouTubeSearchFilter.ALL,
    /** Token for the next search page, or null when there are no more results. */
    val searchContinuation: String? = null,
    /** True while the next search page is being fetched. */
    val isLoadingMoreResults: Boolean = false,
    val searchCommitted: Boolean = false,
    val searchSuggestions: List<String> = emptyList(),
    val searchRecommendations: List<Track> = emptyList(),
    val isLoadingSuggestions: Boolean = false,
    val homeRecommendations: List<Track> = emptyList(),
    val homeShelves: List<com.tuneplayer.app.data.youtube.YouTubeHomeShelf> = emptyList(),
    val isLoadingHomeRecommendations: Boolean = false,
    val currentTrack: Track? = null,
    /** Codec/bitrate of the playing stream, when the player or resolver knows it. */
    val audioInfo: AudioInfo? = null,
    val query: String = "",
    val isLoadingLocal: Boolean = false,
    val isSearching: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val error: String? = null,
    val sleepDurationMillis: Long = 0,
    val isSleepTimerActive: Boolean = false,
    val sleepFinishTrack: Boolean = false,
    val keepScreenOn: Boolean = false,
    val skipSilence: Boolean = false,
    val crossfadeEnabled: Boolean = false,
    val crossfadeDurationSeconds: Float = 5f,
    val automixEnabled: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val gridLayout: Boolean = false,
    val dynamicColor: Boolean = true,
    val pureBlack: Boolean = false,
    val accent: String? = null,
    val searchHistory: List<String> = emptyList(),
    val historyTracks: List<Track> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    /** playlist id -> ordered song ids, populated from Room when tab opens. */
    val playlistTrackIds: Map<String, List<String>> = emptyMap(),
    /**
     * Every song row Room knows about, keyed by id.
     *
     * Playlists, stats, and history all store ids. A track that is in neither
     * the local scan, the downloads, nor the current search results still has
     * to resolve — otherwise a YouTube track saved to a playlist disappears
     * from that playlist after the app restarts.
     */
    val songsById: Map<String, Track> = emptyMap(),
    val playbackQueue: List<Track> = emptyList(),
    val queueIndex: Int = 0,
    val theme: AppTheme = AppTheme.System,
    val equalizerEnabled: Boolean = false,
    val eqBands: List<Int> = emptyList(),
    val eqBandFreqs: List<Int> = emptyList(),
    val eqBandRange: IntRange? = null,
    val eqPreset: Int = -1,
    val bassBoostLevel: Int = 0,
    val virtualizerLevel: Int = 0,
    val lyrics: String? = null,
    val isLoadingLyrics: Boolean = false,
    val syncedLyrics: List<LyricsLine> = emptyList(),
    val activeLyricIndex: Int = -1,
    /** Word within [activeLyricIndex] currently being sung, or -1 for line-only lyrics. */
    val activeWordIndex: Int = -1,
    /** Every line still being sung, including overlaps over the active one. */
    val activeLyricRows: List<Int> = emptyList(),
    val isShuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val playbackSpeed: Float = 1.0f,
    val favoriteIds: Set<String> = emptySet(),
    /** Liked tracks, resolved from Room so they survive a restart. */
    val favoriteTracks: List<Track> = emptyList(),
    val librarySort: LibrarySort = LibrarySort.Title,
    val librarySortDescending: Boolean = false,
    val libraryQuery: String = "",
    val youtubeSignedIn: Boolean = false,
    /** True when a stored credential is plaintext because the Keystore rejected the key. */
    val credentialsDegraded: Boolean = false,
    val youtubeAudioQuality: YouTubeAudioQuality = YouTubeAudioQuality.High,
    /** Tracks of a browsed artist/album; route holds the browseId. */
    val detailTracks: List<Track> = emptyList(),
    val detailTitle: String = "",
    val isLoadingDetail: Boolean = false,
    /** Shelves of a browsed category (Charts/Explore/Moods); route holds the browseId. */
    val categoryShelves: List<com.tuneplayer.app.data.youtube.YouTubeHomeShelf> = emptyList(),
    val categoryTitle: String = "",
    val isLoadingCategory: Boolean = false,
    val lyricsOffsetMs: Long = 0L,
    val lyricsSource: LyricsSource? = null,
    val downloadedTracks: List<Track> = emptyList(),
    val discordRpcEnabled: Boolean = false,
    val discordTokenSaved: Boolean = false,
    val discordConnected: Boolean = false,
    val discordShowWhenPaused: Boolean = false,
    val discordApplicationId: String? = null,
    /** Listening stats, loaded off the main thread when the Stats tab opens. */
    val stats: ListeningStats = ListeningStats(),
)

data class ListeningStats(
    val totalPlays: Int = 0,
    val distinctTracks: Int = 0,
    /** Sum of measured playback time, in milliseconds. */
    val listenedMs: Long = 0,
    val topTracks: List<Track> = emptyList(),
)

class TunePlayerViewModel(application: Application) : AndroidViewModel(application) {

    internal val app = application as TunePlayerApp
    internal val localRepository = app.localMusicRepository
    internal val youTubeRepository = app.youTubeMusicRepository
    internal val lrclibLyricsRepository = app.lrclibLyricsRepository
    internal val ovhLyricsRepository = app.ovhLyricsRepository
    internal val kuGouLyricsRepository = app.kuGouLyricsRepository
    internal var searchJob: Job? = null
    internal var searchSuggestionsJob: Job? = null
    internal val favoriteStore = app.favoriteStore
    internal val queueStore = app.queueStore
    internal val playStatsStore = app.playStatsStore
    /** Stream URIs are short-lived; LRU-capped, expire with the process. */
    internal val resolvedUris = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean =
            size > MAX_RESOLVED_CACHE
    }
    /** Remote queue entries being resolved right now, so a tick cannot double-fetch. */
    internal val resolvingQueueIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** browseId -> shelves cache for category pages (LRU-ish, capped at 8). */
    internal val categoryCache = LinkedHashMap<String, List<com.tuneplayer.app.data.youtube.YouTubeHomeShelf>>()
    internal var positionPollJob: kotlinx.coroutines.Job? = null
    /** Latest play request; cancelled by the next one so out-of-order resolves cannot override rapid taps. */
    internal var playJob: Job? = null
    internal var lyricsJob: Job? = null
    /** Coalesces history refresh requests; see refreshHistoryTracks(). */
    internal var historyJob: Job? = null
    internal var lyricsTrackId: String? = null
    internal var localLoadCompleted = false
    internal var knownDownloadErrors: Set<String> = emptySet()
    /** Download ids at the last collector pass; gates list/history refreshes. */
    internal var knownDownloadIds: Set<String> = emptySet()
    /** Debounces EQ slider persists; see setEqBand. */
    internal var eqPersistJob: Job? = null
    /** Play count for periodic event-table pruning; see recordHistory. */
    internal var eventInsertCounter = 0
    // Lyric-row cache; see lyric computation in startPositionPolling.
    internal var lyricRowsCacheLines: List<LyricsLine>? = null
    internal var lyricRowsCacheIndex: Int = Int.MIN_VALUE
    internal var lyricRowsCacheOffsetMs: Long = Long.MIN_VALUE
    internal var lyricRowsCache: List<Int> = emptyList()
    internal var mediaObserver: ContentObserver? = null
    internal val mediaChangeHandler = Handler(Looper.getMainLooper())
    internal val mediaChangeRunnable = Runnable {
        if (localLoadCompleted) loadLocalMusic()
    }

    /** Buffering hold state for Discord presence; null when nothing is held. */
    internal var discordHold: ActiveHoldState? = null
    internal var lastVisiblePresence: LastAppliedVisiblePresence? = null

    /** Latest ExoPlayer state, used to distinguish pause from buffering. */
    internal var playerPlaybackState: Int = Player.STATE_IDLE

    internal var uiState by mutableStateOf(TunePlayerUiState())

    /** Position and duration, separate so the 4 Hz poll does not copy uiState. */
    val progress = PlaybackProgress()

    /** Download progress, separate so download ticks do not copy uiState. */
    val downloadProgressState = DownloadProgressState()

    internal val controllerFuture = MediaController.Builder(
        application,
        SessionToken(application, ComponentName(application, PlaybackService::class.java)),
    ).buildAsync()

    internal var controller: MediaController? = null

    init {
        val offlineState = app.offlineDownloadManager.state.value
        uiState = uiState.copy(
            theme = app.settingsStore.theme,
            equalizerEnabled = app.settingsStore.equalizerEnabled,
            bassBoostLevel = app.settingsStore.bassBoostLevel,
            virtualizerLevel = app.settingsStore.virtualizerLevel,
            eqBands = normalizeEqBands(app.settingsStore.eqBands),
            eqBandFreqs = AudioEffects.UI_BAND_FREQS_HZ,
            eqBandRange = AudioEffects.UI_BAND_RANGE_MB,
            eqPreset = app.settingsStore.eqPreset,
            // Likes are read from Room in loadFavoriteIds(); the prefs set is
            // only a migration seed and would be empty after it runs.
            librarySort = app.settingsStore.librarySort,
            librarySortDescending = app.settingsStore.librarySortDescending,
            keepScreenOn = app.settingsStore.keepScreenOn,
            skipSilence = app.settingsStore.skipSilence,
            hapticsEnabled = app.settingsStore.hapticsEnabled,
            gridLayout = app.settingsStore.gridLayout,
            dynamicColor = app.settingsStore.dynamicColor,
            pureBlack = app.settingsStore.pureBlack,
            accent = app.settingsStore.accentColor,
            // searchHistory is read from Room by loadSearchHistory().
            playlists = emptyList(), // loaded async by refreshPlaylists()
            playlistTrackIds = emptyMap(),
            youtubeSignedIn = app.settingsStore.youtubeCookie != null,
            credentialsDegraded = app.settingsStore.credentialsDegraded,
            youtubeAudioQuality = app.settingsStore.youtubeAudioQuality,
            lyricsOffsetMs = app.settingsStore.lyricsOffsetMs,
            downloadedTracks = app.offlineDownloadManager.downloadedTracks(),
            discordRpcEnabled = app.settingsStore.discordRpcEnabled,
            discordTokenSaved = app.settingsStore.discordToken != null,
            discordShowWhenPaused = app.settingsStore.discordShowWhenPaused,
        )
        knownDownloadErrors = offlineState.errors.keys
        knownDownloadIds = offlineState.downloads.keys
        downloadProgressState.progress = offlineState.progress
        downloadProgressState.totalBytes = app.offlineDownloadManager.totalBytes()
        // External library changes (files synced, deleted, retagged) refresh
        // the local list without a manual pull. Registration fails softly
        // without the audio permission; the library empty state asks for it.
        val observer = object : ContentObserver(mediaChangeHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                mediaChangeHandler.removeCallbacks(mediaChangeRunnable)
                mediaChangeHandler.postDelayed(mediaChangeRunnable, MEDIA_CHANGE_DEBOUNCE_MS)
            }
        }
        mediaObserver = observer
        runCatching {
            app.contentResolver.registerContentObserver(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer,
            )
        }.onFailure { LogCatcher.w(TAG, "media observer registration failed", it) }
        loadFavoriteIds()
        loadSearchHistory()
        refreshPlaylists()
        viewModelScope.launch {
            app.offlineDownloadManager.state.collect { downloads ->
                // Progress ticks land in the holder only. The downloaded list,
                // total size, history, and queue restore depend solely on the
                // id set, so they refresh when a download starts/finishes,
                // not several times a second.
                downloadProgressState.progress = downloads.progress
                val newErrors = downloads.errors.keys - knownDownloadErrors
                knownDownloadErrors = downloads.errors.keys
                val idsChanged = downloads.downloads.keys != knownDownloadIds
                if (idsChanged) {
                    knownDownloadIds = downloads.downloads.keys
                    downloadProgressState.totalBytes = app.offlineDownloadManager.totalBytes()
                }
                uiState = uiState.copy(
                    downloadedTracks = if (idsChanged) {
                        app.offlineDownloadManager.downloadedTracks()
                    } else {
                        uiState.downloadedTracks
                    },
                    error = if (newErrors.isNotEmpty()) {
                        app.getString(R.string.download_failed)
                    } else {
                        uiState.error
                    },
                )
                if (idsChanged) {
                    refreshHistoryTracks()
                    maybeRestoreQueue()
                }
            }
        }
        viewModelScope.launch {
            app.discordRpcClient.connected.collect { connected ->
                val wasConnected = uiState.discordConnected
                uiState = uiState.copy(discordConnected = connected)
                if (connected && !wasConnected) {
                    // Registration is a network call, so it must not block the
                    // flow collector; a second coroutine keeps the collect hot.
                    viewModelScope.launch {
                        runCatching { updateDiscordPresence() }
                            .onFailure { LogCatcher.w(TAG, "Discord presence failed", it) }
                    }
                }
            }
        }
        // The playback service owns the player; failures it hits surface here.
        viewModelScope.launch {
            app.playbackErrorMessage.collect { message ->
                if (message != null) {
                    uiState = uiState.copy(error = message)
                    app.playbackErrorMessage.value = null
                }
            }
        }
        controllerFuture.addListener(
            {
                runCatching { controllerFuture.get() }
                    .onSuccess { connectedController ->
                        controller = connectedController
                        connectedController.addListener(object : Player.Listener {
                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                uiState = uiState.copy(isPlaying = isPlaying)
                                publishWidgetState()
                            }

                            override fun onMediaItemTransition(
                                mediaItem: MediaItem?,
                                reason: Int,
                            ) {
                                syncQueueIndexFromPlayer()
                                // The player holds a run of playable entries, not
                                // the whole queue, so keep the next remote entry
                                // resolved ahead of the player reaching its end.
                                prefetchNextQueueEntry()
                            }

                            override fun onPlaybackStateChanged(playbackState: Int) {
                                playerPlaybackState = playbackState
                                uiState = uiState.copy(isBuffering = playbackState == Player.STATE_BUFFERING)
                                if (playbackState == Player.STATE_ENDED) advanceAfterTrackEnded()
                            }

                            override fun onTracksChanged(tracks: Tracks) {
                                updateAudioInfo(tracks)
                            }
                        })
                        uiState = uiState.copy(
                            isPlaying = connectedController.isPlaying,
                            isShuffleEnabled = connectedController.shuffleModeEnabled,
                            repeatMode = connectedController.repeatMode,
                            playbackSpeed = connectedController.playbackParameters.speed,
                            audioInfo = audioInfoFromTracks(connectedController.currentTracks),
                        )
                        startPositionPolling()
                        maybeRestoreQueue()
                    }
                    .onFailure { error ->
                        LogCatcher.e(TAG, "Player connection failed", error)
                        uiState = uiState.copy(error = error.message ?: app.getString(R.string.error_connection))
                    }
            },
            ContextCompat.getMainExecutor(application),
        )
    }


    internal var pollTicks = 0

    /** Accumulated real playback time since the last stats flush. */
    internal var playedTimeAccumulatorMs = 0L


    // Cache for visibleLocalTracks: the getter runs during composition, and
    // filtering/sorting the whole library on every recomposition stalls the
    // UI thread once the library grows. Keyed by list identity plus inputs.
    private var visibleCacheSource: List<Track>? = null
    private var visibleCacheSourceSize: Int = -1
    private var visibleCacheQuery: String? = null
    private var visibleCacheSort: LibrarySort? = null
    private var visibleCacheDescending: Boolean = false
    private var visibleCacheResult: List<Track> = emptyList()

    /** Local library as the user wants it: filtered, then sorted. */
    val visibleLocalTracks: List<Track>
        get() {
            val source = uiState.localTracks
            val query = uiState.libraryQuery
            val sort = uiState.librarySort
            val descending = uiState.librarySortDescending
            if (visibleCacheSource === source &&
                visibleCacheSourceSize == source.size &&
                visibleCacheQuery == query &&
                visibleCacheSort == sort &&
                visibleCacheDescending == descending
            ) {
                return visibleCacheResult
            }
            val result = source
                .filter { it.matchesQuery(query) }
                .applySort(sort, descending)
            visibleCacheSource = source
            visibleCacheSourceSize = source.size
            visibleCacheQuery = query
            visibleCacheSort = sort
            visibleCacheDescending = descending
            visibleCacheResult = result
            return result
        }


    internal var sleepTimerJob: kotlinx.coroutines.Job? = null
    internal var sleepTimerFinishTrack = false


    // ---- Library bulk actions ----


    // ---- Playlists ----


    // ---- Stats ----


    internal var restoreAttempted = false


    /** Player item index -> uiState queue index; empty when no queue is loaded. */
    fun playNext() {
        val nextIndex = uiState.queueIndex + 1
        if (nextIndex in uiState.playbackQueue.indices) {
            playFromQueue(uiState.playbackQueue, nextIndex)
        }
    }


    // ---- Offline downloads ----


    // ---- Discord Rich Presence ----


    // ---- Lyrics ----


    internal companion object {
        const val TAG = "TunePlayerVM"
        const val MAX_RESOLVED_CACHE = 50
        const val END_TOLERANCE_MS = 750L

        /** Position poll cadence; must match the delay in startPositionPolling. */
        const val POLL_INTERVAL_MS = 250L

        /** Flush accumulated play time to Room this often. */
        const val PLAY_TIME_FLUSH_MS = 15_000L

        /** Coalesces bursts of MediaStore change notifications into one rescan. */
        const val MEDIA_CHANGE_DEBOUNCE_MS = 1_500L
        const val MAX_DISCORD_TEXT = 128
    }

    override fun onCleared() {
        positionPollJob?.cancel()
        // Flush a debounced EQ edit before the scope dies, or the last tweak
        // of a drag would be lost when the ViewModel is cleared mid-debounce.
        eqPersistJob?.cancel()
        if (uiState.eqBands.isNotEmpty()) {
            app.settingsStore.eqBands = uiState.eqBands
            app.settingsStore.eqPreset = uiState.eqPreset
        }
        mediaObserver?.let { observer ->
            runCatching { app.contentResolver.unregisterContentObserver(observer) }
        }
        mediaChangeHandler.removeCallbacks(mediaChangeRunnable)
        sleepTimerJob?.cancel()
        controller?.release()
        MediaController.releaseFuture(controllerFuture)
        // The repository is Application-scoped. Closing it here killed the
        // shared HttpClient on every rotation, and the next search failed
        // with "Parent job is Completed".
    }


}
