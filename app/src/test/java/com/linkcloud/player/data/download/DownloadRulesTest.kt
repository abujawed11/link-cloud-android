package com.linkcloud.player.data.download

import com.linkcloud.player.data.api.FileItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadRulesTest {
    private fun name(original: String) = DownloadRules.fileName(FileItem(id = 7, originalName = original))

    @Test fun fileNames() {
        assertEquals("7.mkv", name("Sita.Ramam.2022.MKV"))
        assertEquals("7.bin", name("no extension"))
        assertEquals("7.bin", name("odd.x y"))
        assertEquals("7.bin", name("odd.../etc"))
    }

    @Test fun contentRanges() {
        assertEquals(DownloadRules.ContentRange(100, 1000), DownloadRules.parseContentRange("bytes 100-999/1000"))
        assertEquals(DownloadRules.ContentRange(100, null), DownloadRules.parseContentRange("bytes 100-999/*"))
        assertEquals(DownloadRules.ContentRange(null, 1000), DownloadRules.parseContentRange("bytes */1000"))
        assertNull(DownloadRules.parseContentRange("nonsense"))
        assertNull(DownloadRules.parseContentRange(null))
    }

    @Test fun retryDelays() = assertEquals(
        listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L),
        (1..6).map(DownloadRules::retryDelayMs),
    )

    @Test fun progress() {
        val d = Download(FileItem(id = 1), DownloadStatus.Downloading, received = 250, total = 1000, bytesPerSecond = 50, addedAt = 0)
        assertEquals(0.25f, d.fraction)
        assertEquals(15L, d.secondsLeft)
        assertNull(d.copy(bytesPerSecond = 0).secondsLeft)
        assertEquals(0f, d.copy(total = 0).fraction)
    }
}
