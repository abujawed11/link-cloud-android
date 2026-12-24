package com.linkcloud.player.ui.player

import com.linkcloud.player.data.subtitles.SubtitleSync
import com.linkcloud.player.player.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleOptionsTest {
    private val off = Track(-1, "Off")

    @Test fun externalFilesShowTheirNameAndCanBeRemoved() = assertEquals(
        listOf(
            SubtitleOption(-1, "Off", removable = false),
            SubtitleOption(3, "English", removable = false),
            SubtitleOption(5, "Movie.hi.srt", removable = true),
        ),
        subtitleOptions(listOf(off, Track(3, "English"), Track(5, "Track 1")), listOf(ExternalSubtitle(5, "Movie.hi.srt"))),
    )

    @Test fun removedFilesAreHidden() {
        val external = listOf(ExternalSubtitle(5, "Movie.hi.srt", removed = true))
        assertEquals(listOf(-1, 3), subtitleOptions(listOf(off, Track(3, "English"), Track(5, "x")), external).map { it.trackId })
        assertEquals(emptyList<SubtitleOption>(), subtitleOptions(listOf(off, Track(5, "x")), external)) // only "Off" left
    }

    @Test fun formatsTheServerSaves() {
        assertTrue(SubtitleSync.canSave("Movie.EN.SRT"))
        assertTrue(SubtitleSync.canSave("a.vtt"))
        assertFalse(SubtitleSync.canSave("a.sub"))
        assertFalse(SubtitleSync.canSave("srt"))
    }
}
