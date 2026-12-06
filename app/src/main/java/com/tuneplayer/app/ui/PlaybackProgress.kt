package com.tuneplayer.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue

/**
 * Playback position and duration, kept apart from [TunePlayerUiState].
 *
 * The position poll runs four times a second. When these two values lived in
 * the UI state, every tick replaced the whole 80-field object, so every reader
 * of any field recomposed at that rate. Kept in their own holder, only the
 * composables that read them recompose.
 */
class PlaybackProgress {
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)

    fun update(positionMs: Long, durationMs: Long) {
        this.positionMs = positionMs
        this.durationMs = durationMs
    }

    fun reset() = update(0L, 0L)
}
