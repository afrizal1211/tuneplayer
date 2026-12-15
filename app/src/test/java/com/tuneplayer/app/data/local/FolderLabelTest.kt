package com.tuneplayer.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderLabelTest {

    @Test
    fun relativePathWins() {
        assertEquals("Music", resolveFolderLabel("Music/", null))
        assertEquals("Download/Sub", resolveFolderLabel("Download/Sub/", null))
    }

    @Test
    fun blankRelativeFallsBackToDataParent() {
        assertEquals(
            "Music",
            resolveFolderLabel("", "/storage/emulated/0/Music/song.mp3"),
        )
    }

    @Test
    fun missingRelativeUsesDataParent() {
        assertEquals(
            "Music",
            resolveFolderLabel(null, "/storage/emulated/0/Music/song.mp3"),
        )
    }

    @Test
    fun noPathsIsNull() {
        assertNull(resolveFolderLabel(null, null))
        assertNull(resolveFolderLabel("", null))
    }

    @Test
    fun whitespaceTrimmed() {
        assertEquals("Music", resolveFolderLabel("  Music/  ", null))
    }
}
