package com.linkcloud.player.data.library

import com.linkcloud.player.data.api.FileItem

/** Where a video sits in its show. */
data class EpisodeInfo(
    val series: String,
    val year: Int?,
    /** Null when the name gives only an episode number. */
    val season: Int?,
    val number: Int,
    val title: String?,
) {
    /** Groups episodes into one show, ignoring case and punctuation. */
    val seriesKey: String = TitleParser.seriesKey(series)

    /** For sorting and season tabs: an episode with no season counts as season 1. */
    val seasonNumber: Int get() = season ?: 1

    /** "S1 E3", or "E3" when there is no season. */
    val code: String get() = if (season != null) "S$season E$number" else "E$number"

    /** Episode list heading: "3. Bhaukaal" or "Episode 3". */
    val heading: String get() = if (title != null) "$number. $title" else "Episode $number"
}

/** One file as the library shows it (port of the Windows app's Models/FileCard.cs). */
data class LibraryCard(
    val file: FileItem,
    /** Thumbnail URL (cookie auth, versioned), or null when the server has none yet. */
    val thumbnailUrl: String?,
) {
    private val parsed = TitleParser.parse(file.originalName)

    val id: Int get() = file.id

    /** A name the user chose (rename) is shown as typed; otherwise the title parsed from the file name. */
    val title: String = if (file.hasDisplayName) file.displayName!!.trim() else parsed.title
    val year: Int? = if (file.hasDisplayName) null else parsed.year
    val quality: String? = parsed.quality

    /** Set when the video belongs to a show: its name has an episode tag, or it was put in one by hand. */
    val episode: EpisodeInfo? = findEpisode()

    val displayTitle: String
        get() = episode?.let { "${it.series} · ${it.code}" } ?: year?.let { "$title ($it)" } ?: title

    /** For big headings (hero, player): the title without the year, or "Mirzapur · S1 E3". */
    val headline: String get() = if (episode != null) displayTitle else title

    /**
     * What the rename box starts with. For an episode the full
     * "Mirzapur S01E03 Bhaukaal", so saving it keeps it in its show.
     */
    val editableTitle: String
        get() {
            val e = episode
            if (e == null || file.hasDisplayName) return title
            val season = e.season?.let { "S" + it.toString().padStart(2, '0') }.orEmpty()
            return listOfNotNull(e.series, season + "E" + e.number.toString().padStart(2, '0'), e.title).joinToString(" ")
        }

    /**
     * Same rules as the Windows app's FileCard.ParseEpisode. A show set by hand
     * (saved on the server) wins: "" takes the video out of any show, a name
     * puts it into that show, with the season and episode set by hand or else
     * read from the names. Otherwise it's automatic: a display name that reads
     * as an episode wins over the file name's, and renaming an episode to just
     * its title keeps it in the show.
     */
    private fun findEpisode(): EpisodeInfo? {
        if (!file.isVideo) return null
        val shownName = file.displayName?.trim()?.takeIf { it.isNotEmpty() }
        val typed = shownName?.let { TitleParser.parse(it, hasExtension = false) }?.takeIf { it.isEpisode }
        val fromName = typed ?: parsed.takeIf { it.isEpisode }
        val episodeTitle = when {
            typed != null -> typed.episodeTitle
            fromName != null -> shownName ?: fromName.episodeTitle
            else -> null
        }

        val byHand = file.seriesName?.trim()
        if (byHand == null) {
            return fromName?.let { EpisodeInfo(it.title, it.year, it.season, it.episode ?: 0, episodeTitle) }
        }
        if (byHand.isEmpty()) return null // taken out of any show
        return EpisodeInfo(
            series = byHand,
            year = fromName?.year,
            season = file.seriesSeason ?: fromName?.season,
            number = file.seriesEpisode ?: fromName?.episode ?: 0,
            title = episodeTitle ?: shownName,
        )
    }

    /** Audio languages the server read from the file, else the ones in the file name. */
    val languages: List<String> =
        file.mediaInfo?.audio?.mapNotNull { LanguageNames.fromCode(it.language) }?.distinct()?.takeIf { it.isNotEmpty() }
            ?: parsed.languages

    val createdAtMs: Long = Dates.parse(file.createdAt) ?: 0L

    val positionMs: Long get() = file.state?.positionMs ?: 0L

    /** Length: from the server's media info, else from the saved watch state. */
    val durationMs: Long = file.durationMs?.takeIf { it > 0 } ?: file.state?.durationMs ?: 0L

    /** Worth offering "Resume": past the first 30 s and not basically finished (same rule as Windows). */
    val isResumable: Boolean
        get() = positionMs >= 30_000 && (durationMs <= 0 || positionMs < durationMs * 0.95)

    val progressFraction: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    val remainingMs: Long get() = (durationMs - positionMs).coerceAtLeast(0)

    /** Orders Continue Watching (most recent first). */
    val lastWatchedMs: Long =
        Dates.parse(file.state?.lastWatchedAt) ?: Dates.parse(file.state?.progressUpdatedAt) ?: 0L

    val isWatched: Boolean get() = file.state?.watched == true
    val isFavorite: Boolean get() = file.state?.favorite == true

    /** Searchable: original name, shown title, show, episode title and languages (same as the Windows search box). */
    fun matches(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return file.originalName.contains(q, ignoreCase = true) ||
            title.contains(q, ignoreCase = true) ||
            episode?.series?.contains(q, ignoreCase = true) == true ||
            episode?.title?.contains(q, ignoreCase = true) == true ||
            languages.any { it.contains(q, ignoreCase = true) }
    }
}

enum class LibrarySort(val label: String) {
    RecentlyAdded("Recently added"),
    Name("Name"),
    Size("Size"),
    LastWatched("Last watched"),
}

object LibraryOrdering {
    /** Cards with a resume point, most recently watched first. */
    fun continueWatching(cards: List<LibraryCard>): List<LibraryCard> =
        cards.filter { it.isResumable }.sortedByDescending { it.lastWatchedMs }

    /** "My List": favourites, newest first (cards come newest first). */
    fun favorites(cards: List<LibraryCard>): List<LibraryCard> = cards.filter { it.isFavorite }

    fun sort(cards: List<LibraryCard>, sort: LibrarySort): List<LibraryCard> = when (sort) {
        LibrarySort.RecentlyAdded -> cards.sortedWith(compareByDescending<LibraryCard> { it.createdAtMs }.thenByDescending { it.id })
        LibrarySort.Name -> cards.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayTitle })
        LibrarySort.Size -> cards.sortedByDescending { it.file.sizeBytes }
        // Never-watched files go last, newest first among themselves.
        LibrarySort.LastWatched -> cards.sortedWith(
            compareByDescending<LibraryCard> { it.lastWatchedMs }.thenByDescending { it.createdAtMs },
        )
    }
}
