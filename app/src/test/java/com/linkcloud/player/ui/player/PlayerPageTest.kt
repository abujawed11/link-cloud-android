package com.linkcloud.player.ui.player

import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.api.FileState
import com.linkcloud.player.data.library.LibraryCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerPageTest {
    private fun card(id: Int, name: String, positionMs: Long = 0) = LibraryCard(
        FileItem(
            id = id,
            originalName = name,
            mimeType = "video/x-matroska",
            createdAt = "2026-01-0${id}T10:00:00Z",
            durationMs = 3_600_000,
            state = FileState(positionMs = positionMs, durationMs = 3_600_000),
        ),
        thumbnailUrl = null,
    )

    @Test fun episodeShowsItsShowAndTheNextOne() {
        val cards = listOf(
            card(5, "Film.2020.mkv"),
            card(4, "Show.S02E01.mkv"),
            card(3, "Show.S01E02.720p.mkv"),
            card(2, "Show.S01E02.1080p.mkv"),
            card(1, "Show.S01E01.mkv"),
        )
        assertEquals(3, playerPage(cards, 1).next?.id) // the newest copy of E2
        assertEquals(4, playerPage(cards, 3).next?.id) // not the other copy: on to season 2
        assertNull(playerPage(cards, 4).next)
        assertEquals("Show", playerPage(cards, 1).show?.name)
        assertEquals(emptyList<LibraryCard>(), playerPage(cards, 1).more)
    }

    @Test fun filmShowsOtherVideos() {
        val film = card(3, "Film.2020.mkv", positionMs = 60_000)
        assertEquals(listOf(2, 1), playerPage(listOf(film, card(2, "B.mkv"), card(1, "A.mkv")), 3).more.map { it.id })
        val page = playerPage(listOf(film, card(2, "B.mkv", positionMs = 60_000), card(1, "A.mkv")), 3)
        assertEquals("Continue Watching", page.moreTitle)
        assertEquals(listOf(2), page.more.map { it.id })
    }

    @Test fun unknownFileShowsNothing() = assertNull(playerPage(emptyList(), 1).card)
}
