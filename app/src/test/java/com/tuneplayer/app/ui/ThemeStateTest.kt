package com.tuneplayer.app.ui

import com.tuneplayer.app.data.prefs.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Theme flags are one immutable value so a reader never observes a half-applied
 * change. These cases pin the defaults and the read path the theme composable
 * uses.
 */
class ThemeStateTest {

    @Test
    fun `defaults follow the system with dynamic colour on`() {
        val state = ThemeState.Default
        assertEquals(AppTheme.System, state.theme)
        assertEquals(true, state.dynamicColor)
        assertEquals(false, state.pureBlack)
        assertNull(state.accent)
    }

    @Test
    fun `copy changes one field and keeps the rest`() {
        val state = ThemeState.Default.copy(pureBlack = true)
        assertEquals(true, state.pureBlack)
        assertEquals(AppTheme.System, state.theme)
    }

    @Test
    fun `equal values compare equal so a redundant apply does not recompose`() {
        assertEquals(ThemeState.Default, ThemeState())
        assertEquals(
            ThemeState(theme = AppTheme.Dark, accent = "#FF0000"),
            ThemeState(theme = AppTheme.Dark, accent = "#FF0000"),
        )
    }
}
