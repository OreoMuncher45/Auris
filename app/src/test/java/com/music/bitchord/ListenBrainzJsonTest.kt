package com.music.bitchord

import com.music.bitchord.data.scrobbling.ListenBrainzManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the ListenBrainz payload is made of, since it is assembled by hand
 * rather than by a serializer.
 *
 * [ListenBrainzManager.trackMetadata] concatenates quoted strings, so the only
 * thing standing between a song title and a malformed request is
 * [ListenBrainzManager.escapeJson]. Every test here reads the fragment back
 * with a real JSON parser, which is how a hole in the escaping gets caught: as a
 * parse failure or a changed value here, rather than as a 400 from the server
 * tomorrow.
 */
class ListenBrainzJsonTest {

    private fun roundTrip(value: String): String {
        val parsed = Json.parseToJsonElement("""{"track":"${ListenBrainzManager.escapeJson(value)}"}""").jsonObject
        return parsed.getValue("track").jsonPrimitive.content
    }

    /**
     * Reads the fragment back inside the object it is spliced into — the same
     * thing [ListenBrainzManager.submitListen] wraps it in.
     */
    private fun metadata(
        artist: String = "Artist",
        track: String = "Track",
        album: String? = "Album",
        durationMs: Long = 210_000L,
        extra: String = "",
    ): JsonObject = Json.parseToJsonElement(
        "{${ListenBrainzManager.trackMetadata(artist, track, album, durationMs, extra)}}",
    ).jsonObject.getValue("track_metadata").jsonObject

    @Test
    fun `control characters survive JSON escaping`() {
        val value = "line1\rline2\tTabbed\\path\"quoted\"\u0001"
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun `newlines and unicode survive JSON escaping`() {
        val value = "First\nSecond — 日本語"
        assertEquals(value, roundTrip(value))
    }

    @Test
    fun `the client named on a listen is this app`() {
        val additionalInfo = metadata().getValue("additional_info").jsonObject

        assertEquals("Auris", additionalInfo.getValue("submission_client").jsonPrimitive.content)
    }

    @Test
    fun `a title that looks like JSON stays inside its own string`() {
        val artist = """AC/DC", "injected": true, "x": {"y": 1}"""
        val track = "Track\u0000\tName\nLine2"

        val metadata = metadata(artist = artist, track = track, album = "Album\"\\")

        assertEquals(artist, metadata.getValue("artist_name").jsonPrimitive.content)
        assertEquals(track, metadata.getValue("track_name").jsonPrimitive.content)
        assertEquals("Album\"\\", metadata.getValue("release_name").jsonPrimitive.content)
        // An unescaped quote would have closed the string early and given the
        // listen keys it was never given, which is what the payload is for.
        assertFalse(metadata.containsKey("injected"))
        assertTrue(metadata.keys.containsAll(setOf("artist_name", "track_name", "additional_info")))
    }

    @Test
    fun `an unknown duration is left off rather than sent as zero`() {
        assertEquals(
            210_000L,
            metadata(durationMs = 210_000L).getValue("additional_info")
                .jsonObject.getValue("duration_ms").jsonPrimitive.long,
        )

        assertFalse(
            metadata(durationMs = 0L).getValue("additional_info").jsonObject.containsKey("duration_ms"),
        )
    }

    @Test
    fun `a blank album is not sent as a release name`() {
        assertFalse(metadata(album = null).containsKey("release_name"))
        assertFalse(metadata(album = "   ").containsKey("release_name"))
    }
}
