package com.tuneplayer.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Theme selection, held in one snapshot state object.
 *
 * This is deliberately outside the ViewModel: [com.tuneplayer.app.ui.theme.TunePlayerTheme]
 * wraps the whole screen, so it reads the theme above any ViewModel scope and
 * must survive configuration change without being tied to one screen.
 *
 * The flags are one immutable value rather than four separate `mutableStateOf`
 * properties. Changing the accent used to invalidate every reader of every
 * theme flag, and a half-applied change (new accent, old dark flag) was
 * observable for one frame. Assigning [state] is a single write.
 *
 * Persistence lives in [com.tuneplayer.app.data.prefs.SettingsStore]; this
 * holds no default of its own beyond [ThemeState.Default].
 */
object ThemeController {
    var state by mutableStateOf(ThemeState())
        private set

    val theme: com.tuneplayer.app.data.prefs.AppTheme get() = state.theme

    /** Wallpaper-derived palette (Android 12+). Ignored on older releases. */
    val dynamicColor: Boolean get() = state.dynamicColor

    /** Pure black backgrounds instead of Material's elevated grey. */
    val pureBlack: Boolean get() = state.pureBlack

    /** Manual accent override (#RRGGBB), null = follow theme/default. */
    val accent: String? get() = state.accent

    fun set(theme: com.tuneplayer.app.data.prefs.AppTheme) {
        state = state.copy(theme = theme)
    }

    fun updateDynamicColor(enabled: Boolean) {
        state = state.copy(dynamicColor = enabled)
    }

    fun updatePureBlack(enabled: Boolean) {
        state = state.copy(pureBlack = enabled)
    }

    fun updateAccent(value: String?) {
        state = state.copy(accent = value)
    }

    /** Applies a whole persisted configuration in one write. */
    fun applyFrom(
        theme: com.tuneplayer.app.data.prefs.AppTheme,
        dynamicColor: Boolean,
        pureBlack: Boolean,
        accent: String?,
    ) {
        state = ThemeState(theme, dynamicColor, pureBlack, accent)
    }
}

/**
 * One theme configuration. Immutable, so a reader never sees a mix of old and
 * new flags while the settings screen saves several values in a row.
 */
data class ThemeState(
    val theme: com.tuneplayer.app.data.prefs.AppTheme = com.tuneplayer.app.data.prefs.AppTheme.System,
    val dynamicColor: Boolean = true,
    val pureBlack: Boolean = false,
    val accent: String? = null,
) {
    companion object {
        val Default = ThemeState()
    }
}
