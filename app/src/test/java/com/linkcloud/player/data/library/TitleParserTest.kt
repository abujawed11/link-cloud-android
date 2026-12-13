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

    @Test fun noYearCutsAtFirstReleaseTag() = check("Some.Show.S01E02.WEB-DL.x264.mkv", "Some Show S01E02", null, null)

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
