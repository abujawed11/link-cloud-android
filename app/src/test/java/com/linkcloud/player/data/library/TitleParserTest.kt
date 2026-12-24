package com.linkcloud.player.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleParserTest {

    private fun check(file: String, title: String, year: Int?, quality: String?, languages: List<String> = emptyList()) {
        val r = TitleParser.parse(file)
        assertEquals("title of $file", title, r.title)
        assertEquals("year of $file", year, r.year)
        assertEquals("quality of $file", quality, r.quality)
        assertEquals("languages of $file", languages, r.languages)
    }

    @Test fun sceneName() = check(
        "Sita.Ramam.2022.1080p.AMZN.WEB-DL.Hindi-Telugu.DDP5.1.H.264.mkv",
        "Sita Ramam", 2022, "1080p", listOf("Hindi", "Telugu"),
    )

    @Test fun filmNamedAfterAYear() = check("2012.2009.1080p.BluRay.x264.mkv", "2012", 2009, "1080p")

    @Test fun sitePrefixAndBracketedYear() =
        check("www.SomeSite.com - Movie Name (2021) 720p.mkv", "Movie Name", 2021, "720p")

    @Test fun bareSitePrefix() = check("SomeSite.org - Movie.2019.mkv", "Movie", 2019, null)

    @Test fun groupPrefix() = check("[YTS] Inception.2010.4K.mkv", "Inception", 2010, "4K")

    @Test fun squareBracketYear() = check("The Batman [2022].mkv", "The Batman", 2022, null)

    @Test fun uhdAnd2160pMeanFourK() {
        assertEquals("4K", TitleParser.parse("Movie.2020.2160p.mkv").quality)
        assertEquals("4K", TitleParser.parse("Movie.2020.UHD.mkv").quality)
    }

    @Test fun noYearCutsAtFirstReleaseTag() = check("Some.Film.WEB-DL.x264.mkv", "Some Film", null, null)

    @Test fun noYearQualityOnlyTag() = check("Movie.2160p.mkv", "Movie", null, "4K")

    @Test fun plainName() = check("Holiday Video.mp4", "Holiday Video", null, null)

    @Test fun underscores() = check("my_home_video_2015.mp4", "my home video", 2015, null)

    @Test fun languagesInOrderOfAppearance() =
        check("Film.2020.English.Hindi.mkv", "Film", 2020, null, listOf("English", "Hindi"))

    @Test fun yearMustNotBePartOfALongerNumber() {
        val r = TitleParser.parse("Movie.20221.mkv")
        assertNull(r.year)
        assertEquals("Movie 20221", r.title)
    }

    @Test fun onlyATagFallsBackToTheName() = check("1080p.mkv", "1080p", null, "1080p")

    @Test fun nothingLeftUsesTheFileName() {
        // The title before the junk is empty and the whole string is a tag.
        assertEquals("x264", TitleParser.parse("x264.mkv").title)
    }

    @Test fun spacesAndNoExtension() = check("Movie Name 1999", "Movie Name", 1999, null)

    @Test fun folderPartIgnored() = check("some/folder/Movie.2001.mkv", "Movie", 2001, null)

    private fun checkEpisode(file: String, show: String, season: Int?, episode: Int, title: String? = null, year: Int? = null) {
        val r = TitleParser.parse(file)
        assertEquals("show of $file", show, r.title)
        assertEquals("season of $file", season, r.season)
        assertEquals("episode of $file", episode, r.episode)
        assertEquals("episode title of $file", title, r.episodeTitle)
        assertEquals("year of $file", year, r.year)
    }

    @Test fun episodeWithTitle() = checkEpisode("Mirzapur.S01E03.Bhaukaal.1080p.AMZN.WEB-DL.mkv", "Mirzapur", 1, 3, "Bhaukaal")

    @Test fun episodeTagStyles() {
        checkEpisode("Show S1 E2.mkv", "Show", 1, 2)
        checkEpisode("Show.S03 EP01.mkv", "Show", 3, 1)
        checkEpisode("Show S01-E02.mkv", "Show", 1, 2)
        checkEpisode("Show Season 1 Episode 12.mkv", "Show", 1, 12)
        checkEpisode("Show 5x14.mkv", "Show", 5, 14)
    }

    @Test fun episodeWithoutSeason() {
        checkEpisode("Show Episode 5.mkv", "Show", null, 5)
        checkEpisode("Show.EP05.720p.mkv", "Show", null, 5)
        checkEpisode("Show E05.mkv", "Show", null, 5)
    }

    @Test fun yearAndTagsLeaveTheShowName() =
        checkEpisode("Some.Show.2018.Hindi.S02E05.1080p.mkv", "Some Show", 2, 5, year = 2018)

    @Test fun doubleEpisode() = checkEpisode("Show.S01E01-E02.Pilot.mkv", "Show", 1, 1, "Pilot")

    @Test fun notEpisodes() {
        assertNull(TitleParser.parse("S01E03 - Something.mkv").episode) // no show name to group by
        assertNull(TitleParser.parse("Movie.2020.1920x1080.mkv").episode)
        assertNull(TitleParser.parse("Movie.2022.DDP5.1.H.264.mkv").episode)
    }

    @Test fun typedNameHasNoExtension() = assertEquals(3, TitleParser.parse("Show Ep. 3", hasExtension = false).episode)

    @Test fun seriesKeyIgnoresCaseAndPunctuation() =
        assertEquals(TitleParser.seriesKey("Mirzapur"), TitleParser.seriesKey("mirza-pur"))
}

class LanguageNamesTest {
    @Test fun isoCodes() {
        assertEquals("Hindi", LanguageNames.fromCode("hin"))
        assertEquals("Telugu", LanguageNames.fromCode("tel"))
        assertEquals("English", LanguageNames.fromCode("en"))
        assertEquals("French", LanguageNames.fromCode("fre"))
        assertEquals("German", LanguageNames.fromCode("ger"))
    }

    @Test fun undefinedIsNull() {
        assertNull(LanguageNames.fromCode("und"))
        assertNull(LanguageNames.fromCode(""))
        assertNull(LanguageNames.fromCode(null))
    }

    @Test fun namesKept() = assertEquals("Hindi", LanguageNames.fromCode("Hindi"))
}
