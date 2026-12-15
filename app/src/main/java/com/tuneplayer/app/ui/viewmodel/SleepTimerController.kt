package com.tuneplayer.app.ui.viewmodel

import androidx.lifecycle.viewModelScope
import com.tuneplayer.app.ui.TunePlayerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.tuneplayer.app.ui.DEFAULT_SLEEP_MINUTES
import com.tuneplayer.app.ui.TunePlayerViewModel.Companion.END_TOLERANCE_MS

/** Volume fade window before the sleep timer pauses playback. */
private const val SLEEP_FADE_MS = 15_000L

/**
 * Sleep timer is wall-clock: it counts down regardless of pause or track changes.
 *
 * When "finish current track" is armed the wait happens on the player's
 * own end-of-media event instead of a [delay], so pausing does not burn
 * the remaining wall-clock budget.
 *
 * Either way the stop fades: volume ramps to silence over the last
 * [SLEEP_FADE_MS] instead of cutting mid-phrase. Cancellation always
 * restores volume, so a cancelled fade never leaves playback muted.
 */
internal fun TunePlayerViewModel.startSleepTimer() {
    sleepTimerJob?.cancel()
    val duration = uiState.sleepDurationMillis
    // Finish-track arms with duration 0; its wait is the player's own
    // end-of-media, so only the plain countdown requires a duration.
    if (!uiState.isSleepTimerActive || (duration <= 0 && !sleepTimerFinishTrack)) return
    sleepTimerJob = viewModelScope.launch {
        try {
            if (sleepTimerFinishTrack) {
                // Wait for the player to reach the end of the current item,
                // fading over its final seconds.
                while (true) {
                    if (!uiState.isSleepTimerActive) break
                    val player = controller ?: break
                    val trackDuration = player.duration
                    val position = player.currentPosition
                    if (trackDuration > 0 && position >= trackDuration - END_TOLERANCE_MS) break
                    if (trackDuration > 0) {
                        val remaining = trackDuration - position
                        if (remaining in 1..SLEEP_FADE_MS) {
                            runCatching {
                                player.volume = (remaining.toFloat() / SLEEP_FADE_MS)
                                    .coerceIn(0f, 1f)
                            }
                        }
                    }
                    delay(500)
                }
            } else {
                val fadeMs = minOf(SLEEP_FADE_MS, duration / 2)
                if (duration > fadeMs) delay(duration - fadeMs)
                val steps = 30
                val stepDelayMs = (fadeMs / steps).coerceAtLeast(1L)
                for (step in 1..steps) {
                    if (!uiState.isSleepTimerActive) break
                    val player = controller ?: break
                    runCatching { player.volume = 1f - step.toFloat() / steps }
                    delay(stepDelayMs)
                }
            }
            if (uiState.isSleepTimerActive) {
                controller?.pause()
            }
        } finally {
            runCatching { controller?.volume = 1f }
        }
        if (!uiState.isSleepTimerActive) return@launch
        uiState = uiState.copy(isSleepTimerActive = false, sleepDurationMillis = 0)
        sleepTimerJob = null
        sleepTimerFinishTrack = false
    }
}

internal fun TunePlayerViewModel.cancelSleepTimer() {
    sleepTimerJob?.cancel()
    // The job's finally also restores volume; do it here too in case the
    // job already finished its ramp but has not been replaced.
    runCatching { controller?.volume = 1f }
    sleepTimerJob = null
    sleepTimerFinishTrack = false
    uiState = uiState.copy(isSleepTimerActive = false)
}

/** Selecting a duration starts the countdown immediately, disarming finish-track. */
internal fun TunePlayerViewModel.setSleepDuration(minutes: Int) {
    sleepTimerFinishTrack = false
    uiState = uiState.copy(
        sleepDurationMillis = minutes.toLong() * 60 * 1000,
        isSleepTimerActive = minutes > 0,
        sleepFinishTrack = false,
    )
    startSleepTimer()
}

/**
 * Arms "stop when the current track ends" instead of a wall-clock countdown.
 * The duration picker still reports an active timer; the stop happens at
 * the track boundary.
 */
internal fun TunePlayerViewModel.setSleepFinishTrack() {
    sleepTimerFinishTrack = true
    uiState = uiState.copy(
        sleepDurationMillis = 0,
        isSleepTimerActive = true,
        sleepFinishTrack = true,
    )
    startSleepTimer()
}

internal fun TunePlayerViewModel.toggleSleepTimer() {
    if (uiState.isSleepTimerActive) {
        cancelSleepTimer()
    } else {
        setSleepDuration(DEFAULT_SLEEP_MINUTES)
    }
}
