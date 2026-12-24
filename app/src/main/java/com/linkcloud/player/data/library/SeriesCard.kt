package com.linkcloud.player.data.library

/**
 * One show in the library: every episode with the same show name (port of the
 * Windows app's Models/SeriesCard.cs). Made from the library's own
 * [LibraryCard]s, so watch state and thumbnails stay the episodes' own.
 * Make them with [LibrarySeries.group], which sorts the episodes.
 */
data class SeriesCard(
    val key: String,
    /** The show's name as most of its episodes spell it. */
    val name: String,
    /** Never empty. Season, then episode; the newest copy first when an episode is there twice. */
    val episodes: List<LibraryCard>,
) {
    val seasons: List<Int> = episodes.map { it.seasonNumber }.distinct().sorted()

    /**
     * The episode "Play" starts: the one watched part-way most recently; else
     * the first unwatched one after the last watched; else the first unwatched;
     * else the first.
     */
    val nextUp: LibraryCard = episodes.filter { it.isResumable }.maxByOrNull { it.lastWatchedMs }
        ?: episodes.drop(episodes.indexOfLast { it.isWatched } + 1).firstOrNull()
        ?: episodes.firstOrNull { !it.isWatched }
        ?: episodes.first()

    /** The episode whose thumbnail stands for the show. */
    val poster: LibraryCard = nextUp.takeIf { it.thumbnailUrl != null }
        ?: episodes.firstOrNull { it.thumbnailUrl != null }
        ?: nextUp

    val year: Int? get() = episodes.firstNotNullOfOrNull { it.episode?.year }
    val watchedCount: Int get() = episodes.count { it.isWatched }
    val isWatched: Boolean get() = episodes.all { it.isWatched }
    val isFavorite: Boolean get() = episodes.all { it.isFavorite }
    val sizeBytes: Long get() = episodes.sumOf { it.file.sizeBytes }

    fun season(number: Int): List<LibraryCard> = episodes.filter { it.seasonNumber == number }

    fun matches(query: String): Boolean =
        name.contains(query.trim(), ignoreCase = true) || episodes.any { it.matches(query) }
}

private val LibraryCard.seasonNumber: Int get() = episode?.seasonNumber ?: 1

/** One tile of the "My Library" grid: a video on its own, or a whole show. */
sealed interface LibraryEntry {
    /** Unique in the grid. */
    val key: String

    /** The files behind the tile. */
    val cards: List<LibraryCard>

    data class Single(val card: LibraryCard) : LibraryEntry {
        override val key: String get() = "file-${card.id}"
        override val cards: List<LibraryCard> get() = listOf(card)
    }

    data class Show(val series: SeriesCard) : LibraryEntry {
        override val key: String get() = "show-${series.key}"
        override val cards: List<LibraryCard> get() = series.episodes
    }
}

object LibrarySeries {
    /** Every show in the library, by [SeriesCard.key]. */
    fun group(cards: List<LibraryCard>): Map<String, SeriesCard> =
        cards.filter { it.episode != null }
            .groupBy { it.episode!!.seriesKey }
            .mapValues { (key, episodes) -> SeriesCard(key, commonName(episodes), episodes.sortedWith(episodeOrder)) }

    /** The grid: each show once, other videos on their own; only what matches [query], sorted. */
    fun entries(cards: List<LibraryCard>, series: Map<String, SeriesCard>, query: String, sort: LibrarySort): List<LibraryEntry> {
        val shows: List<LibraryEntry> = series.values.filter { it.matches(query) }.map { LibraryEntry.Show(it) }
        val singles: List<LibraryEntry> = cards.filter { it.episode == null && it.matches(query) }.map { LibraryEntry.Single(it) }
        return sort(shows + singles, sort)
    }

    // A show counts as its newest / last watched episode, and all their sizes together.
    private fun sort(entries: List<LibraryEntry>, sort: LibrarySort): List<LibraryEntry> = when (sort) {
        LibrarySort.RecentlyAdded -> entries.sortedWith(
            compareByDescending<LibraryEntry> { it.addedMs }.thenByDescending { e -> e.cards.maxOf { it.id } },
        )
        LibrarySort.Name -> entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        LibrarySort.Size -> entries.sortedByDescending { e -> e.cards.sumOf { it.file.sizeBytes } }
        LibrarySort.LastWatched -> entries.sortedWith(
            compareByDescending<LibraryEntry> { e -> e.cards.maxOf { it.lastWatchedMs } }.thenByDescending { it.addedMs },
        )
    }

    private val LibraryEntry.addedMs: Long get() = cards.maxOf { it.createdAtMs }

    private val LibraryEntry.name: String
        get() = when (this) {
            is LibraryEntry.Single -> card.displayTitle
            is LibraryEntry.Show -> series.name
        }

    private val episodeOrder = compareBy<LibraryCard> { it.seasonNumber }
        .thenBy { it.episode?.number ?: 0 }
        .thenByDescending { it.createdAtMs }

    private fun commonName(episodes: List<LibraryCard>): String =
        episodes.groupBy { it.episode!!.series }.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, List<LibraryCard>>> { it.value.size }
                    .thenByDescending { e -> e.value.maxOf { it.createdAtMs } },
            )
            .first().key
}
