package com.music.bitchord.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two shapes of an HLS playlist, and the line between a playlist that can
 * be joined into one file and one that has to stay a package.
 *
 * Downloads used to read every playlist as a media playlist with an
 * `EXT-X-MAP`, so a master failed as "no initialisation segment" and a
 * transport-stream playlist — which legitimately has no map — failed the same
 * way. Both now route by their real shape.
 */
class HlsIndexTest {

    private fun media(body: String) = "#EXTM3U\n#EXT-X-VERSION:3\n$body"

    @Test
    fun aMasterPrefersItsDefaultAudioRendition() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",DEFAULT=NO,URI="audio-low.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="English",DEFAULT=YES,URI="audio-high.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aac"
            video.m3u8
        """.trimIndent()
        assertEquals("audio-high.m3u8", HlsIndex.masterVariant(master))
    }

    @Test
    fun aMasterWithoutAlternateAudioTakesTheBestVariant() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=128000
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2560000
            high.m3u8
        """.trimIndent()
        assertEquals("high.m3u8", HlsIndex.masterVariant(master))
    }

    @Test
    fun aMediaPlaylistIsNotAMaster() {
        assertNull(HlsIndex.masterVariant(media("#EXTINF:4.0,\npart-0.m4s")))
    }

    @Test
    fun aQuotedMapIsRead() {
        val (init, segments) = HlsIndex.media(
            media("#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4.0,\npart-0.m4s\n#EXTINF:4.0,\npart-1.m4s"),
        )
        assertEquals("init.mp4", init)
        assertEquals(listOf("part-0.m4s", "part-1.m4s"), segments)
    }

    @Test
    fun anUnquotedMapIsReadToo() {
        val (init, segments) = HlsIndex.media(
            media("#EXT-X-MAP:URI=init.mp4\n#EXTINF:4.0,\npart-0.m4s"),
        )
        assertEquals("init.mp4", init)
        assertEquals(listOf("part-0.m4s"), segments)
    }

    @Test
    fun aTransportStreamPlaylistHasNoMapAndIsStillValid() {
        val (init, segments) = HlsIndex.media(
            media("#EXTINF:4.0,\npart-0.ts\n#EXTINF:4.0,\npart-1.ts"),
        )
        assertNull(init)
        assertEquals(listOf("part-0.ts", "part-1.ts"), segments)
    }

    @Test
    fun anEncryptedPlaylistIsRefused() {
        val encrypted = media(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4.0,\npart-0.ts",
        )
        val refused = runCatching { HlsIndex.media(encrypted) }
        assertTrue(refused.isFailure)
    }

    @Test
    fun aPlaylistWithNoFragmentsIsRefused() {
        val refused = runCatching { HlsIndex.media(media("#EXT-X-ENDLIST")) }
        assertTrue(refused.isFailure)
    }
}
