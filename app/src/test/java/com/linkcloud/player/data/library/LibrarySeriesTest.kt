package com.linkcloud.player.data.library

import com.linkcloud.player.data.api.FileItem
import com.linkcloud.player.data.api.FileState
import com.linkcloud.player.data.api.SeriesAssignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LibrarySeriesTest {

    private fun card(
        id: Int,
        name: String,
        displayName: String? = null,
        seriesName: String? = null,
        season: Int? = null,
        episode: Int? = null,
        watched: Boolean = false,
        positionMs: Long = 0,
        lastWatched: String? = null,
        mimeType: String = "video/x-matroska",
    ) = LibraryCard(
        FileItem(
            id = id,
            originalName = name,
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = 100,
            createdAt = "2026-01-0${id}T10:00:00Z",
            durationMs = 3_600_000,
            seriesName = seriesName,
            seriesSeason = season,
            seriesEpisode = episode,
            state = FileState(positionMs = positionMs, durationMs = 3_600_000, watched = watched, lastWatchedAt = lastWatched),
        ),
        thumbnailUrl = null,
    )

    private fun onlyShow(vararg cards: LibraryCard): SeriesCard = LibrarySeries.group(cards.toList()).values.single()

    @Test fun groupsAndOrdersEpisodes() {
        val show = onlyShow(
            card(1, "Mirzapur.S02E01.mkv"),
            card(2, "mirzapur.S01E10.mkv"),
            card(3, "Mirzapur.S01E02.mkv"),
            card(4, "A Film 2020.mkv"),
        )
        assertEquals("Mirzapur", show.name)
        assertEquals(listOf(3, 2, 1), show.episodes.map { it.id })
        assertEquals(listOf(1, 2), show.seasons)
    }

    @Test fun shownNames() {
        val e = card(1, "Mirzapur.S01E03.Bhaukaal.1080p.mkv")
        assertEquals("Mirzapur · S1 E3", e.displayTitle)
        assertEquals("3. Bhaukaal", e.episode!!.heading)
        assertEquals("Mirzapur S01E03 Bhaukaal", e.editableTitle)
        assertEquals("E5", card(1, "Show Ep 5.mkv").episode!!.code)
    }

    @Test fun savingTheEditableTitleKeepsTheEpisode() {
        val e = card(1, "Mirzapur.S01E03.Bhaukaal.1080p.mkv")
        assertEquals(e.episode, card(1, e.file.originalName, displayName = e.editableTitle).episode)
    }

    @Test fun displayNameRules() {
        // Reads as an episode: wins over the file name.
        val renamed = card(1, "MZP_part3.mkv", displayName = "Mirzapur S01E03").episode!!
        assertEquals("Mirzapur", renamed.series)
        assertEquals(3, renamed.number)
        // Just a title: stays in the show, with that title.
        val titled = card(1, "Mirzapur.S01E03.mkv", displayName = "Bhaukaal").episode!!
        assertEquals("Mirzapur", titled.series)
        assertEquals("Bhaukaal", titled.title)
    }

    @Test fun setByHandWins() {
        val moved = card(1, "Mirzapur.S01E03.mkv", seriesName = "Other", season = 4).episode!!
        assertEquals("Other", moved.series)
        assertEquals(4, moved.season)
        assertEquals(3, moved.number) // still from the name
        assertNotNull(card(1, "clip.mkv", seriesName = "Other", season = 1, episode = 2).episode)
        assertNull(card(1, "Mirzapur.S01E03.mkv", seriesName = "").episode) // taken out of any show
    }

    @Test fun onlyVideosAreEpisodes() = assertNull(card(1, "Podcast Episode 5.mp3", mimeType = "audio/mpeg").episode)

    @Test fun nextUp() {
        fun e(n: Int, watched: Boolean = false, positionMs: Long = 0, last: String? = null) =
            card(n, "Show.S01E0$n.mkv", watched = watched, positionMs = positionMs, lastWatched = last)
        assertEquals(1, onlyShow(e(1), e(2)).nextUp.id)
        assertEquals(3, onlyShow(e(1), e(2, watched = true), e(3)).nextUp.id) // after the last watched
        assertEquals(1, onlyShow(e(1), e(2, watched = true)).nextUp.id) // the one skipped
        assertEquals(1, onlyShow(e(1, watched = true), e(2, watched = true)).nextUp.id)
        assertEquals(
            1, // part-way most recently
            onlyShow(
                e(1, positionMs = 60_000, last = "2026-02-05T10:00:00Z"),
                e(2, positionMs = 60_000, last = "2026-02-01T10:00:00Z"),
                e(3),
            ).nextUp.id,
        )
    }

    @Test fun groupingNumbersVideosInNameOrderAfterTakenOnes() {
        val inShow = card(1, "Show.S01E01.mkv")
        val series = LibrarySeries.group(listOf(inShow))
        val picked = listOf(card(2, "clip 10.mkv"), card(3, "clip 2.mkv"), card(4, "Other.S01E02.mkv"))
        assertEquals(
            listOf(
                SeriesAssignment(3, "Show", 1, 3), // 1 is in the show, 2 comes from a name
                SeriesAssignment(2, "Show", 1, 4),
                SeriesAssignment(4, "Show", 1, 2),
            ),
            SeriesEditing.planGroup(picked, " Show ", 1, series),
        )
    }

    @Test fun groupingWithoutASeasonKeepsEachOnesOwn() {
        val picked = listOf(card(1, "A.S01E01.mkv"), card(2, "A.S02E01.mkv"))
        assertEquals("", SeriesEditing.suggestedSeason(picked))
        assertEquals(listOf(1, 2), SeriesEditing.planGroup(picked, "B", null, emptyMap()).map { it.season })
    }

    @Test fun nextFreeEpisode() {
        val series = LibrarySeries.group(listOf(card(1, "Show.S01E01.mkv"), card(2, "Show.S01E04.mkv")))
        assertEquals(5, SeriesEditing.nextFreeEpisode(series, "show", 1, exceptId = 9))
        assertEquals(2, SeriesEditing.nextFreeEpisode(series, "Show", 1, exceptId = 2))
        assertEquals(1, SeriesEditing.nextFreeEpisode(series, "New", 1, exceptId = 9))
    }

    @Test fun formChecks() {
        assertNull(SeriesEditing.validate("Show", "", "3", episodeRequired = true))
        assertNull(SeriesEditing.validate("Show", "1", "", episodeRequired = false))
        assertNotNull(SeriesEditing.validate(" ", "1", "3", episodeRequired = true))
        assertNotNull(SeriesEditing.validate("---", "1", "3", episodeRequired = true))
        assertNotNull(SeriesEditing.validate("Show", "1000", "3", episodeRequired = true))
        assertNotNull(SeriesEditing.validate("Show", "1", "", episodeRequired = true))
    }

    @Test fun gridShowsEachShowOnce() {
        val cards = listOf(card(1, "Show.S01E01.mkv"), card(2, "Banana.mkv"), card(3, "Show.S01E02.Finale.mkv"), card(4, "Apple.mkv"))
        val series = LibrarySeries.group(cards)
        fun keys(query: String, sort: LibrarySort) = LibrarySeries.entries(cards, series, query, sort).map { it.key }
        assertEquals(listOf("file-4", "show-show", "file-2"), keys("", LibrarySort.RecentlyAdded))
        assertEquals(listOf("file-4", "file-2", "show-show"), keys("", LibrarySort.Name))
        assertEquals("show-show", keys("", LibrarySort.Size).first()) // all its episodes together
        assertEquals(listOf("show-show"), keys("finale", LibrarySort.Name)) // an episode's title finds the show
    }
}
