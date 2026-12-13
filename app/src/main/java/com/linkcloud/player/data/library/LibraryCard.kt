package com.linkcloud.player.data.library

import com.linkcloud.player.data.api.FileItem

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

    val displayTitle: String get() = year?.let { "$title ($it)" } ?: title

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

    /** Searchable: original name, shown title and languages (same as the Windows search box). */
    fun matches(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return file.originalName.contains(q, ignoreCase = true) ||
            title.contains(q, ignoreCase = true) ||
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
