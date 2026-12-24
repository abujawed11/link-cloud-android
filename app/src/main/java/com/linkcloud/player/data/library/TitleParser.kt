package com.linkcloud.player.data.library

import java.util.Locale

/**
 * Turns scene-style file names into a display title (port of the Windows
 * app's Models/TitleParser.cs), e.g.
 * "Sita.Ramam.2022.1080p.AMZN.WEB-DL.Hindi-Telugu.DDP5.1.H.264.mkv"
 *   → title "Sita Ramam", year 2022, quality "1080p", languages [Hindi, Telugu].
 * Episodes are recognised too:
 * "Mirzapur.S01E03.Bhaukaal.1080p.AMZN.WEB-DL.mkv"
 *   → title "Mirzapur" (the show), season 1, episode 3, episodeTitle "Bhaukaal".
 *
 * Keep the rules the same as on Windows, so both apps group shows alike.
 */
object TitleParser {
    data class Result(
        /** The movie's title, or for an episode the show's name. */
        val title: String,
        val year: Int?,
        val quality: String?,
        val languages: List<String>,
        /** Null when the name gives only an episode number ("Ep 5"). */
        val season: Int? = null,
        val episode: Int? = null,
        val episodeTitle: String? = null,
    ) {
        val isEpisode: Boolean get() = episode != null
    }

    // "S01E02", "S1 E2", "S01 EP02", "S01-E02", "Season 1 Episode 2"
    private val seasonEpisodeRx =
        Regex("""\bS(?:eason)?\s?(\d{1,2})\s?-?\s?E(?:p(?:isode)?)?\s?(\d{1,3})(?!\d)""", RegexOption.IGNORE_CASE)

    // "1x02" (two-digit episode, so "1920x1080" and "5.1x264" don't count)
    private val crossEpisodeRx = Regex("""\b(\d{1,2})x(\d{2})\b""", RegexOption.IGNORE_CASE)

    // "Episode 5", "Ep05", "Ep. 5", "E05" (no season)
    private val episodeOnlyRx = Regex("""\b(?:Episode|Ep|E)\s?[-#]?\s?(\d{1,3})\b""", RegexOption.IGNORE_CASE)

    // A second episode number of a double episode: "S01E01-E02" → "-E02".
    private val extraEpisodeRx = Regex("""^\s*-?\s*E\d{1,3}\b""", RegexOption.IGNORE_CASE)

    private val yearRx = Regex("""(?<!\d)(19[2-9]\d|20[0-4]\d)(?!\d)""")

    private val qualityRx = Regex("""\b(2160p|1080p|720p|576p|480p|4k|uhd)\b""", RegexOption.IGNORE_CASE)

    // Release/encoding tags that mark where the real title ends when there is no year.
    private val junkRx = Regex(
        """\b(2160p|1080p|720p|576p|480p|4k|uhd|web[- ]?dl|web[- ]?rip|bluray|blu[- ]ray|brrip|bdrip|hdrip|dvdrip|dvdscr|hdtv|hdcam|camrip|x264|x265|h ?26[45]|hevc|10bit|aac|ac3|ddp?\d|dts|amzn|nf|dsnp|hmax|dual audio|multi audio|uncut|proper|repack|hindi|tamil|telugu|english|malayalam|kannada|bengali|marathi)\b""",
        RegexOption.IGNORE_CASE,
    )

    // "www.SiteName.com - Movie..." / "SiteName.com - Movie..."
    private val sitePrefixRx = Regex("""^\s*(www\.[\w-]+\.\w+|[\w-]+\.(com|org|net|in|io|me|to|cc|xyz))\s*-\s*""", RegexOption.IGNORE_CASE)

    // "[Group] Movie..."
    private val bracketPrefixRx = Regex("""^\s*\[[^\]]*]\s*""")

    private val separatorsRx = Regex("""[._]+""")
    private val spacesRx = Regex("""\s+""")

    private val knownLanguages = listOf(
        "Hindi", "English", "Tamil", "Telugu", "Malayalam", "Kannada", "Bengali", "Marathi", "Punjabi",
        "Urdu", "Gujarati", "Japanese", "Korean", "Chinese", "Spanish", "French", "German", "Italian",
        "Russian", "Arabic", "Turkish", "Portuguese",
    )

    /** @param hasExtension false for a name the user typed (rename), so "Ep. 3" isn't cut as an extension. */
    fun parse(fileName: String, hasExtension: Boolean = true): Result {
        val bare = if (hasExtension) withoutExtension(fileName) else fileName.trim()
        var name = sitePrefixRx.replaceFirst(bare, "")
        name = bracketPrefixRx.replaceFirst(name, "")

        val s = name.replace(separatorsRx, " ").replace(spacesRx, " ").trim()

        val quality = qualityRx.find(s)?.value?.lowercase(Locale.ROOT)?.let {
            if (it == "2160p" || it == "4k" || it == "uhd") "4K" else it
        }

        val languages = knownLanguages
            .map { it to s.indexOf(it, ignoreCase = true) }
            .filter { it.second >= 0 }
            .sortedBy { it.second }
            .map { it.first }

        parseEpisode(s, quality, languages)?.let { return it }

        var year: Int? = null
        var title: String? = null
        for (m in yearRx.findAll(s)) {
            val before = cleanTitle(s.substring(0, m.range.first))
            if (before.isEmpty()) continue // e.g. a film actually called "2012"
            title = before
            year = m.value.toInt()
            break
        }

        if (title == null) {
            val junk = junkRx.find(s)
            title = if (junk != null && junk.range.first > 0) cleanTitle(s.substring(0, junk.range.first)) else cleanTitle(s)
        }
        if (title.isEmpty()) title = bare

        return Result(title, year, quality, languages)
    }

