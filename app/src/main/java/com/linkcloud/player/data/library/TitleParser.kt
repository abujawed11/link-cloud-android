package com.linkcloud.player.data.library

import java.util.Locale

/**
 * Turns scene-style file names into a display title (port of the Windows
 * app's Models/TitleParser.cs), e.g.
 * "Sita.Ramam.2022.1080p.AMZN.WEB-DL.Hindi-Telugu.DDP5.1.H.264.mkv"
 *   → title "Sita Ramam", year 2022, quality "1080p", languages [Hindi, Telugu].
 */
object TitleParser {
    data class Result(val title: String, val year: Int?, val quality: String?, val languages: List<String>)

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

    fun parse(fileName: String): Result {
        val bare = withoutExtension(fileName)
        var name = sitePrefixRx.replaceFirst(bare, "")
        name = bracketPrefixRx.replaceFirst(name, "")

        val s = name.replace(separatorsRx, " ").replace(spacesRx, " ").trim()

        val quality = qualityRx.find(s)?.value?.lowercase(Locale.ROOT)?.let {
            if (it == "2160p" || it == "4k" || it == "uhd") "4K" else it
        }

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

        val languages = knownLanguages
            .map { it to s.indexOf(it, ignoreCase = true) }
            .filter { it.second >= 0 }
            .sortedBy { it.second }
            .map { it.first }

        return Result(title, year, quality, languages)
    }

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
