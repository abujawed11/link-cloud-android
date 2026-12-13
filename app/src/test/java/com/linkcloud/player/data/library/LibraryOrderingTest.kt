package com.linkcloud.player.data.library

import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.api.FileState
import com.linkcloud.player.data.api.MediaInfo
import com.linkcloud.player.data.api.MediaTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryOrderingTest {

    private fun card(
        id: Int,
        name: String = "File$id.mkv",
        created: String = "2026-01-0${id}T10:00:00Z",
        size: Long = 0,
        positionMs: Long = 0,
        durationMs: Long = 3_600_000,
        lastWatched: String? = null,
        favorite: Boolean = false,
        audio: List<String> = emptyList(),
    ) = LibraryCard(
        FileItem(
            id = id,
            originalName = name,
            sizeBytes = size,
            mimeType = "video/x-matroska",
            createdAt = created,
            durationMs = durationMs,
            mediaInfo = MediaInfo(audio = audio.map { MediaTrack(language = it) }),
            state = FileState(positionMs = positionMs, durationMs = durationMs, lastWatchedAt = lastWatched, favorite = favorite),
        ),
        thumbnailUrl = null,
    )

    @Test fun resumableNeeds30sAndUnder95Percent() {
        assertFalse(card(1, positionMs = 29_000).isResumable)
        assertTrue(card(1, positionMs = 30_000).isResumable)
        assertTrue(card(1, positionMs = 3_400_000).isResumable)
        assertFalse(card(1, positionMs = 3_420_000).isResumable) // exactly 95 %
    }

    @Test fun continueWatchingMostRecentFirst() {
        val cards = listOf(
            card(1, positionMs = 60_000, lastWatched = "2026-02-01T10:00:00Z"),
            card(2, positionMs = 10_000, lastWatched = "2026-02-05T10:00:00Z"), // too early to resume
            card(3, positionMs = 90_000, lastWatched = "2026-02-03T10:00:00Z"),
            card(4),
        )
        assertEquals(listOf(3, 1), LibraryOrdering.continueWatching(cards).map { it.id })
    }

    @Test fun sorts() {
        val cards = listOf(
            card(1, name = "banana.mkv", size = 30, lastWatched = "2026-02-01T10:00:00Z", positionMs = 40_000),
            card(2, name = "Apple.mkv", size = 10),
            card(3, name = "cherry.mkv", size = 20, lastWatched = "2026-02-03T10:00:00Z", positionMs = 40_000),
        )
        assertEquals(listOf(3, 2, 1), LibraryOrdering.sort(cards, LibrarySort.RecentlyAdded).map { it.id })
        assertEquals(listOf(2, 1, 3), LibraryOrdering.sort(cards, LibrarySort.Name).map { it.id })
        assertEquals(listOf(1, 3, 2), LibraryOrdering.sort(cards, LibrarySort.Size).map { it.id })
        // Never watched last.
        assertEquals(listOf(3, 1, 2), LibraryOrdering.sort(cards, LibrarySort.LastWatched).map { it.id })
    }

    @Test fun favoritesKeepOrder() {
        val cards = listOf(card(3, favorite = true), card(2), card(1, favorite = true))
        assertEquals(listOf(3, 1), LibraryOrdering.favorites(cards).map { it.id })
    }

    @Test fun searchMatchesTitleOriginalNameAndLanguages() {
        val c = card(1, name = "Sita.Ramam.2022.1080p.WEB-DL.mkv", audio = listOf("tel"))
        assertTrue(c.matches("sita ramam"))
        assertTrue(c.matches("Sita.Ramam")) // original name
        assertTrue(c.matches("telugu")) // audio language from media info
        assertTrue(c.matches("  "))
        assertFalse(c.matches("hindi"))
    }

    @Test fun renamedTitleShownAsTyped() {
        val c = LibraryCard(FileItem(id = 1, originalName = "x.2020.mkv", displayName = "  My Movie "), null)
        assertEquals("My Movie", c.title)
        assertEquals(null, c.year)
    }
}

class DatesTest {
    @Test fun thumbnailVersionMatchesWindows() {
        assertEquals("20261213T102030Z", Dates.thumbnailVersion("2026-12-13T10:20:30.123Z"))
        assertEquals("20261213T082030Z", Dates.thumbnailVersion("2026-12-13T10:20:30+02:00"))
    }

    @Test fun parse() {
        assertEquals(0L, Dates.parse("1970-01-01T00:00:00Z"))
        assertEquals(0L, Dates.parse("1970-01-01T00:00:00"))
        assertEquals(null, Dates.parse("nonsense"))
        assertEquals(null, Dates.parse(null))
    }
}
