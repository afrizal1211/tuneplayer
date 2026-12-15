package com.tuneplayer.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Download progress, kept apart from [TunePlayerUiState] like [PlaybackProgress].
 *
 * Progress emits several times a second while downloading. When these values
 * lived in the UI state, every tick copied the whole state object and sorted
 * the downloaded list, so readers of any field recomposed at that rate. Kept
 * in their own holder, only the download rows and downloads screen recompose.
 */
class DownloadProgressState {
    var progress by mutableStateOf<Map<String, Float>>(emptyMap())
    var totalBytes by mutableLongStateOf(0L)
}
