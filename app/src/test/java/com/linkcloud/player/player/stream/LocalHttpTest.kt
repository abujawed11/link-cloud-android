package com.linkcloud.player.player.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalHttpTest {

    @Test fun parsesRanges() {
        assertEquals(0L..99L, LocalHttp.parseRange("bytes=0-99", 1000))
        assertEquals(500L..999L, LocalHttp.parseRange("bytes=500-", 1000))
        assertEquals(900L..999L, LocalHttp.parseRange("bytes=-100", 1000))
        assertEquals(0L..999L, LocalHttp.parseRange("bytes=-5000", 1000)) // suffix longer than the file
        assertEquals(990L..999L, LocalHttp.parseRange("bytes=990-5000", 1000)) // end clamped
        assertEquals(0L..9L, LocalHttp.parseRange("bytes=0-9, 20-29", 1000)) // first range only
        assertEquals(0L..9L, LocalHttp.parseRange("BYTES=0-9", 1000))
    }

    @Test fun rejectsUnsatisfiableRanges() {
        assertNull(LocalHttp.parseRange("bytes=1000-", 1000)) // starts past the end
        assertNull(LocalHttp.parseRange("bytes=50-10", 1000))
        assertNull(LocalHttp.parseRange("bytes=-0", 1000))
        assertNull(LocalHttp.parseRange("bytes=abc", 1000))
        assertNull(LocalHttp.parseRange("items=0-1", 1000))
    }

    @Test fun parsesRequestHead() {
        val head = LocalHttp.parseHead("get /secret?x=1 HTTP/1.1\r\nHost: 127.0.0.1\r\nrange:  bytes=10-20 ")
        assertEquals(RequestHead("GET", "/secret", "bytes=10-20"), head)
        assertNull(LocalHttp.parseHead("garbage"))
        assertEquals(RequestHead("HEAD", "/", null), LocalHttp.parseHead("HEAD / HTTP/1.1\r\nHost: x"))
    }

    @Test fun readsContentRange() {
        assertEquals(12345L, LocalHttp.totalFromContentRange("bytes 0-0/12345"))
        assertEquals(100L, LocalHttp.startFromContentRange("bytes 100-199/12345"))
        assertNull(LocalHttp.totalFromContentRange("bytes 0-0/*"))
        assertNull(LocalHttp.totalFromContentRange(null))
    }

    @Test fun formatsBytes() {
        assertEquals("512 KB", StreamCacheProxy.formatBytes(512L * 1024))
        assertEquals("66.0 MB", StreamCacheProxy.formatBytes(66L * 1024 * 1024))
        assertEquals("3.84 GB", StreamCacheProxy.formatBytes((3.84 * (1L shl 30)).toLong()))
    }
}