    /**
     * An episode when the name has an episode tag with the show's name before
     * it: the text before the tag (minus year and release tags) is the show,
     * the text after it, up to the release tags, the episode's title.
     */
    private fun parseEpisode(s: String, quality: String?, languages: List<String>): Result? {
        val withSeason = seasonEpisodeRx.find(s) ?: crossEpisodeRx.find(s)
        val tag = withSeason ?: episodeOnlyRx.find(s) ?: return null
        val season = if (withSeason != null) tag.groupValues[1].toInt() else null
        val episode = tag.groupValues[if (withSeason != null) 2 else 1].toInt()

        // The show: "Mirzapur 2018 Hindi" → "Mirzapur" (2018).
        var show = s.substring(0, tag.range.first)
        var year: Int? = null
        for (y in yearRx.findAll(show)) {
            val before = cleanTitle(show.substring(0, y.range.first))
            if (before.isEmpty()) continue
            show = before
            year = y.value.toInt()
            break
        }
        val junk = junkRx.find(show)
        if (junk != null && junk.range.first > 0) show = show.substring(0, junk.range.first)
        show = cleanTitle(show)
        if (show.isEmpty()) return null // "S01E03 - …": no show name to group by

        // The episode's title: "Bhaukaal 1080p AMZN" → "Bhaukaal".
        val rest = extraEpisodeRx.replaceFirst(s.substring(tag.range.last + 1), "")
        val end = minOf(
            junkRx.find(rest)?.range?.first ?: rest.length,
            yearRx.find(rest)?.range?.first ?: rest.length,
        )
        val episodeTitle = cleanTitle(rest.substring(0, end)).trimStart('-', ' ', ':').trim()

        return Result(
            show, year, quality, languages, season, episode,
            episodeTitle.takeIf { it.length > 1 && it.any(Char::isLetter) },
        )
    }

    /** Key that puts "Mirzapur", "mirzapur" and "Mirza-pur" in the same show. */
    fun seriesKey(title: String): String = title.filter(Char::isLetterOrDigit).lowercase(Locale.ROOT)

    // Same as .NET's Path.GetFileNameWithoutExtension: the last ".xyz" goes,
    // and any folder part (either slash) too.
    private fun withoutExtension(fileName: String): String {
        val name = fileName.substringAfterLast('/').substringAfterLast('\\')
        val dot = name.lastIndexOf('.')
        return if (dot >= 0) name.substring(0, dot) else name
    }

    private fun cleanTitle(s: String): String = s.trim().trimEnd('(', '[', '-', ' ', '{').trim()
}

/** Maps ISO 639 codes from media tracks ("hin", "tel", "en") to display names. */
object LanguageNames {
    private val cache = HashMap<String, String>()

    // ISO 639-2/B codes that differ from the /T codes Java's Locale knows.
    private val bibliographicCodes = mapOf(
        "fre" to "French", "ger" to "German", "chi" to "Chinese", "dut" to "Dutch", "gre" to "Greek",
        "per" to "Persian", "cze" to "Czech", "rum" to "Romanian", "slo" to "Slovak", "bur" to "Burmese",
    )

    // ISO 639-1 ("te") and 639-2/T ("tel") codes → English name, like .NET's
    // neutral cultures. Built once, on first use.
    private val byIsoCode: Map<String, String> by lazy {
        buildMap {
            for (two in Locale.getISOLanguages()) {
                val locale = Locale.forLanguageTag(two)
                val name = locale.getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotEmpty() && !it.equals(two, true) }
                    ?.substringBefore(' ') ?: continue
                put(two, name)
                runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { putIfAbsent(it, name) }
            }
        }
    }

    fun fromCode(code: String?): String? {
        val c = code?.trim()?.lowercase(Locale.ROOT)
        if (c.isNullOrEmpty() || c == "und" || c == "mis") return null
        synchronized(cache) {
            return cache.getOrPut(c) { lookup(code.trim()) }
        }
    }

    private fun lookup(original: String): String {
        val code = original.lowercase(Locale.ROOT)
        bibliographicCodes[code]?.let { return it }
        if (code.length == 2 || code.length == 3) {
            byIsoCode[code]?.let { return it }
        }
        // Not a code - probably already a name ("Hindi"); keep as is.
        return if (original.length > 3) original else original.uppercase(Locale.ROOT)
    }
}
