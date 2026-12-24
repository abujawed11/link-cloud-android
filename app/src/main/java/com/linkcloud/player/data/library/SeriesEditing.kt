package com.linkcloud.player.data.library

import com.linkcloud.player.data.api.SeriesAssignment

/**
 * Setting a show by hand: the checks and the episode numbering, same as the
 * Windows app's LibraryView.Series.cs. Saving is [LibraryRepository.setSeries].
 */
object SeriesEditing {
    const val MAX_NAME = 200
    private const val MAX_SEASON = 999
    private const val MAX_EPISODE = 9999

    /** What's wrong with the form, or null. Season may be empty; so may the episode unless [episodeRequired]. */
    fun validate(name: String, season: String, episode: String, episodeRequired: Boolean): String? = when {
        name.isBlank() -> "Enter the series name."
        TitleParser.seriesKey(name).isEmpty() -> "The series name needs a letter or digit."
        name.trim().length > MAX_NAME -> "That name is too long (max $MAX_NAME characters)."
        season.isNotEmpty() && !isNumber(season, MAX_SEASON) -> "Season must be from 0 to $MAX_SEASON, or empty."
        episode.isEmpty() -> if (episodeRequired) "Enter the episode number." else null
        !isNumber(episode, MAX_EPISODE) -> "Episode must be from 0 to $MAX_EPISODE."
        else -> null
    }

    private fun isNumber(text: String, max: Int): Boolean = text.toIntOrNull()?.let { it in 0..max } == true

    /** The number after the highest one used in that season of the show (1 for a new show). */
    fun nextFreeEpisode(series: Map<String, SeriesCard>, name: String, season: Int, exceptId: Int): Int =
        (series[TitleParser.seriesKey(name)]?.season(season)
            ?.filter { it.id != exceptId }
            ?.maxOfOrNull { it.episode?.number ?: 0 } ?: 0) + 1

    /** The videos among [cards], in name order ("Ep 2" before "Ep 10"): the order they are numbered in. */
    fun videosInOrder(cards: List<LibraryCard>): List<LibraryCard> =
        cards.filter { it.file.isVideo }.sortedWith { a, b -> compareNatural(a.file.originalName, b.file.originalName) }

    /** What "Group as series" suggests for [videos]: the show most of them are in already, else the first one's title. */
    fun suggestedName(videos: List<LibraryCard>): String =
        videos.mapNotNull { it.episode?.series }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?: videos.firstOrNull()?.title.orEmpty()

    /** The season to suggest: the one they share, "1" when none has any, empty (keep each one's own) when they differ. */
    fun suggestedSeason(videos: List<LibraryCard>): String {
        val seasons = videos.mapNotNull { it.episode?.seasonNumber }.distinct()
        return if (seasons.size > 1) "" else (seasons.firstOrNull() ?: 1).toString()
    }

    /**
     * Several videos into one show. Episode numbers come from the names;
     * videos without one are numbered in name order, skipping numbers already
     * used in that season of the show. [season] null = each keeps its own.
     */
    fun planGroup(cards: List<LibraryCard>, name: String, season: Int?, series: Map<String, SeriesCard>): List<SeriesAssignment> {
        val videos = videosInOrder(cards)
        val ids = videos.mapTo(HashSet()) { it.id }
        fun seasonOf(card: LibraryCard): Int? = season ?: card.episode?.season
        fun numberOf(card: LibraryCard): Int? = card.episode?.number?.takeIf { it > 0 }

        val taken = HashSet<Pair<Int, Int>>()
        series[TitleParser.seriesKey(name)]?.episodes?.filter { it.id !in ids }?.forEach { card ->
            card.episode?.let { taken.add(it.seasonNumber to it.number) }
        }
        videos.forEach { card -> numberOf(card)?.let { taken.add((seasonOf(card) ?: 1) to it) } }

        return videos.map { card ->
            val inSeason = seasonOf(card)
            val number = numberOf(card) ?: generateSequence(1) { it + 1 }.first { taken.add((inSeason ?: 1) to it) }
            SeriesAssignment(card.id, name.trim(), inSeason, number)
        }
    }

    /** The new name for every episode, keeping its season and number. */
    fun planRename(show: SeriesCard, name: String): List<SeriesAssignment> =
        show.episodes.map { SeriesAssignment(it.id, name.trim(), it.episode?.season, it.episode?.number) }

    private val runsRx = Regex("[0-9]+|[^0-9]+")

    /** Digit runs compare as numbers, the rest ignoring case. */
    internal fun compareNatural(a: String, b: String): Int {
        val pa = runsRx.findAll(a).map { it.value }.toList()
        val pb = runsRx.findAll(b).map { it.value }.toList()
        for (i in 0 until minOf(pa.size, pb.size)) {
            val c = if (pa[i][0] in '0'..'9' && pb[i][0] in '0'..'9') {
                val x = pa[i].trimStart('0')
                val y = pb[i].trimStart('0')
                if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
            } else {
                pa[i].compareTo(pb[i], ignoreCase = true)
            }
            if (c != 0) return c
        }
        return pa.size.compareTo(pb.size)
    }
}
