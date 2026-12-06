package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.jiosaavn.RawSongItem
import com.music.bitchord.data.jiosaavn.prioritizeExplicit
import com.music.bitchord.data.jiosaavn.selectBestSaavnStream
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.settings.AudioQuality
import com.music.bitchord.data.settings.DownloadQuality
import com.music.bitchord.data.settings.permits
import com.music.bitchord.data.sources.DeviceCodecs
import com.music.bitchord.data.sources.ModuleSource
import com.music.bitchord.data.sources.MusicSource
import com.music.bitchord.data.sources.SourceConfig
import com.music.bitchord.data.sources.SourceHealth
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.SourceResolver
import com.music.bitchord.data.sources.SourceStream
import com.music.bitchord.data.sources.StreamFormat
import com.music.bitchord.data.sources.StreamRequest
import com.music.bitchord.data.sources.TrackMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/**
 * The parts of the source layer that can be wrong quietly.
 *
 * The cross-source matcher gets most of the attention because it is the one
 * piece here whose failure isn't visible: a bad match doesn't crash or show an
 * error, it plays a different recording under the right title.
 */
class SourcesTest {

    private companion object {
        /** What the raced fakes below all claim to hold, so the matcher accepts them. */
        const val RACE_TITLE = "Paniyon Sa"
        const val RACE_ARTIST = "Atif Aslam"
    }

    // ---- Track identity -----------------------------------------------------

    @Test
    fun `track key round-trips`() {
        val key = SourceRegistry.trackKey("cfg-1", "track-42")
        assertEquals("cfg-1" to "track-42", SourceRegistry.parseTrackKey(key))
    }

    /** A module's own track ids are opaque and some issue ones containing colons. */
    @Test
    fun `track key survives separators inside the track id`() {
        val key = SourceRegistry.trackKey("cfg-1", "al::bum::7")
        assertEquals("cfg-1" to "al::bum::7", SourceRegistry.parseTrackKey(key))
    }

    /** A bare YouTube video id must not be mistaken for a source-backed one. */
    @Test
    fun `plain video ids are not source keys`() {
        assertNull(SourceRegistry.parseTrackKey("dQw4w9WgXcQ"))
        assertNull(SourceRegistry.parseTrackKey(""))
    }

    // ---- Format reporting ---------------------------------------------------

    @Test
    fun `lossless is decided by codec, not bitrate`() {
        assertEquals(true, StreamFormat(codec = "flac", kbps = 900).isLossless)
        assertEquals(true, StreamFormat(codec = "alac").isLossless)
        // A high sample rate does not rescue a lossy codec.
        assertEquals(false, StreamFormat(codec = "opus", sampleRateHz = 192_000).isLossless)
        // Unknown stays unknown rather than defaulting to "no".
        assertNull(StreamFormat().isLossless)
    }

    @Test
    fun `summary states depth and rate and drops bitrate when lossless`() {
        val hiRes = StreamFormat(codec = "flac", kbps = 4608, sampleRateHz = 192_000, bitDepth = 24)
        assertEquals("FLAC · 24-bit · 192 kHz", hiRes.summary)

        val lossy = StreamFormat(codec = "mp3", kbps = 320, sampleRateHz = 44_100)
        assertEquals("MP3 · 44.1 kHz · 320 kbps", lossy.summary)

        assertEquals("Unknown format", StreamFormat().summary)
    }

    @Test
    fun `Dolby Atmos is a distinct premium codec`() {
        val atmos = StreamFormat(codec = "eac3-joc")
        assertTrue(atmos.isDolbyAtmos)
        assertEquals(false, atmos.isLossless)
        assertEquals("Dolby Atmos", atmos.summary)
        assertTrue(SourceResolver.worthSwapping(atmos, StreamFormat(codec = "aac", kbps = 332)))
    }

    @Test
    fun `every Dolby delivery spelling is classified without inventing Atmos for TrueHD`() {
        val atmosAliases = listOf(
            "ac4", "ac-4", "AC4", "eac3-joc", "eac3_joc", "ec3-joc", "dolby-atmos",
            "eac3", "eac-3", "ec3", "ec-3", "ac3", "ac-3",
        )
        atmosAliases.forEach { alias ->
            val format = StreamFormat(codec = alias, kbps = 259)
            assertTrue("$alias should be Dolby", format.isDolby)
            assertTrue("$alias should be Atmos", format.isDolbyAtmos)
            assertEquals("$alias summary", "Dolby Atmos", format.summary)
        }

        listOf("truehd", "true-hd", "mlp").forEach { alias ->
            val format = StreamFormat(codec = alias)
            assertTrue(format.isDolby)
            assertFalse(format.isDolbyAtmos)
            assertEquals(true, format.isLossless)
            assertEquals("Dolby TrueHD", format.summary)
        }
        val mat = StreamFormat(codec = "mat")
        assertTrue(mat.isDolby)
        assertFalse(mat.isDolbyAtmos)
        assertEquals("Dolby MAT", mat.summary)
    }

    @Test
    fun `AC4 quality and Atmos modes outrank a generic MP4 container immediately`() {
        val source = ModuleSource(SourceConfig(kind = SourceKind.MODULE))
        val url = "https://cdn.example.com/moonlight.mp4"

        assertEquals("ac4", source.codecOf("audio/mp4", "ac4", url))
        assertEquals("ac4", source.codecOf("audio/ac4", null, url))
        assertEquals("ac4", source.codecOf("audio/mp4", null, "https://cdn.example.com/moonlight.ac4"))
        assertEquals(
            "eac3-joc",
            source.codecOf("audio/mp4", "best", url, audioModes = listOf("atmos")),
        )
        // A specific contradictory payload still wins over a free-text hint.
        assertEquals("flac", source.codecOf("audio/flac", "Dolby Atmos", url))

        val ac4 = StreamFormat(codec = "ac4", kbps = 259)
        assertFalse(SourceResolver.worthSwapping(StreamFormat(codec = "flac"), ac4))
        assertTrue(SourceResolver.worthSwapping(ac4, StreamFormat(codec = "flac")))
    }

    @Test
    fun `Tidal segmented FLAC and Atmos are read through their generic MP4 envelope`() {
        val source = ModuleSource(SourceConfig(kind = SourceKind.MODULE))
        val playlist = "file:///cache/tidal/playlist.m3u8"

        assertEquals("flac", source.codecOf("audio/mp4", "LOSSLESS", playlist))
        assertEquals("flac", source.codecOf("audio/mp4", "HI_RES_LOSSLESS", playlist))
        assertEquals("eac3-joc", source.codecOf("audio/mp4", "DOLBY_ATMOS", playlist))
        // A real payload codec remains more specific than either tier label.
        assertEquals("aac", source.codecOf("audio/aac", "LOSSLESS", playlist))
    }

    /**
     * ...and premium only where it is allowed to play. E-AC-3 ships with the
     * vendor image, not with Android, and a module that answers every request
     * with its Atmos master — the Tidal one does — hands a device without that
     * decoder a stream that cannot be selected, let alone played. Refusing it
     * at the source is what sends the track to somebody who can serve it;
     * nothing downstream gets a second chance to notice.
     *
     * The listener's own switch enters by the same door, because refusing for
     * taste and refusing for hardware have to leave the resolver in the same
     * state — anything else is a second code path for the rarer case.
     */
    @Test
    fun `an Atmos rendition is refused when it is not allowed to play`() {
        val atmos = StreamFormat(codec = "eac3-joc")
        assertTrue(ModuleSource.unplayable(atmos, atmosAllowed = false))
        assertFalse(ModuleSource.unplayable(atmos, atmosAllowed = true))

        // Nothing else is affected either way: a FLAC is a FLAC on every phone,
        // and an undescribed stream is still worth handing to the decoder.
        val flac = StreamFormat(codec = "flac", bitDepth = 16, sampleRateHz = 44_100)
        assertFalse(ModuleSource.unplayable(flac, atmosAllowed = false))
        assertFalse(ModuleSource.unplayable(StreamFormat(), atmosAllowed = false))
    }

    /**
     * The badge tiers. "Hi-Quality" exists to separate a module's 320kbps
     * stream from YouTube's 160kbps Opus, which the screen otherwise renders
     * identically — as nothing at all.
     */
    @Test
    fun `names a high-bitrate lossy stream without calling it lossless`() {
        val aac320 = NerdStats.Snapshot(mimeType = "audio/mp4a-latm", bitrateKbps = 320, sampleRateHz = 44_100, channels = 2)
        assertFalse(aac320.isLossless)
        assertTrue(aac320.isHiQuality)

        val opus160 = NerdStats.Snapshot(mimeType = "audio/opus", bitrateKbps = 160, sampleRateHz = 48_000, channels = 2)
        assertFalse(opus160.isHiQuality)

        // Lossless is its own badge and never doubles as this one, however
        // large the bitrate a FLAC reports.
        val flac = NerdStats.Snapshot(mimeType = "audio/flac", bitrateKbps = 1411, sampleRateHz = 44_100, channels = 2)
        assertTrue(flac.isLossless)
        assertFalse(flac.isHiQuality)
    }

    /**
     * A tier is earned by the stream, never by the offer. A module that
     * advertises LOSSLESS and then serves a 128kbps SoundCloud transcode is
     * the ordinary case, so nothing in [claimed] promotes a badge on its own.
     */
    @Test
    fun `the declared format never earns a quality tier by itself`() {
        val claimedHiQuality = NerdStats.Snapshot(
            mimeType = "audio/mp4a-latm",
            bitrateKbps = null,
            sampleRateHz = 44_100,
            channels = 2,
            claimed = StreamFormat(codec = "aac", kbps = 320),
        )
        assertFalse(claimedHiQuality.isHiQuality)

        val claimedLossless = NerdStats.Snapshot(
            mimeType = "audio/opus",
            bitrateKbps = 128,
            sampleRateHz = 48_000,
            channels = 2,
            claimed = StreamFormat(codec = "flac", sampleRateHz = 96_000, bitDepth = 24),
        )
        assertFalse(claimedLossless.isLossless)
        assertFalse(claimedLossless.isHiRes)

        val silent = NerdStats.Snapshot(mimeType = "audio/mp4a-latm", bitrateKbps = null, sampleRateHz = null, channels = null)
        assertFalse(silent.isHiQuality)
    }

    /**
     * Hi-Res is drawn off the measured depth and rate, which for a FLAC in MP4
     * only exist because the stream's own STREAMINFO was read — the container
     * states the rate as zero. See `PlaybackService.measure`.
     */
    @Test
    fun `hi-res is decided on measured depth and rate`() {
        val cd = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 1411,
            sampleRateHz = 44_100,
            channels = 2,
            bitDepth = 16,
        )
        assertTrue(cd.isLossless)
        assertFalse(cd.isHiRes)

        val hiRes = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 4608,
            sampleRateHz = 96_000,
            channels = 2,
            bitDepth = 24,
        )
        assertTrue(hiRes.isHiRes)

        // Nothing measured yet: no badge, however loud the claim.
        val unmeasured = NerdStats.Snapshot(
            mimeType = null,
            bitrateKbps = null,
            sampleRateHz = null,
            channels = null,
            claimed = StreamFormat(codec = "flac", sampleRateHz = 192_000, bitDepth = 24),
        )
        assertFalse(unmeasured.isLossless)
        assertFalse(unmeasured.isHiRes)
    }

    // ---- Cross-source matching ---------------------------------------------

    private fun song(title: String, artist: String, duration: String? = null, album: String? = null) =
        Song(videoId = "x", title = title, artist = artist, thumbnailUrl = null, durationText = duration, albumName = album)

    private fun matches(candidate: Song, title: String, artist: String, durationSec: Int? = null) =
        TrackMatcher.matches(candidate, title, artist, durationSec)

    @Test
    fun `matches the same recording across differing catalogue titles`() {
        assertTrue(
            matches(
                song("Bohemian Rhapsody (Remastered 2011)", "Queen"),
                title = "Bohemian Rhapsody",
                artist = "Queen",
            ),
        )
        assertTrue(
            matches(
                song("Sunflower", "Post Malone, Swae Lee"),
                title = "Sunflower (feat. Swae Lee)",
                artist = "Post Malone",
            ),
        )
        // Punctuation and case are not identity.
        assertTrue(
            matches(
                song("Don't Stop Me Now", "QUEEN"),
                title = "Dont Stop Me Now",
                artist = "Queen",
            ),
        )
    }

    @Test
    fun `matches CJK titles across punctuation and spacing differences`() {
        assertTrue(
            matches(
                song("夜に駆ける", "YOASOBI", duration = "4:20"),
                title = "夜 に 駆ける！",
                artist = "YOASOBI",
                durationSec = 261,
            ),
        )
        assertTrue(matches(song("좋은 날", "IU"), "좋은날", "IU"))
    }

    @Test
    fun `keeps substring matching strict for short Unicode titles`() {
        assertFalse(matches(song("愛情", "Artist"), "愛", "Artist"))
        assertFalse(matches(song("봄날", "Artist"), "봄", "Artist"))
    }

    /**
     * The one that sent this back for a rewrite. YouTube files the track under
     * the film it is from and credits the lead singer; the module holds the
     * same audio under the bare title and credits the duet. Every part of that
     * disagreement is packaging.
     */
    @Test
    fun `matches a film credit against a bare catalogue listing`() {
        assertTrue(
            matches(
                song("Paniyon Sa", "Atif Aslam, Tulsi Kumar", duration = "4:07"),
                title = "Paniyon Sa (From \"Satyameva Jayate\")",
                artist = "Atif Aslam",
                durationSec = 247,
            ),
        )
        // And the other way round, which is how a module-queued track finds
        // its YouTube seed for radio.
        assertTrue(
            matches(
                song("Paniyon Sa (From \"Satyameva Jayate\")", "Atif Aslam"),
                title = "Paniyon Sa",
                artist = "Atif Aslam, Tulsi Kumar",
            ),
        )
    }

    /** The trailing labels an upload hangs on a title with no brackets to hold them. */
    @Test
    fun `strips upload labelling from either side`() {
        assertTrue(matches(song("Tum Hi Ho", "Arijit Singh"), "Tum Hi Ho Full Song", "Arijit Singh"))
        assertTrue(
            matches(
                song("Kesariya", "Arijit Singh"),
                title = "Kesariya - Brahmastra | Official Video",
                artist = "Arijit Singh",
            ),
        )
        // "Artist - Title" uploads: the head is the credit, not the song.
        assertTrue(
            matches(
                song("Believer", "Imagine Dragons"),
                title = "Imagine Dragons - Believer",
                artist = "Imagine Dragons",
            ),
        )
    }

    @Test
    fun `refuses a different song by the same artist`() {
        assertFalse(
            matches(
                song("The Show Must Go On", "Queen"),
                title = "Bohemian Rhapsody",
                artist = "Queen",
            ),
        )
    }

    /**
     * The dangerous case: same title, different artist. A cover, a tribute
     * album, or a completely unrelated song that happens to share a name — all
     * of which a loose matcher would happily play instead.
     */
    @Test
    fun `refuses a cover by a different artist`() {
        assertFalse(
            matches(
                song("Hurt", "Johnny Cash"),
                title = "Hurt",
                artist = "Nine Inch Nails",
            ),
        )
    }

    @Test
    fun `accepts a shared artist when catalogues credit differently`() {
        assertTrue(
            matches(
                song("Numb / Encore", "Jay-Z & Linkin Park"),
                title = "Numb / Encore",
                artist = "Linkin Park",
            ),
        )
    }

    /**
     * Film catalogues credit from opposite ends: YouTube Music files this
     * under the composer, every store under the singer, and the two credits
     * share nothing at all. An exact runtime is what says they are the same
     * master anyway.
     */
    @Test
    fun `accepts a composer credit against a singer credit on an exact runtime`() {
        assertTrue(
            matches(
                song("Jhak Maar Ke", "Neeraj Shridhar", duration = "3:53"),
                title = "Jhak Maar Ke",
                artist = "Pritam",
                durationSec = 233,
            ),
        )
        // The remix and the acoustic cover from the same result set are the
        // reason this is safe: neither agrees on length.
        assertFalse(
            matches(
                song("Jhak Maar Ke", "Leo Lz Mix", duration = "4:01"),
                title = "Jhak Maar Ke",
                artist = "Pritam",
                durationSec = 233,
            ),
        )
    }

    /**
     * The runtime may only stand in for a credit when there *is* a runtime.
     * Without one there is nothing corroborating anything, and an unrelated
     * song sharing a title must still lose.
     */
    @Test
    fun `will not waive the credit check without a runtime to back it`() {
        assertFalse(matches(song("Jhak Maar Ke", "Neeraj Shridhar"), "Jhak Maar Ke", "Pritam"))
        assertFalse(
            matches(
                song("Jhak Maar Ke", "Neeraj Shridhar", duration = "3:53"),
                title = "Jhak Maar Ke",
                artist = "Pritam",
                durationSec = null,
            ),
        )
    }

    /** A properly credited copy always outranks one the runtime merely vouched for. */
    @Test
    fun `prefers a credited match over a runtime-vouched one`() {
        val target = TrackMatcher.Target("Jhak Maar Ke", "Pritam, Neeraj Shridhar", durationSec = 233)
        val vouched = song("Jhak Maar Ke", "Some Uploader", duration = "3:53")
        val credited = song("Jhak Maar Ke", "Neeraj Shridhar", duration = "3:53")
        assertEquals(credited, TrackMatcher.best(listOf(vouched, credited), target))
    }

    /** A name inside another name is not a shared credit. */
    @Test
    fun `refuses an artist whose name merely contains the one asked for`() {
        assertFalse(matches(song("No One Knows", "Queens of the Stone Age"), "No One Knows", "Queen"))
    }

    /**
     * A different take is a different recording, and the direction it is asked
     * for in doesn't change that.
     */
    @Test
    fun `refuses a different take of the same song`() {
        assertFalse(matches(song("Shape of You (Acoustic)", "Ed Sheeran"), "Shape of You", "Ed Sheeran"))
        assertFalse(matches(song("Shape of You", "Ed Sheeran"), "Shape of You (Acoustic)", "Ed Sheeran"))
        assertFalse(matches(song("Creep (Live)", "Radiohead"), "Creep", "Radiohead"))
        assertFalse(matches(song("Faded", "Alan Walker"), "Faded (Slowed + Reverb)", "Alan Walker"))
        // A stem carries the right title and the right artist and is not the
        // song — this one was one candidate away from playing.
        assertFalse(
            matches(
                song("Apna Bana Le - Arijit Singh Vocals Only", "Arijit Singh, Sachin-Jigar"),
                title = "Apna Bana Le (From \"Bhediya\")",
                artist = "Arijit Singh",
            ),
        )
        assertFalse(matches(song("Kesariya (Instrumental)", "Arijit Singh"), "Kesariya", "Arijit Singh"))
        // Both sides saying the same thing is still a match.
        assertTrue(matches(song("Creep (Live)", "Radiohead"), "Creep [Live]", "Radiohead"))
    }

    /** Version-shaped words that describe the ordinary release, not a new take. */
    @Test
    fun `treats an album or radio version as the plain track`() {
        assertTrue(matches(song("Africa", "Toto"), "Africa (Album Version)", "Toto"))
        assertTrue(matches(song("Clocks", "Coldplay"), "Clocks (Radio Edit)", "Coldplay"))
    }

    /** The signal a title can't give: a loop, a snippet, or a whole album side. */
    @Test
    fun `refuses a candidate whose runtime is nowhere near`() {
        assertFalse(
            matches(
                song("Levitating", "Dua Lipa", duration = "1:00:12"),
                title = "Levitating",
                artist = "Dua Lipa",
                durationSec = 203,
            ),
        )
        // A few seconds of trimmed silence is not a different recording.
        assertTrue(
            matches(
                song("Levitating", "Dua Lipa", duration = "3:25"),
                title = "Levitating",
                artist = "Dua Lipa",
                durationSec = 203,
            ),
        )
    }

    /** With no artist to check against, the title alone has to carry it. */
    @Test
    fun `falls back to title alone when no artist is known`() {
        assertTrue(matches(song("Clair de Lune", "Debussy"), "Clair de Lune", ""))
        assertFalse(matches(song("Reverie", "Debussy"), "Clair de Lune", ""))
    }

    // ---- Choosing between candidates ---------------------------------------

    /**
     * Search backends rank however they like. The right copy is the one whose
     * runtime and credit agree, not the one that came back first.
     */
    @Test
    fun `picks the closest candidate rather than the first acceptable one`() {
        val target = TrackMatcher.Target("Paniyon Sa", "Atif Aslam", durationSec = 247)
        val wrongLength = song("Paniyon Sa", "Atif Aslam", duration = "4:32")
        val right = song("Paniyon Sa", "Atif Aslam, Tulsi Kumar", duration = "4:06")
        assertEquals(right, TrackMatcher.best(listOf(wrongLength, right), target))
    }

    /**
     * JioSaavn currently lists these as the same title and artist even though
     * they are different recordings. The requested release must beat the row
     * whose runtime happens to be closer.
     */
    @Test
    fun `uses the album to separate duplicate JioSaavn recordings`() {
        val target = TrackMatcher.Target(
            "Brown Rang",
            "Yo Yo Honey Singh",
            durationSec = 175,
            album = "International Villager",
        )
        val wanted = song("Brown Rang", "Yo Yo Honey Singh", duration = "2:59")
            .copy(albumName = "International Villager")
        val wrongButCloser = song("Brown Rang", "Yo Yo Honey Singh", duration = "2:54")
            .copy(albumName = "Chaar Ikke")

        assertEquals(wanted, TrackMatcher.best(listOf(wrongButCloser, wanted), target))
    }

    @Test
    fun `detects conflicting releases when the requested album is unknown`() {
        val target = TrackMatcher.Target("Brown Rang", "Yo Yo Honey Singh", durationSec = 175)
        val internationalVillager = song("Brown Rang", "Yo Yo Honey Singh", "2:59")
            .copy(albumName = "International Villager")
        val chaarIkke = song("Brown Rang", "Yo Yo Honey Singh", "2:54")
            .copy(albumName = "Chaar Ikke")

        assertTrue(
            TrackMatcher.hasConflictingAlbums(
                listOf(internationalVillager, chaarIkke),
                target,
            ),
        )
        assertFalse(
            TrackMatcher.hasConflictingAlbums(
                listOf(
                    internationalVillager,
                    internationalVillager.copy(albumName = "International Villager (Deluxe Edition)"),
                ),
                target,
            ),
        )
        assertFalse(
            TrackMatcher.hasConflictingAlbums(
                listOf(internationalVillager, chaarIkke),
                target.copy(album = "International Villager"),
            ),
        )
    }

    @Test
    fun `uses the uniquely fullest credit to resolve a JioSaavn release collision`() {
        val target = TrackMatcher.Target("Ek Dil Ek Jaan", "Shivam Pathak", durationSec = 220)
        val original = song(
            "Ek Dil Ek Jaan",
            "Shivam Pathak, Mujtaba Aziz Naza, Kunal Pandit, Farhan Sabri",
            "3:40",
        ).copy(albumName = "Padmaavat")
        val compilation = song("Ek Dil Ek Jaan", "Shivam Pathak", "3:39")
            .copy(albumName = "Top 20 - Romantic Songs 2018")
        val fromCompilation = song(
            "Ek Dil Ek Jaan (From Padmaavat)",
            "Shivam Pathak, Sanjay Leela Bhansali, A.M. Turaz",
            "3:39",
        ).copy(albumName = "Bollywood Magic Mix")

        assertEquals(
            original,
            TrackMatcher.uniquelyMostCreditedCloseMatch(
                listOf(original, compilation, fromCompilation),
                target,
            ),
        )
    }

    @Test
    fun `retains JioSaavn refusal when conflicting releases tie on credit coverage`() {
        val target = TrackMatcher.Target("Mere Bina", "Pritam, Nikhil D'Souza", durationSec = 290)
        val first = song("Mere Bina", "Pritam, Nikhil D'Souza", "4:49").copy(albumName = "Crook")
        val second = song("Mere Bina", "Pritam, Nikhil D'Souza", "4:51").copy(albumName = "Sad Love Hits")

        assertNull(TrackMatcher.uniquelyMostCreditedCloseMatch(listOf(first, second), target))
    }

    @Test
    fun `target keeps the queued album identity`() {
        val queued = song("Brown Rang", "Yo Yo Honey Singh", "2:59")
            .copy(albumName = "International Villager")
        assertEquals("International Villager", TrackMatcher.targetOf(queued).album)
    }

    @Test
    fun `JioSaavn prioritizes the uncensored duplicate`() {
        val clean = RawSongItem(id = "clean", title = "Starboy", explicitContent = "0")
        val explicit = RawSongItem(id = "explicit", title = "Starboy", explicitContent = "1")
        val anotherClean = RawSongItem(id = "clean-2", title = "Starboy", explicitContent = "0")

        assertEquals(
            listOf("explicit", "clean", "clean-2"),
            prioritizeExplicit(listOf(clean, explicit, anotherClean)).map { it.id },
        )
    }

    @Test
    fun `JioSaavn accepts textual explicit flags defensively`() {
        assertTrue(RawSongItem(explicitContent = "true").isExplicit)
        assertFalse(RawSongItem(explicitContent = "false").isExplicit)
        assertFalse(RawSongItem(explicitContent = "").isExplicit)
    }

    @Test
    fun `JioSaavn is off by default on a fresh install`() {
        assertFalse(SourceConfig(kind = SourceKind.JIOSAAVN).enabled)
        val sources = SourceRegistry.sourcesForInit(emptyList(), forceJioSaavnOff = true)

        assertFalse(sources.single { it.kind == SourceKind.JIOSAAVN }.enabled)
        assertTrue(sources.single { it.kind == SourceKind.YOUTUBE }.enabled)
    }

    @Test
    fun `the opt-in migration disables JioSaavn once for existing installs`() {
        val previouslyEnabled = SourceConfig(kind = SourceKind.JIOSAAVN, enabled = true)

        val migrated = SourceRegistry.sourcesForInit(
            listOf(previouslyEnabled),
            forceJioSaavnOff = true,
        )
        assertFalse(migrated.single { it.kind == SourceKind.JIOSAAVN }.enabled)

        val userEnabledAgain = migrated.map {
            if (it.kind == SourceKind.JIOSAAVN) it.copy(enabled = true) else it
        }
        val nextLaunch = SourceRegistry.sourcesForInit(
            userEnabledAgain,
            forceJioSaavnOff = false,
        )
        assertTrue(nextLaunch.single { it.kind == SourceKind.JIOSAAVN }.enabled)
    }

    @Test
    fun `a YouTube switched off by the user stays off across launches`() {
        val seeded = SourceRegistry.sourcesForInit(emptyList(), forceJioSaavnOff = true)
        val switchedOff = seeded.map {
            if (it.kind == SourceKind.YOUTUBE) it.copy(enabled = false) else it
        }

        val nextLaunch = SourceRegistry.sourcesForInit(switchedOff, forceJioSaavnOff = false)

        assertFalse(nextLaunch.single { it.kind == SourceKind.YOUTUBE }.enabled)
    }

    /**
     * An extension switched off by the listener stays off across launches.
     *
     * An extension's row is a `MODULE` row — the same protocol, the same
     * source implementation — and the retired built-in module used to take
     * every `MODULE` row with it at launch. The row was then rebuilt from the
     * installed package, and a rebuilt row arrives *on*: every extension
     * turned itself back on after every restart.
     */
    @Test
    fun `an extension switched off by the user stays off across launches`() {
        val extension = SourceConfig(
            id = "sflx:apple-music",
            kind = SourceKind.MODULE,
            label = "Apple Music",
            baseUrl = "sflx://apple-music",
            enabled = false,
        )

        val nextLaunch = SourceRegistry.sourcesForInit(
            listOf(extension),
            forceJioSaavnOff = true,
        )

        val kept = nextLaunch.singleOrNull { it.id == extension.id }
        assertNotNull("the extension's row was dropped at launch", kept)
        assertFalse("the extension turned itself back on", kept!!.enabled)
        assertEquals("Apple Music", kept.label)
    }

    /**
     * The retired built-in module index is still retired.
     *
     * The exception above is for extensions, which point at `sflx://`. A row
     * pointing at an ordinary URL is the built-in index this build no longer
     * carries, and it goes.
     */
    @Test
    fun `the retired built-in module index is still dropped`() {
        val retired = SourceConfig(
            id = "module-built-in",
            kind = SourceKind.MODULE,
            baseUrl = "https://example.test/modules.json",
            enabled = true,
        )

        val nextLaunch = SourceRegistry.sourcesForInit(
            listOf(retired),
            forceJioSaavnOff = true,
        )

        assertNull(nextLaunch.firstOrNull { it.id == retired.id })
    }

    /**
     * The playback and download paths ask one question — may YouTube serve
     * this? — because YouTube is reached directly rather than through the
     * source list. An addon left on must not answer it.
     */
    @Test
    fun `youtubeEnabled follows only the YouTube row`() {
        val before = SourceRegistry.configs.value
        try {
            SourceRegistry.configs.value = listOf(
                SourceConfig(kind = SourceKind.YOUTUBE, enabled = true),
                SourceConfig(kind = SourceKind.ADDON, enabled = true),
            )
            assertTrue(SourceRegistry.youtubeEnabled())

            SourceRegistry.configs.value = SourceRegistry.configs.value.map {
                if (it.kind == SourceKind.YOUTUBE) it.copy(enabled = false) else it
            }
            assertFalse(SourceRegistry.youtubeEnabled())
        } finally {
            SourceRegistry.configs.value = before
        }
    }

    @Test
    fun `disabled JioSaavn and addons are excluded from the source list used by downloads`() {
        val disabledJio = SourceConfig(kind = SourceKind.JIOSAAVN, enabled = false)
        val disabledAddon = SourceConfig(
            kind = SourceKind.ADDON,
            baseUrl = "https://disabled.example",
            enabled = false,
        )
        val enabledAddon = SourceConfig(
            kind = SourceKind.ADDON,
            baseUrl = "https://enabled.example",
            enabled = true,
        )
        val youtube = SourceConfig(kind = SourceKind.YOUTUBE)

        val enabled = SourceRegistry.enabledConfigs(
            listOf(disabledJio, disabledAddon, enabledAddon, youtube),
        )

        assertEquals(listOf(enabledAddon.id, youtube.id), enabled.map { it.id })
    }

    @Test
    fun `JioSaavn upgrades a parameterized 96kbps CDN URL without losing its query`() {
        val url = "https://aac.saavncdn.com/871/song_96.mp4?Expires=123&Signature=abc"

        val selected = selectBestSaavnStream(url, supports320 = true)!!

        assertEquals(
            "https://aac.saavncdn.com/871/song_320.mp4?Expires=123&Signature=abc",
            selected.url,
        )
        assertEquals(320, selected.kbps)
    }

    @Test
    fun `JioSaavn never calls an unrecognised unchanged URL 320kbps`() {
        val url = "https://aac.saavncdn.com/871/song.mp4?token=abc"

        val selected = selectBestSaavnStream(url, supports320 = true)!!

        assertEquals(url, selected.url)
        assertNull(selected.kbps)
    }

    @Test
    fun `explicit YouTube track cannot match the censored JioSaavn edition`() {
        val target = TrackMatcher.Target(
            "Starboy",
            "The Weeknd",
            durationSec = 230,
            album = "Starboy",
            isExplicit = true,
        )
        val clean = song("Starboy", "The Weeknd", "3:50")
            .copy(albumName = "Starboy", isExplicit = false)
        val uncensored = clean.copy(videoId = "uncensored", isExplicit = true)

        assertEquals(uncensored, TrackMatcher.best(listOf(clean, uncensored), target))
        assertNull(TrackMatcher.score(clean, target))
    }

    @Test
    fun `unknown YouTube explicit state does not reject the credited JioSaavn track`() {
        val target = TrackMatcher.Target(
            "For A Reason",
            "Karan Aujla, IKKY",
            durationSec = 180,
            isExplicit = null,
        )
        val wanted = song(
            "For A Reason",
            "Karan Aujla, IKKY, Ikwinder Sahota, Milan D'Agostini",
            "3:00",
        ).copy(videoId = "vLSaC03b", albumName = "P-POP CULTURE", isExplicit = true)
        val remix = song("For A Reason", "Aye Manny", "3:00")
            .copy(videoId = "sN24LH3L", albumName = "For A Reason (Remix)", isExplicit = false)

        assertEquals(wanted, TrackMatcher.best(listOf(remix, wanted), target))
        assertEquals(listOf(wanted), TrackMatcher.ranked(listOf(remix, wanted), target))
    }

    @Test
    fun `missing YouTube badge does not reject explicit I Really Do`() {
        val target = TrackMatcher.Target(
            "I Really Do...",
            "Karan Aujla",
            durationSec = 193,
            isExplicit = null,
        )
        val wanted = song(
            "I Really Do...",
            "Karan Aujla, IKKY, Ikwinder Sahota, Jamal Europe",
            "3:13",
        ).copy(videoId = "1vja2Ptl", albumName = "P-POP CULTURE", isExplicit = true)
        val otherSong = song("I Really Do...", "Arjun Viraat, Shefali Alvares", "3:02")
            .copy(videoId = "WeCT149y", albumName = "I Really Do...", isExplicit = false)

        assertEquals(wanted, TrackMatcher.best(listOf(otherSong, wanted), target))
    }

    @Test
    fun `unlabelled music video timing cannot make another artist the Brown Rang match`() {
        val target = TrackMatcher.Target(
            "Brown Rang",
            "Yo Yo Honey Singh",
            durationSec = 211,
            // This is the phone's real failure: YouTube presented the official
            // video as a song row, so the explicit video flag was false.
            isVideo = false,
        )
        val wantedAudio = song("Brown Rang", "Yo Yo Honey Singh", "2:59")
            .copy(videoId = "vj2tW1iy", albumName = "International Villager")
        val wrongExactRuntime = song("Brown Rang", "Lovely, Jais Rikhi, Love Sagar", "3:30")
            .copy(videoId = "UgOpg53G", albumName = "Brown Rang")

        assertEquals(wantedAudio, TrackMatcher.best(listOf(wrongExactRuntime, wantedAudio), target))
        assertEquals(
            listOf(wantedAudio),
            TrackMatcher.ranked(listOf(wrongExactRuntime, wantedAudio), target),
        )
        assertFalse(TrackMatcher.hasConflictingAlbums(listOf(wantedAudio), target))
    }

    @Test
    fun `manual video audio switch accepts the official song despite a long visual intro`() {
        val target = TrackMatcher.Target(
            "Big Dawgs",
            "Hanumankind, Kalmi",
            // A visual short film can be much longer than its song release.
            durationSec = 391,
            isVideo = true,
        )
        val officialAudio = song("Big Dawgs", "Hanumankind, Kalmi", "3:11")
            .copy(videoId = "official-audio")
        val sameTitleCover = song("Big Dawgs", "Unrelated Cover Artist", "6:31")
            .copy(videoId = "cover")

        // The ordinary source matcher is right to refuse a multi-minute gap;
        // the explicit video-to-audio action is allowed to use YTM's official
        // song row after title, version and artist all agree.
        assertNull(TrackMatcher.best(listOf(officialAudio, sameTitleCover), target))
        assertEquals(
            officialAudio,
            TrackMatcher.bestOfficialAudioForVideo(listOf(sameTitleCover, officialAudio), target),
        )
    }

    @Test
    fun `manual video audio switch keeps the explicit edition despite a long visual intro`() {
        val target = TrackMatcher.Target(
            "Big Dawgs",
            "Hanumankind, Kalmi",
            durationSec = 391,
            isExplicit = true,
            isVideo = true,
        )
        val clean = song("Big Dawgs", "Hanumankind, Kalmi", "3:11")
            .copy(videoId = "clean", isExplicit = false)
        val explicit = song("Big Dawgs", "Hanumankind, Kalmi", "3:11")
            .copy(videoId = "explicit", isExplicit = true)

        // Both are beyond the ordinary matcher's runtime limit, so the
        // fallback decides; the clean row listed first must not win.
        assertNull(TrackMatcher.best(listOf(clean, explicit), target))
        assertEquals(explicit, TrackMatcher.bestOfficialAudioForVideo(listOf(clean, explicit), target))
    }

    /**
     * A declared tier is a reason to prefer one copy of a recording over
     * another. It is not a reason to play a different recording — the DJ edit
     * on a compilation carries the right title and the right artist, and only
     * its runtime gives it away.
     */
    @Test
    fun `refuses to let a lossless label outrank the right runtime`() {
        val target = TrackMatcher.Target("Sakhiyaan", "Maninder Buttar", durationSec = 180)
        val djEdit = song("Sakhiyaan", "Maninder Buttar", duration = "3:05")
            .copy(albumName = "Punjabi Dj Holi songs", sourceQuality = "LOSSLESS")
        val albumCut = song("Sakhiyaan", "Maninder Buttar", duration = "3:00")
            .copy(albumName = "Sakhiyaan")
        // Both are acceptable matches on title and artist alone...
        assertTrue(TrackMatcher.matches(djEdit, target.title, target.artist))
        // ...and the runtime is the only thing that separates them.
        assertEquals(albumCut, TrackMatcher.best(listOf(djEdit, albumCut), target))
        // Including when lossless is being asked for and only the wrong cut
        // claims to have it, which is the case that actually shipped broken.
        assertEquals(
            listOf(albumCut),
            SourceResolver.preferred(listOf(djEdit, albumCut), target, wantsLossless = true),
        )
    }

    /** With no runtime to separate them, the declared tier is the tiebreak again. */
    @Test
    fun `prefers the lossless copy when nothing separates the recordings`() {
        val target = TrackMatcher.Target("Sakhiyaan", "Maninder Buttar", durationSec = 180)
        val plain = song("Sakhiyaan", "Maninder Buttar", duration = "3:00")
        val lossless = song("Sakhiyaan", "Maninder Buttar", duration = "3:00")
            .copy(sourceQuality = "LOSSLESS")
        assertEquals(
            listOf(lossless, plain),
            SourceResolver.preferred(listOf(plain, lossless), target, wantsLossless = true),
        )
    }

    /**
     * The Dolby Atmos rung is additive, not a cap: it budgets like Lossless,
     * every source may still answer, and the request it makes is the immersive
     * one — the lossless walk with a spatial answer preferred ahead of it. A
     * track with no spatial master therefore plays its FLAC rather than
     * failing the rung.
     */
    @Test
    fun `the Dolby Atmos rung budgets like lossless and asks every source`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        AppSettings.meteredConnection.value = null
        AppSettings.audioQualityWifi.value = AudioQuality.DOLBY
        try {
            val request = SourceResolver.requestForNow()
            assertEquals(StreamRequest.Atmos, request)
            assertTrue(request.wantsLossless)
            assertTrue(request.wantsAtmos)
            assertTrue(AppSettings.wantsDolbyAtmos)
            SourceKind.entries.forEach { kind -> assertTrue(AudioQuality.DOLBY.permits(kind)) }
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
        }
    }

    /**
     * The two questions stay apart: the stream being played and the file being
     * kept are asked separately, and neither decides the other.
     *
     * This is the bug the request-scoped signal exists to kill. The signal used
     * to be one setting read by everything, so a Lossless *download* was
     * served an Atmos file on any connection whose streaming rung was Dolby —
     * the file was not the one the rung named.
     */
    @Test
    fun `the streaming rung and the download rung are asked separately`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        AppSettings.meteredConnection.value = null
        AppSettings.audioQualityWifi.value = AudioQuality.DOLBY
        try {
            assertFalse(SourceResolver.requestForDownload(DownloadQuality.LOSSLESS).wantsAtmos)
            assertTrue(SourceResolver.requestForDownload(DownloadQuality.DOLBY).wantsAtmos)
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
        }
    }

    /**
     * A phone with no hardware Dolby decoder does not get the spatial mix.
     *
     * E-AC-3 in six channels, decoded in software, costs whole cores for as
     * long as it plays — and that is the one thing in the app that burns CPU
     * while the screen is off and nothing is happening. The rung's own
     * fallback is the lossless walk, so that is what it falls back to.
     */
    @Test
    fun `the Dolby Atmos rung falls back to lossless when the decoder is software only`() {
        DeviceCodecs.forcedHardware = false
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val unsupported = AppSettings.unsupportedDolbyAtmos.value
        AppSettings.meteredConnection.value = null
        AppSettings.audioQualityWifi.value = AudioQuality.DOLBY
        AppSettings.unsupportedDolbyAtmos.value = false
        try {
            val request = SourceResolver.requestForNow()
            assertEquals(StreamRequest.Lossless, request)
            assertFalse(request.wantsAtmos)
            assertTrue(request.wantsLossless)
        } finally {
            DeviceCodecs.forcedHardware = null
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.unsupportedDolbyAtmos.value = unsupported
        }
    }

    @Test
    fun `software Atmos requires the unsupported-device opt-in and a real decoder`() {
        DeviceCodecs.forcedHardware = false
        DeviceCodecs.forced = true
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        val unsupported = AppSettings.unsupportedDolbyAtmos.value
        AppSettings.meteredConnection.value = null
        AppSettings.audioQualityWifi.value = AudioQuality.DOLBY
        AppSettings.unsupportedDolbyAtmos.value = true
        try {
            assertEquals(StreamRequest.Atmos, SourceResolver.requestForNow())
            assertEquals(StreamRequest.Atmos, SourceResolver.requestForDownload(DownloadQuality.DOLBY))

            // The preference cannot invent a decoder on a phone where even
            // the bundled software decoder is unavailable.
            DeviceCodecs.forced = false
            assertEquals(StreamRequest.Lossless, SourceResolver.requestForNow())
            assertEquals(StreamRequest.Lossless, SourceResolver.requestForDownload(DownloadQuality.DOLBY))
        } finally {
            DeviceCodecs.forcedHardware = null
            DeviceCodecs.forced = null
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
            AppSettings.unsupportedDolbyAtmos.value = unsupported
        }
    }

    /**
     * The rung is a statement even with the master switch off — that switch
     * is a standing preference, the rung is what the listener picked for this
     * connection, and a rung labelled Dolby Atmos must not serve stereo while
     * the switch is what decides.
     */
    @Test
    fun `the Dolby Atmos rung is what asks for Atmos`() {
        val wifi = AppSettings.audioQualityWifi.value
        val cellular = AppSettings.audioQualityCellular.value
        val metered = AppSettings.meteredConnection.value
        AppSettings.meteredConnection.value = null
        AppSettings.audioQualityWifi.value = AudioQuality.DOLBY
        try {
            assertTrue(AppSettings.wantsDolbyAtmos)
        } finally {
            AppSettings.audioQualityWifi.value = wifi
            AppSettings.audioQualityCellular.value = cellular
            AppSettings.meteredConnection.value = metered
        }
    }

    /**
     * The case this whole path exists for, and the one it shipped wrong.
     *
     * Tidal publishes the immersive mix as its own row — same recording, same
     * runtime, different id — and files it under `audioQuality: LOW`. Scored
     * on that label the Atmos mix sorts *below* every stereo row, so
     * [SourceResolver.streamBest] opens the lossless stereo row, gets a
     * perfectly good FLAC and returns; the immersive row is never even asked
     * for. No `?atmos=` hint can rescue that — the mix is not a rendition of
     * the row being asked about.
     */
    @Test
    fun `prefers the immersive row over a lossless one when Atmos is wanted`() {
        DeviceCodecs.forced = true
        val wifi = AppSettings.audioQualityWifi.value
        // The rung *is* the request now: there is no separate switch, which is
        // what stops Lossless serving a spatial mix.
        AppSettings.audioQualityWifi.value = AudioQuality.DOLBY
        try {
            val target = TrackMatcher.Target("Gehra Hua", "Shashwat Sachdev", durationSec = 362)
            val stereo = song("Gehra Hua", "Shashwat Sachdev", duration = "6:02")
                .copy(sourceQuality = ModuleSource.LOSSLESS)
            val atmos = song("Gehra Hua", "Shashwat Sachdev", duration = "6:02")
                .copy(sourceQuality = ModuleSource.DOLBY)

            assertEquals(
                listOf(atmos, stereo),
                SourceResolver.preferred(listOf(stereo, atmos), target, wantsLossless = true),
            )
        } finally {
            DeviceCodecs.forced = null
            // Restored, not left at Dolby: the rung is read by everything that
            // asks for a stream, so a test that changes it changes what the
            // next test in this class is testing.
            AppSettings.audioQualityWifi.value = wifi
        }
    }

    /** A rung that does not ask for Atmos is just a row, and lossless decides again. */
    @Test
    fun `ignores the immersive row when the rung does not ask for Atmos`() {
        DeviceCodecs.forced = true
        val wifi = AppSettings.audioQualityWifi.value
        AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
        try {
            val target = TrackMatcher.Target("Gehra Hua", "Shashwat Sachdev", durationSec = 362)
            val stereo = song("Gehra Hua", "Shashwat Sachdev", duration = "6:02")
                .copy(sourceQuality = ModuleSource.LOSSLESS)
            val atmos = song("Gehra Hua", "Shashwat Sachdev", duration = "6:02")
                .copy(sourceQuality = ModuleSource.DOLBY)

            assertEquals(
                listOf(stereo, atmos),
                SourceResolver.preferred(listOf(stereo, atmos), target, wantsLossless = true),
            )
        } finally {
            DeviceCodecs.forced = null
            AppSettings.audioQualityWifi.value = wifi
        }
    }

    // ---- Deciding whether an upgrade is worth the seam -----------------------

    /**
     * Lossless is always worth it — it is what was asked for, and the reason
     * the second look happens at all.
     */
    @Test
    fun `always swaps to lossless`() {
        val wifi = AppSettings.audioQualityWifi.value
        // Pinned, because what is "worth swapping to" depends on what was asked
        // for: on a Dolby rung a FLAC is a downgrade, which is the opposite
        // question to the one this test asks.
        AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
        try {
            val youtube = StreamFormat(codec = "opus", kbps = 160)
            assertTrue(SourceResolver.worthSwapping(StreamFormat(codec = "flac"), youtube))
            // Even against a lossy stream that is nominally the higher bitrate.
            assertTrue(
                SourceResolver.worthSwapping(StreamFormat(codec = "flac"), StreamFormat(codec = "aac", kbps = 320)),
            )
        } finally {
            AppSettings.audioQualityWifi.value = wifi
        }
    }

    /**
     * The Shaayraana case: no catalogue had a lossless copy, one had a 320kbps
     * AAC, and the track played on YouTube's 160kbps Opus because the only
     * question being asked was "is this lossless".
     */
    @Test
    fun `swaps to a lossy stream that is clearly better than what is playing`() {
        val youtube = StreamFormat(codec = "opus", kbps = 160)
        assertTrue(SourceResolver.worthSwapping(StreamFormat(codec = "aac", kbps = 320), youtube))
    }

    /** A margin too narrow to hear does not earn a break in the audio. */
    @Test
    fun `refuses a lossy swap that gains little`() {
        assertFalse(
            SourceResolver.worthSwapping(
                StreamFormat(codec = "mp3", kbps = 192),
                StreamFormat(codec = "aac", kbps = 128),
            ),
        )
        // And never a downgrade, however the codecs compare.
        assertFalse(
            SourceResolver.worthSwapping(
                StreamFormat(codec = "mp3", kbps = 128),
                StreamFormat(codec = "opus", kbps = 160),
            ),
        )
    }

    /**
     * An unstated bitrate on either side is not evidence of an improvement.
     * Swapping on one would be gambling the listener's audio on a guess.
     */
    @Test
    fun `refuses a lossy swap it cannot measure`() {
        val playing = StreamFormat(codec = "opus", kbps = 160)
        assertFalse(SourceResolver.worthSwapping(StreamFormat(codec = "aac"), playing))
        assertFalse(SourceResolver.worthSwapping(StreamFormat(codec = "aac", kbps = 320), null))
        assertFalse(
            SourceResolver.worthSwapping(StreamFormat(codec = "aac", kbps = 320), StreamFormat(codec = "opus")),
        )
    }

    // ---- Ranking two copies of the same recording ---------------------------

    /**
     * The '9:45' case, reduced to the comparison at the heart of it: a module
     * ranked above JioSaavn offered 128kbps and JioSaavn held 320kbps, and the
     * walk has to be able to say which of those it would rather have.
     *
     * Note this is a different question from [SourceResolver.worthSwapping] —
     * that one asks whether a difference earns a break in the audio, this one
     * only asks which is better.
     */
    @Test
    fun `ranks a higher-bitrate lossy stream above a lower one`() {
        assertTrue(
            SourceResolver.isBetter(
                StreamFormat(codec = "mp4", kbps = 320),
                StreamFormat(codec = "mp3", kbps = 128),
            ),
        )
        assertFalse(
            SourceResolver.isBetter(
                StreamFormat(codec = "mp3", kbps = 128),
                StreamFormat(codec = "mp4", kbps = 320),
            ),
        )
    }

    /** Codec decides before bitrate: no lossy rendition outranks a lossless one. */
    @Test
    fun `ranks lossless above any lossy bitrate`() {
        assertTrue(
            SourceResolver.isBetter(
                StreamFormat(codec = "flac"),
                StreamFormat(codec = "mp4", kbps = 320),
            ),
        )
        assertFalse(
            SourceResolver.isBetter(
                StreamFormat(codec = "mp4", kbps = 320),
                StreamFormat(codec = "flac"),
            ),
        )
    }

    /**
     * Immersive outranks bit-exact, and the order of the two tests inside
     * [SourceResolver.isBetter] is the whole of it.
     *
     * An Atmos stream is E-AC-3 and so answers `isLossless == false`. With the
     * lossless test first, a FLAC won there and the Atmos test below it could
     * never run — which meant a track offered as both played as the FLAC
     * whatever the setting said, and an upgrade pass would cut a FLAC in over
     * an Atmos stream already playing.
     */
    @Test
    fun `ranks an immersive mix above a lossless copy`() {
        assertTrue(
            SourceResolver.isBetter(
                StreamFormat(codec = "eac3-joc", sampleRateHz = 48000),
                StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000),
            ),
        )
        assertFalse(
            SourceResolver.isBetter(
                StreamFormat(codec = "flac", bitDepth = 24, sampleRateHz = 96000),
                StreamFormat(codec = "eac3-joc", sampleRateHz = 48000),
            ),
        )
    }

    /**
     * And the same answer mid-playback: a FLAC arriving over a playing Atmos
     * stream is a better copy of a mix the listener did not choose, which is a
     * downgrade dressed as an upgrade — and one that costs a seam in the audio
     * to deliver.
     */
    @Test
    fun `never swaps away from an immersive mix that is already playing`() {
        assertFalse(
            SourceResolver.worthSwapping(
                StreamFormat(codec = "flac", bitDepth = 24),
                StreamFormat(codec = "eac3-joc"),
            ),
        )
        // The reverse still swaps: immersive is what was asked for.
        assertTrue(
            SourceResolver.worthSwapping(
                StreamFormat(codec = "eac3-joc"),
                StreamFormat(codec = "flac", bitDepth = 24),
            ),
        )
    }

    /**
     * Nothing to compare against is beaten by anything — this is what makes the
     * first source's answer the floor rather than a special case.
     */
    @Test
    fun `anything beats no stream at all`() {
        assertTrue(SourceResolver.isBetter(StreamFormat(codec = "mp3", kbps = 128), null))
    }

    /**
     * An equal stream does not displace the one already held. The walk asks
     * sources in rank order, so a tie has to leave the higher-ranked source's
     * copy in place rather than drifting to whoever answered last.
     */
    @Test
    fun `an equal stream does not displace the one already held`() {
        assertFalse(
            SourceResolver.isBetter(
                StreamFormat(codec = "mp4", kbps = 320),
                StreamFormat(codec = "aac", kbps = 320),
            ),
        )
        assertFalse(
            SourceResolver.isBetter(StreamFormat(codec = "flac"), StreamFormat(codec = "alac")),
        )
    }

    /**
     * An unstated bitrate ranks as nothing rather than as a win. A source that
     * declines to describe its stream should not be able to displace one that
     * has stated a good rate — see [StreamFormat] on why null means "not
     * stated" and is never inferred.
     */
    @Test
    fun `an undescribed lossy stream does not outrank a stated one`() {
        assertFalse(
            SourceResolver.isBetter(StreamFormat(codec = "aac"), StreamFormat(codec = "mp4", kbps = 320)),
        )
        assertTrue(
            SourceResolver.isBetter(StreamFormat(codec = "mp4", kbps = 320), StreamFormat(codec = "aac")),
        )
    }

    @Test
    fun `has nothing to offer when no candidate is the recording`() {
        val target = TrackMatcher.Target("Paniyon Sa", "Atif Aslam")
        assertNull(TrackMatcher.best(listOf(song("Paniyon Sa", "Some Cover Band")), target))
        assertNull(TrackMatcher.best(emptyList(), target))
    }

    // ---- What a lossy source has to beat to become a file -------------------

    /**
     * The case the floor exists for: JioSaavn's top rendition is better than
     * anything YouTube's AAC ladder holds, so a download takes it rather than
     * filing a copy worse than the one that would have been streamed.
     */
    @Test
    fun `a 320 from a source is worth keeping over youtube's aac`() {
        assertTrue(SourceResolver.beatsYouTubeAac(StreamFormat(codec = "mp4", kbps = 320)))
    }

    /**
     * Below the top of YouTube's own ladder, a source's copy is trading one
     * lossy file for another and giving up the more reliable fetch to do it —
     * including at 256, where the two are a wash and the tie goes to YouTube.
     */
    @Test
    fun `a thinner rendition loses to youtube's aac`() {
        assertFalse(SourceResolver.beatsYouTubeAac(StreamFormat(codec = "mp3", kbps = 128)))
        assertFalse(SourceResolver.beatsYouTubeAac(StreamFormat(codec = "mp4", kbps = 160)))
        assertFalse(SourceResolver.beatsYouTubeAac(StreamFormat(codec = "aac", kbps = 256)))
    }

    /**
     * A download has to name the file before the first byte lands, so a source
     * that described its rendition as nothing has said nothing worth keeping —
     * unlike playback, which can hand the URL to the decoder and find out.
     */
    @Test
    fun `an unstated rendition is not worth keeping`() {
        assertFalse(SourceResolver.beatsYouTubeAac(StreamFormat()))
        assertFalse(SourceResolver.beatsYouTubeAac(StreamFormat(codec = "mp4")))
    }

    // ---- Which sources are worth asking before a track is played ------------

    /**
     * Read-ahead resolves the track *after* the one playing, so a source that
     * needs ten seconds to answer is usually still answering when the listener
     * arrives — and a wasted module resolve costs a QuickJS engine and several
     * backend searches, where a wasted JioSaavn one costs a round trip. Only
     * JioSaavn earns the speculative ask.
     */
    @Test
    fun `only the quick source is worth resolving ahead of playback`() {
        assertTrue(SourceKind.JIOSAAVN.worthPrefetching)
        assertFalse(SourceKind.MODULE.worthPrefetching)
        assertFalse(SourceKind.CUSTOM_MODULE.worthPrefetching)
    }

    /**
     * YouTube is warmed ahead of time too, but through its own read-ahead,
     * which speaks video ids and needs no cross-source match. Marking it here
     * would send it through the substitution path to find itself.
     */
    @Test
    fun `youtube is not prefetched as a substitute for itself`() {
        assertFalse(SourceKind.YOUTUBE.worthPrefetching)
    }

    /**
     * With YouTube on, only the sources ranked above it may serve a YouTube
     * track: asking YouTube to substitute for itself is a walk with no point,
     * and everything below it (nothing, by rank) would be worse by definition.
     */
    @Test
    fun `the sources tried for a YouTube track are the ones ranked above YouTube`() {
        val addon = FakeSource("Ricky's Addon", 0, StreamFormat("flac"), kind = SourceKind.ADDON)
        val jio = FakeSource("JioSaavn", 0, StreamFormat("mp4", kbps = 320))
        val youtube = FakeSource("YouTube Music", 0, null, kind = SourceKind.YOUTUBE)

        assertEquals(
            listOf<MusicSource>(addon, jio),
            SourceResolver.candidatesForYouTube(listOf(addon, jio, youtube)),
        )
    }

    /**
     * Switched off, YouTube stops being the rung the others are measured
     * against, so every enabled source is a candidate — which is what makes the
     * remaining addons the only answer rather than merely the preferred one.
     */
    @Test
    fun `with YouTube off every enabled source is a candidate`() {
        val addon = FakeSource("Ricky's Addon", 0, StreamFormat("flac"), kind = SourceKind.ADDON)
        val jio = FakeSource("JioSaavn", 0, StreamFormat("mp4", kbps = 320))

        assertEquals(
            listOf<MusicSource>(addon, jio),
            SourceResolver.candidatesForYouTube(listOf(addon, jio)),
        )
        assertTrue(SourceResolver.candidatesForYouTube(emptyList()).isEmpty())
    }

    // ---- Racing the sources -------------------------------------------------

    /**
     * A source that answers after [answerAfterMs] with a stream of [format], or
     * with nothing at all when [format] is null.
     *
     * [asked] records that it was reached, which is how the tests below tell a
     * source that was beaten from one that was never asked — the distinction
     * the whole '9:45' investigation turned on.
     */
    private class FakeSource(
        override val displayName: String,
        private val answerAfterMs: Long,
        private val format: StreamFormat?,
        override val kind: SourceKind = SourceKind.JIOSAAVN,
        private val candidates: List<Song>? = null,
    ) : MusicSource {
        override val configId = displayName
        var asked = false
            private set
        var cancelled = false
            private set

        override suspend fun health() = SourceHealth.Ok()

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            asked = true
            try {
                delay(answerAfterMs)
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
            if (format == null) return emptyList()
            return candidates ?: listOf(
                Song(
                    videoId = "$displayName-1",
                    title = RACE_TITLE,
                    artist = RACE_ARTIST,
                    thumbnailUrl = null,
                    durationText = "2:00",
                ),
            )
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? =
            format?.let { SourceStream(url = "https://$displayName/$trackId", format = it) }
    }

    private fun raceTarget() = TrackMatcher.Target(RACE_TITLE, RACE_ARTIST, durationSec = 120)

    /**
     * runTest with the resolver's clock on the test's own virtual time (from a
     * positive start, whatever the JVM's uptime), so its deadlines advance with
     * the test's delays. The previous clock is put back after.
     */
    private fun runOnTestClock(block: suspend kotlinx.coroutines.test.TestScope.() -> Unit) =
        kotlinx.coroutines.test.runTest {
            val previous = com.music.bitchord.data.MonotonicClock.nowMs
            com.music.bitchord.data.MonotonicClock.nowMs = { 1_000_000L + testScheduler.currentTime }
            try {
                block()
            } finally {
                com.music.bitchord.data.MonotonicClock.nowMs = previous
            }
        }

    /** One source holding [rows] matching rows, each answering its own format. */
    private class RowsSource(private val formats: List<StreamFormat>) : MusicSource {
        override val displayName = "Rows"
        override val configId = "rows"
        override val kind = SourceKind.MODULE
        val opened = mutableListOf<String>()

        override suspend fun health() = SourceHealth.Ok()

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> = formats.indices.map { index ->
            Song(videoId = "row$index", title = RACE_TITLE, artist = RACE_ARTIST, thumbnailUrl = null, durationText = "2:00")
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            opened += trackId
            val index = trackId.removePrefix("row").toInt()
            return SourceStream(url = "https://rows/$trackId", format = formats[index])
        }
    }

    @Test
    fun `a capped request tries the next row of a source when the first answers over the cap`() = runBlocking {
        // The first eligible row answers 256 kbps for a 128 kbps request; the
        // second answers 96. The walk inside the source must reach the second.
        val source = RowsSource(listOf(StreamFormat("mp4", kbps = 256), StreamFormat("mp4", kbps = 96)))
        val capped = StreamRequest.Capped(128)

        val (_, stream) = SourceResolver.bestAcross(
            listOf(source),
            raceTarget(),
            capped,
            accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
        )!!

        assertEquals(96, stream.format.kbps)
        assertEquals(listOf("row0", "row1"), source.opened)
    }

    /**
     * One source answering its queries in turn: the n-th search finds one row
     * at [rates]' n-th rate (the last repeats), and a null rate is a row that
     * opens no stream.
     */
    private class QueriesSource(private val rates: List<Int?>) : MusicSource {
        constructor(first: Int, later: Int) : this(listOf(first, later))
        override val displayName = "Queries"
        override val configId = "queries"
        override val kind = SourceKind.MODULE
        var searches = 0

        override suspend fun health() = SourceHealth.Ok()

        override suspend fun search(
            query: String,
            limit: Int,
            waitForAll: Boolean,
            request: StreamRequest?,
            target: TrackMatcher.Target?,
        ): List<Song> {
            val kbps = rates[minOf(searches++, rates.lastIndex)]
            return listOf(Song(videoId = "k${kbps ?: "none"}", title = RACE_TITLE, artist = RACE_ARTIST, thumbnailUrl = null, durationText = "2:00"))
        }

        override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
            val kbps = trackId.removePrefix("k").toIntOrNull() ?: return null
            // A rate of 0 is a stream open that never finishes.
            if (kbps == 0) kotlinx.coroutines.awaitCancellation()
            return SourceStream(url = "https://rows/$trackId", format = StreamFormat("mp4", kbps = kbps))
        }
    }

    @Test
    fun `a capped request goes on past a query whose rows open no stream`() = runBlocking {
        val source = QueriesSource(listOf(null, 96))
        val capped = StreamRequest.Capped(128)

        val (_, stream) = SourceResolver.bestAcross(
            listOf(source),
            raceTarget(),
            capped,
            accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
        )!!

        assertEquals(96, stream.format.kbps)
    }

    @Test
    fun `a capped request keeps the lightest over-cap answer across queries`() = runBlocking {
        val source = QueriesSource(listOf(320, 256))
        val capped = StreamRequest.Capped(128)

        val (_, stream) = SourceResolver.bestAcross(
            listOf(source),
            raceTarget(),
            capped,
            accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
            settleForRefused = true,
        )!!

        assertEquals(256, stream.format.kbps)
    }

    @Test
    fun `a capped request tries the source's other queries when the first answers over the cap`() = runBlocking {
        val source = QueriesSource(first = 256, later = 96)
        val capped = StreamRequest.Capped(128)

        val (_, stream) = SourceResolver.bestAcross(
            listOf(source),
            raceTarget(),
            capped,
            accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
        )!!

        assertEquals(96, stream.format.kbps)
        assertTrue(source.searches >= 2)
    }

    @Test
    fun `a capped request keeps an over-cap answer when no query or source fits`() = runBlocking {
        val source = QueriesSource(first = 256, later = 320)
        val capped = StreamRequest.Capped(128)

        val (_, stream) = SourceResolver.bestAcross(
            listOf(source),
            raceTarget(),
            capped,
            accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
            settleForRefused = true,
        )!!

        assertEquals(256, stream.format.kbps)
    }

    @Test
    fun `an answer accept refuses is not returned unless the caller settles for one`() = runBlocking {
        // An upgrade's accept rule refuses a downgrade: nothing, not the downgrade.
        val source = QueriesSource(listOf(128, 96))
        assertNull(
            SourceResolver.bestAcross(listOf(source), raceTarget(), StreamRequest.Best, accept = { _, _ -> false }),
        )
    }

    @Test
    fun `a held over-cap answer is returned when another source's stream never opens`() =
        runOnTestClock {
            val quick = QueriesSource(listOf(256))
            val stuck = object : MusicSource by QueriesSource(listOf(0)) {
                override val configId = "stuck"
            }
            val capped = StreamRequest.Capped(128)

            val (_, stream) = SourceResolver.bestAcross(
                listOf(quick, stuck),
                raceTarget(),
                capped,
                accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
                settleForRefused = true,
            )!!

            assertEquals(256, stream.format.kbps)
        }

    @Test
    fun `a source's own walk returns its held over-cap answer when a later query's stream never opens`() =
        runOnTestClock {
            val source = QueriesSource(listOf(256, 0))
            val capped = StreamRequest.Capped(128)

            val (_, stream) = SourceResolver.bestAcross(
                listOf(source),
                raceTarget(),
                capped,
                accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
                settleForRefused = true,
            )!!

            assertEquals(256, stream.format.kbps)
        }

    @Test
    fun `a held over-cap row is returned when a later row's stream never opens`() =
        runOnTestClock {
            // One query, two matching rows: 256 kbps, then an open that never finishes.
            val source = object : MusicSource {
                override val displayName = "Stalling rows"
                override val configId = "stalling-rows"
                override val kind = SourceKind.MODULE
                override suspend fun health() = SourceHealth.Ok()
                override suspend fun search(
                    query: String,
                    limit: Int,
                    waitForAll: Boolean,
                    request: StreamRequest?,
                    target: TrackMatcher.Target?,
                ): List<Song> = listOf("row0", "row1").map {
                    Song(videoId = it, title = RACE_TITLE, artist = RACE_ARTIST, thumbnailUrl = null, durationText = "2:00")
                }
                override suspend fun stream(trackId: String, request: StreamRequest): SourceStream {
                    if (trackId == "row1") kotlinx.coroutines.awaitCancellation()
                    return SourceStream(url = "https://rows/$trackId", format = StreamFormat("mp4", kbps = 256))
                }
            }
            val capped = StreamRequest.Capped(128)

            val (_, stream) = SourceResolver.bestAcross(
                listOf(source),
                raceTarget(),
                capped,
                settleForRefused = true,
                accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
            )!!

            assertEquals(256, stream.format.kbps)
        }

    /**
     * The waits at each level of a capped substitution (a query's rows, a
     * source's queries, the sources) share one deadline, so a held over-cap
     * answer found late still comes back inside the callers' 20 s timeout.
     */
    @Test
    fun `a held over-cap answer found late still beats the callers' 20 second timeout`() =
        runOnTestClock {
            val slow = object : MusicSource {
                override val displayName = "Slow"
                override val configId = "slow"
                override val kind = SourceKind.MODULE
                var searches = 0
                override suspend fun health() = SourceHealth.Ok()
                override suspend fun search(
                    query: String,
                    limit: Int,
                    waitForAll: Boolean,
                    request: StreamRequest?,
                    target: TrackMatcher.Target?,
                ): List<Song> {
                    // The second query never answers.
                    if (searches++ > 0) kotlinx.coroutines.awaitCancellation()
                    return listOf("row0", "row1").map {
                        Song(videoId = it, title = RACE_TITLE, artist = RACE_ARTIST, thumbnailUrl = null, durationText = "2:00")
                    }
                }
                override suspend fun stream(trackId: String, request: StreamRequest): SourceStream {
                    // The first row answers over the cap after 6 s; the second never does.
                    if (trackId == "row1") kotlinx.coroutines.awaitCancellation()
                    kotlinx.coroutines.delay(6_000)
                    return SourceStream(url = "https://rows/$trackId", format = StreamFormat("mp4", kbps = 256))
                }
            }
            val stuck = object : MusicSource by QueriesSource(listOf(0)) {
                override val configId = "stuck"
            }
            val capped = StreamRequest.Capped(128)

            val found = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                SourceResolver.bestAcross(
                    listOf(slow, stuck),
                    raceTarget(),
                    capped,
                    settleForRefused = true,
                    settleWithinMs = 15_000,
                    accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
                )
            }

            assertEquals(256, found?.second?.format?.kbps)
        }

    /**
     * A hold that lands after [SourceResolver.bestAcross] has read its bound
     * but before its wait starts (another source's coroutine, on another
     * thread) still bounds the wait, so the held answer comes back in time.
     */
    @Test
    fun `a hold landing between the bound read and the wait still bounds it`() =
        runOnTestClock {
            val stuck = QueriesSource(listOf(0))
            val held = SourceStream(url = "https://rows/held", format = StreamFormat("mp4", kbps = 256))
            var landed = false
            SourceResolver.waitRegisteringHook = { offer ->
                if (!landed) {
                    landed = true
                    offer(stuck, held)
                }
            }
            try {
                val capped = StreamRequest.Capped(128)
                val found = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                    SourceResolver.bestAcross(
                        listOf(stuck),
                        raceTarget(),
                        capped,
                        settleForRefused = true,
                        settleWithinMs = 15_000,
                        accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
                    )
                }
                assertEquals(256, found?.second?.format?.kbps)
            } finally {
                SourceResolver.waitRegisteringHook = null
            }
        }

    /**
     * With no settle limit (the default, as resolve's fallback uses), a held
     * over-cap answer still gives the other sources their few seconds: an
     * in-cap answer that arrives in them wins. The default was once added to
     * the clock, wrapped negative, and ended the walk at once.
     */
    @Test
    fun `with no settle limit an in-cap answer arriving after an over-cap one still wins`() =
        runOnTestClock {
            val quickOverCap = QueriesSource(listOf(256))
            val laterInCap = object : MusicSource by QueriesSource(listOf(96)) {
                override val configId = "later"
                override suspend fun stream(trackId: String, request: StreamRequest): SourceStream {
                    kotlinx.coroutines.delay(2_000)
                    return SourceStream(url = "https://rows/$trackId", format = StreamFormat("mp4", kbps = 96))
                }
            }
            val stalled = object : MusicSource by QueriesSource(listOf(0)) {
                override val configId = "stalled"
            }
            val capped = StreamRequest.Capped(128)

            val found = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                SourceResolver.bestAcross(
                    listOf(quickOverCap, laterInCap, stalled),
                    raceTarget(),
                    capped,
                    settleForRefused = true,
                    accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
                )
            }

            assertEquals(96, found?.second?.format?.kbps)
        }

    /**
     * With no settle limit and nothing under the cap, the held over-cap answer
     * comes back after the shared wait, not after the stalled source: the old
     * sum with the default wrapped and could wait practically for ever.
     */
    @Test
    fun `with no settle limit and no in-cap answer the held answer beats a stalled source`() =
        runOnTestClock {
            val quickOverCap = QueriesSource(listOf(256))
            val stalled = object : MusicSource by QueriesSource(listOf(0)) {
                override val configId = "stalled"
            }
            val capped = StreamRequest.Capped(128)

            val found = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                SourceResolver.bestAcross(
                    listOf(quickOverCap, stalled),
                    raceTarget(),
                    capped,
                    settleForRefused = true,
                    accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
                )
            }

            assertEquals(256, found?.second?.format?.kbps)
            assertTrue("returned at the shared wait, well inside the timeout", testScheduler.currentTime < 10_000)
        }

    @Test
    fun `an uncapped walk still ends at matched rows that open nothing`() = runBlocking {
        // An uncapped request keeps the old rule: no second query after a miss,
        // so a slow later query can't cost the caller the other sources' answers.
        val source = QueriesSource(listOf(null, 320))
        assertNull(SourceResolver.bestAcross(listOf(source), raceTarget(), StreamRequest.Best))
        assertEquals(1, source.searches)
    }

    @Test
    fun `an in-cap answer that finished by the deadline beats the held over-cap one`() = runOnTestClock {
        val quickOverCap = QueriesSource(listOf(256))
        // Finishes 4.9 s in, inside the 5 s shared wait the over-cap answer starts.
        val justInTime = object : MusicSource by QueriesSource(listOf(96)) {
            override val configId = "just-in-time"
            override suspend fun stream(trackId: String, request: StreamRequest): SourceStream {
                kotlinx.coroutines.delay(4_900)
                return SourceStream(url = "https://rows/$trackId", format = StreamFormat("mp4", kbps = 96))
            }
        }
        val stalled = object : MusicSource by QueriesSource(listOf(0)) {
            override val configId = "stalled"
        }
        val capped = StreamRequest.Capped(128)

        val found = kotlinx.coroutines.withTimeoutOrNull(20_000) {
            SourceResolver.bestAcross(
                listOf(quickOverCap, justInTime, stalled),
                raceTarget(),
                capped,
                settleForRefused = true,
                accept = { _, answer -> SourceResolver.withinCeiling(answer, capped) },
            )
        }

        assertEquals(96, found?.second?.format?.kbps)
    }

    @Test
    fun `a capped request settles for the lightest over-cap row only when no row fits`() = runBlocking {
        val source = RowsSource(listOf(StreamFormat("mp4", kbps = 320), StreamFormat("mp4", kbps = 256)))
        val capped = StreamRequest.Capped(128)

        val (_, stream) = SourceResolver.bestAcross(listOf(source), raceTarget(), capped)!!

        assertEquals(256, stream.format.kbps)
    }

    @Test
    fun `JioSaavn substitution refuses conflicting albums without a target album`() = runBlocking {
        val source = FakeSource(
            displayName = "JioSaavn",
            answerAfterMs = 0,
            format = StreamFormat("mp4", kbps = 320),
            candidates = listOf(
                song("Brown Rang", "Yo Yo Honey Singh", "2:59")
                    .copy(videoId = "international-villager", albumName = "International Villager"),
                song("Brown Rang", "Yo Yo Honey Singh", "2:54")
                    .copy(videoId = "chaar-ikke", albumName = "Chaar Ikke"),
            ),
        )
        val target = TrackMatcher.Target("Brown Rang", "Yo Yo Honey Singh", durationSec = 175)

        assertNull(SourceResolver.bestAcross(listOf(source), target, StreamRequest.Best))
    }

    @Test
    fun `a lossy request refuses a source that answers with lossless or Atmos`() = runBlocking {
        // Qobuz publishes only FLAC tiers. Medium must make that source
        // decline, not fetch its largest file because it outranks the others.
        val qobuz = FakeSource("Qobuz", 0, StreamFormat("flac", bitDepth = 24), kind = SourceKind.MODULE)
        assertNull(SourceResolver.bestAcross(listOf(qobuz), raceTarget(), StreamRequest.Best))

        val atmos = FakeSource("Tidal", 0, StreamFormat("eac3-joc"), kind = SourceKind.MODULE)
        assertNull(SourceResolver.bestAcross(listOf(atmos), raceTarget(), StreamRequest.Best))
    }

    /**
     * The '9:45' case itself, as a race rather than a queue.
     *
     * JioSaavn answered in ~0.4s and the module in ~13.5s. Walked in rank order
     * the module's slowness was JioSaavn's too, so the whole lookup lost the
     * race against YouTube and the listener got 160kbps Opus. Raced, the quick
     * answer is the one that starts the track — and the slow source is left to
     * [SourceResolver.upgradeFor], which judges it against what is playing.
     */
    @Test
    fun `takes the quick answer rather than waiting for a slow better one`() = runBlocking {
        val slow = FakeSource("Ricky's Addon", answerAfterMs = 2_000, format = StreamFormat("flac"))
        val quick = FakeSource("JioSaavn", answerAfterMs = 5, format = StreamFormat("mp4", kbps = 320))
        val elapsed = measureTimeMillis {
            val (source, stream) = SourceResolver.bestAcross(
                listOf(slow, quick), raceTarget(), StreamRequest.Lossless,
            )!!
            assertEquals("JioSaavn", source.displayName)
            assertEquals(320, stream.format.kbps)
        }
        // Nowhere near the slow source's two seconds.
        assertTrue("took ${elapsed}ms, so it waited for the slow source", elapsed < 1_000)
        // Asked, though — being beaten is not the same as being skipped, and
        // skipping is the bug this replaced.
        assertTrue(slow.asked)
    }

    /**
     * A slow source is cancelled once an answer is in hand rather than left
     * running: nothing is waiting on it, and the second look re-asks it
     * properly. Left running it would spend a listener's radio for nothing.
     */
    @Test
    fun `abandons the sources still running once it has an answer`() = runBlocking {
        val slow = FakeSource("Ricky's Addon", answerAfterMs = 2_000, format = StreamFormat("flac"))
        val quick = FakeSource("JioSaavn", answerAfterMs = 5, format = StreamFormat("mp4", kbps = 320))
        SourceResolver.bestAcross(listOf(slow, quick), raceTarget(), StreamRequest.Lossless)
        assertTrue("the slow source was left running", slow.cancelled)
    }

    /**
     * Answers that arrive together are still ranked. Racing gives up ordering
     * between a fast source and a slow one; it does not give up ordering
     * between two that answered at the same moment.
     */
    @Test
    fun `prefers the better of two answers that arrive together`() = runBlocking {
        // Same-tick answers, not two 5ms timers. "Arrive together" is the
        // event loop resolving both before the select observes either; two
        // independent 5ms timers race that fold under load — the first fires,
        // the select resumes, and the second lands a tick later and outside
        // the fold, which turned this test into a coin flip on a busy host.
        // delay(0) completes both in one dispatch batch, so the fold always
        // sees both and the assertion measures the ranking, not the scheduler.
        val worse = FakeSource("Ricky's Addon", answerAfterMs = 0, format = StreamFormat("mp3", kbps = 128))
        val better = FakeSource("JioSaavn", answerAfterMs = 0, format = StreamFormat("mp4", kbps = 320))
        val (source, stream) = SourceResolver.bestAcross(
            listOf(worse, better), raceTarget(), StreamRequest.Lossless,
        )!!
        assertEquals("JioSaavn", source.displayName)
        assertEquals(320, stream.format.kbps)
    }

    /**
     * A source that simply doesn't have the track must not end the race. This
     * is the difference between "nobody has it" and "the first one to answer
     * didn't have it", and returning null on the latter is how a catalogue that
     * held the track went unheard.
     */
    @Test
    fun `keeps waiting when the first source to answer has nothing`() = runBlocking {
        val empty = FakeSource("Ricky's Addon", answerAfterMs = 5, format = null)
        val holder = FakeSource("JioSaavn", answerAfterMs = 200, format = StreamFormat("mp4", kbps = 320))
        val (source, _) = SourceResolver.bestAcross(
            listOf(empty, holder), raceTarget(), StreamRequest.Lossless,
        )!!
        assertEquals("JioSaavn", source.displayName)
    }

    /** Nobody has it: the race ends when the last source has said so. */
    @Test
    fun `has nothing when no source holds the track`() = runBlocking {
        val a = FakeSource("Ricky's Addon", answerAfterMs = 5, format = null)
        val b = FakeSource("JioSaavn", answerAfterMs = 10, format = null)
        assertNull(SourceResolver.bestAcross(listOf(a, b), raceTarget(), StreamRequest.Lossless))
    }

    /**
     * The background upgrade is deliberately patient. Its source searches have
     * already been given their full budget, so it must not cancel a slower FLAC
     * merely because JioSaavn's valid 320kbps answer arrived first.
     */
    @Test
    fun `patient upgrade chooses the better later answer`() = runBlocking {
        val wifi = AppSettings.audioQualityWifi.value
        AppSettings.audioQualityWifi.value = AudioQuality.LOSSLESS
        try {
        val playing = StreamFormat(codec = "opus", kbps = 141)
        val slowLossless = FakeSource("Ricky's Addon", answerAfterMs = 200, format = StreamFormat("flac"))
        val quickLossy = FakeSource("JioSaavn", answerAfterMs = 5, format = StreamFormat("mp4", kbps = 320))
        val (source, stream) = SourceResolver.bestAcross(
            listOf(slowLossless, quickLossy),
            raceTarget(),
            StreamRequest.Lossless,
            waitForAll = true,
            strictLength = true,
        ) { _, candidate -> SourceResolver.worthSwapping(candidate.format, playing) }!!
        assertEquals("Ricky's Addon", source.displayName)
        assertEquals("flac", stream.format.codec)
        assertFalse("the patient lookup cancelled the later source", slowLossless.cancelled)
        } finally {
            AppSettings.audioQualityWifi.value = wifi
        }
    }

    @Test
    fun `strict length reaches a stream when the catalogue omits the runtime`() = runBlocking {
        // Amazon's live showSearch response names the exact Barry Bonds track
        // but reports duration_ms=0. Rejecting that as a length mismatch meant
        // the resolver never called getTrackStreamUrl at all.
        val amazon = FakeSource(
            displayName = "Amazon",
            answerAfterMs = 0,
            format = StreamFormat("flac"),
            kind = SourceKind.MODULE,
            candidates = listOf(
                song("Barry Bonds [feat. Lil Wayne]", "Kanye West feat. Lil Wayne", null)
                    .copy(videoId = "B073T6VWYT"),
            ),
        )
        val target = TrackMatcher.Target(
            "Barry Bonds (feat. Lil Wayne)",
            "Kanye West",
            durationSec = 205,
        )

        val stream = SourceResolver.bestAcross(
            listOf(amazon), target, StreamRequest.Lossless, strictLength = true,
        )

        assertNotNull("an unknown duration is not a stated mismatch", stream)
        assertEquals("https://Amazon/B073T6VWYT", stream?.second?.url)
    }

    @Test
    fun `strict length still refuses a stated mismatch`() = runBlocking {
        val source = FakeSource(
            displayName = "Amazon",
            answerAfterMs = 0,
            format = StreamFormat("flac"),
            kind = SourceKind.MODULE,
            candidates = listOf(song(RACE_TITLE, RACE_ARTIST, "2:10")),
        )

        assertNull(
            SourceResolver.bestAcross(
                listOf(source), raceTarget(), StreamRequest.Lossless, strictLength = true,
            ),
        )
    }

    /**
     * The patient path is not allowed to be infinitely patient. A queued track
     * can be minutes away, not hours, and a source whose stream is a conversion
     * job can outlast the track in front of it. The budget keeps the best
     * answer that arrived in time and drops the rest.
     */
    @Test
    fun `a patient search stops at its budget and keeps what arrived`() = runBlocking {
        val quickLossy = FakeSource("JioSaavn", answerAfterMs = 0, format = StreamFormat("mp4", kbps = 320))
        val slowLossless = FakeSource("Ricky's Addon", answerAfterMs = 2_000, format = StreamFormat("flac"))
        val (source, stream) = SourceResolver.bestAcross(
            listOf(quickLossy, slowLossless),
            raceTarget(),
            StreamRequest.Lossless,
            waitForAll = true,
            waitMs = 300,
        )!!
        assertEquals("JioSaavn", source.displayName)
        assertEquals(320, stream.format.kbps)
        assertTrue("the budget left the slow source running", slowLossless.cancelled)
    }

    /** Nothing answered inside the budget: that is a miss for now, not a hang. */
    @Test
    fun `a patient search with no answer in budget reports nothing`() = runBlocking {
        val a = FakeSource("Ricky's Addon", answerAfterMs = 2_000, format = StreamFormat("flac"))
        val b = FakeSource("JioSaavn", answerAfterMs = 2_000, format = StreamFormat("mp4", kbps = 320))
        assertNull(
            SourceResolver.bestAcross(
                listOf(a, b),
                raceTarget(),
                StreamRequest.Lossless,
                waitForAll = true,
                waitMs = 150,
            ),
        )
        assertTrue("the budget left a source running", a.cancelled && b.cancelled)
    }

    @Test
    fun `upgrade refuses same title and runtime from a different artist`() = runBlocking {
        val wrongMexico = FakeSource(
            displayName = "Ricky's Addon",
            answerAfterMs = 0,
            format = StreamFormat("flac"),
            candidates = listOf(song("Mexico", "CAKE", "3:26")),
        )
        val target = TrackMatcher.Target("Mexico", "Karan Aujla", durationSec = 207)

        assertNull(
            SourceResolver.bestAcross(
                listOf(wrongMexico),
                target,
                StreamRequest.Lossless,
                waitForAll = true,
                strictLength = true,
                requireSharedArtist = true,
            ),
        )
    }

    /**
     * A refused answer is not an answer. When the only quick source is one whose
     * stream fails the predicate, the race has to keep running rather than
     * report that nothing was found.
     */
    @Test
    fun `keeps waiting when the quick answer is refused`() = runBlocking {
        val playing = StreamFormat(codec = "opus", kbps = 141)
        val quickRefused = FakeSource("Ricky's Addon", answerAfterMs = 5, format = StreamFormat("mp3", kbps = 128))
        val slowTaken = FakeSource("JioSaavn", answerAfterMs = 200, format = StreamFormat("mp4", kbps = 320))
        val (source, _) = SourceResolver.bestAcross(
            listOf(quickRefused, slowTaken),
            raceTarget(),
            StreamRequest.Lossless,
        ) { _, candidate -> SourceResolver.worthSwapping(candidate.format, playing) }!!
        assertEquals("JioSaavn", source.displayName)
    }

    // ---- Asking ------------------------------------------------------------

    /**
     * What a source is asked for. The raw title is never one of the queries:
     * a catalogue that lists "Paniyon Sa" has never stored the film name
     * YouTube prints alongside it, and scoring against words it doesn't hold
     * is how a source that had the track answered as if it didn't.
     */
    @Test
    fun `asks for the title a catalogue would file the track under`() {
        val queries = TrackMatcher.queries(
            TrackMatcher.Target("Paniyon Sa (From \"Satyameva Jayate\") | Official Video", "Atif Aslam, Tulsi Kumar"),
        )
        assertEquals(listOf("paniyon sa atif aslam", "paniyon sa"), queries)
    }

    /** A version marker is part of what to search for, not packaging to drop. */
    @Test
    fun `keeps the version marker in the query`() {
        assertEquals(
            "shape of you acoustic",
            TrackMatcher.queries(TrackMatcher.Target("Shape of You (Acoustic)", "")).single(),
        )
    }

    @Test
    fun `has nothing to ask for without a title`() {
        assertTrue(TrackMatcher.queries(TrackMatcher.Target("", "Atif Aslam")).isEmpty())
    }

    /** A mixed-script upload is filed under its transliteration, not its original script. */
    @Test
    fun `asks for the romaji filing of a mixed-script title`() {
        assertEquals(
            listOf("dai zero kan 10-feet", "dai zero kan"),
            TrackMatcher.queries(TrackMatcher.Target("第ゼロ感 - Dai Zero Kan", "10-FEET")),
        )
    }

    /** A pure CJK title is kept rather than emptied into asking for nothing. */
    @Test
    fun `keeps a pure CJK title instead of asking for nothing`() {
        assertEquals(
            listOf("残響散歌 aimer", "残響散歌"),
            TrackMatcher.queries(TrackMatcher.Target("残響散歌", "Aimer")),
        )
    }

    @Test
    fun `matches the romaji catalogue row for a mixed-script request`() {
        assertTrue(
            matches(
                song("Dai Zero Kan", "10-FEET", "4:48"),
                title = "第ゼロ感 - Dai Zero Kan",
                artist = "10-FEET",
                durationSec = 288,
            ),
        )
    }

    @Test
    fun `rejects the cover take of a CJK recording`() {
        assertFalse(
            matches(
                song("第ゼロ感 (Cover)", "Raise A Suilen", "4:49"),
                title = "第ゼロ感",
                artist = "10-FEET",
                durationSec = 288,
            ),
        )
        assertFalse(
            matches(
                song("残響散歌 (カバー)", "Aimer", "4:49"),
                title = "残響散歌",
                artist = "Aimer",
                durationSec = 288,
            ),
        )
    }

    /** The take marker may live on the release: title "KALYANI" + album "KALYANI (Remix)". */
    @Test
    fun `accepts the remix single whose marker lives on the album`() {
        assertTrue(
            matches(
                song("KALYANI", "ARJN, KDS, FIFTY4, Shreya Ghoshal", "4:29", album = "KALYANI (Remix)"),
                title = "KALYANI (Remix)",
                artist = "ARJN, KDS, FIFTY4 & Shreya Ghoshal",
                durationSec = 270,
            ),
        )
    }

    @Test
    fun `still rejects the original recording for a remix request`() {
        // Same artists, same length, but neither row nor release names a take.
        assertFalse(
            matches(
                song("KALYANI", "ARJN, KDS, FIFTY4, Shreya Ghoshal", "4:30", album = "KALYANI"),
                title = "KALYANI (Remix)",
                artist = "ARJN, KDS, FIFTY4 & Shreya Ghoshal",
                durationSec = 270,
            ),
        )
    }

    @Test
    fun `a plain request ignores the album when the row needs no marker`() {
        // One-directional rescue: the album only ever completes a wanted
        // marker, so a plain request keeps today's strict behavior here and
        // stays accepted rather than gaining a veto it never had.
        assertTrue(
            matches(
                song("KALYANI", "ARJN, KDS, FIFTY4, Shreya Ghoshal", "4:29", album = "KALYANI (Remix)"),
                title = "KALYANI",
                artist = "ARJN, KDS, FIFTY4 & Shreya Ghoshal",
                durationSec = 269,
            ),
        )
    }

    /** Same title, same length — only the album says this one has no vocals. */
    @Test
    fun `rejects the instrumental twin for a vocal request`() {
        assertFalse(
            matches(
                song(
                    "Am I Dreaming", "Metro Boomin", "4:16",
                    album = "METRO BOOMIN PRESENTS SPIDER-MAN: ACROSS THE SPIDER-VERSE " +
                        "(SOUNDTRACK FROM AND INSPIRED BY THE MOTION PICTURE " +
                        "(METROVERSE INSTRUMENTAL EDITION))",
                ),
                title = "Am I Dreaming",
                artist = "Metro Boomin, A\$AP Rocky & Roisee",
                durationSec = 257,
            ),
        )
    }

    @Test
    fun `accepts the instrumental twin for an instrumental request`() {
        assertTrue(
            matches(
                song(
                    "Am I Dreaming", "Metro Boomin", "4:16",
                    album = "METRO BOOMIN PRESENTS SPIDER-MAN: ACROSS THE SPIDER-VERSE " +
                        "(SOUNDTRACK FROM AND INSPIRED BY THE MOTION PICTURE " +
                        "(METROVERSE INSTRUMENTAL EDITION))",
                ),
                title = "Am I Dreaming (Instrumental)",
                artist = "Metro Boomin",
                durationSec = 257,
            ),
        )
    }

    @Test
    fun `still matches the vocal original from the same soundtrack`() {
        assertTrue(
            matches(
                song(
                    "Am I Dreaming", "Metro Boomin, A\$AP Rocky, Roisee", "4:16",
                    album = "METRO BOOMIN PRESENTS SPIDER-MAN: ACROSS THE SPIDER-VERSE " +
                        "(SOUNDTRACK FROM AND INSPIRED BY THE MOTION PICTURE)",
                ),
                title = "Am I Dreaming",
                artist = "Metro Boomin, A\$AP Rocky & Roisee",
                durationSec = 257,
            ),
        )
    }

    // ---- Non-Latin script accuracy -----------------------------------------

    @Test
    fun `matches the plain Mayonaka row across the wave-dash spellings`() {
        // Mixed kanji+kana titles keep their two as-written queries: the
        // transliteration is partial (kanji has no reading) and is not asked.
        // ("with me" is eaten as a feat. marker on both sides alike; the wave
        // dash is a word break, so the query keeps "stay" a separate word.)
        assertEquals(
            listOf("真夜中のドア stay miki matsubara", "真夜中のドア stay"),
            TrackMatcher.queries(
                TrackMatcher.Target(
                    "真夜中のドア〜stay with me - Mayonaka no Door~stay with me",
                    "Miki Matsubara",
                ),
            ),
        )
        assertTrue(
            matches(
                song("真夜中のドア〜stay with me", "miki matsubara", "5:12", album = "松原みき ベスト・コレクション"),
                title = "真夜中のドア〜stay with me - Mayonaka no Door~stay with me",
                artist = "Miki Matsubara",
                durationSec = 312,
            ),
        )
    }

    @Test
    fun `matches the club mix take for a club mix request`() {
        assertTrue(
            matches(
                song(
                    "真夜中のドア〜stay with me (Original club mix)", "miki matsubara", "5:46",
                    album = "POCKET PARK (Remastered)",
                ),
                title = "真夜中のドア〜stay with me (Original club mix)",
                artist = "Miki Matsubara",
                durationSec = 346,
            ),
        )
        assertFalse(
            matches(
                song("真夜中のドア〜stay with me", "miki matsubara", "5:12"),
                title = "真夜中のドア〜stay with me (Original club mix)",
                artist = "Miki Matsubara",
                durationSec = 346,
            ),
        )
    }

    /** One extra query in the other script, without the artist — never a second pair. */
    @Test
    fun `asks both scripts for a transliterated pair`() {
        assertEquals(
            listOf("koikogare mugi", "koikogare", "コイコガレ"),
            TrackMatcher.queries(TrackMatcher.Target("コイコガレ - koikogare", "MUGI")),
        )
        assertEquals(
            listOf("コイコガレ mugi", "コイコガレ", "koikogare"),
            TrackMatcher.queries(TrackMatcher.Target("コイコガレ", "MUGI")),
        )
    }

    /** "Title - Artist" in two scripts is not a transliteration. */
    @Test
    fun `keeps a CJK title whose dash tail is the artist`() {
        assertEquals(
            listOf("紅蓮華 lisa", "紅蓮華"),
            TrackMatcher.queries(TrackMatcher.Target("紅蓮華 - LiSA", "LiSA")),
        )
    }

    @Test
    fun `matches the katakana row for a romaji-queried Koi Kogare`() {
        assertTrue(
            matches(
                song("コイコガレ", "MUGI", "2:39", album = "LAST KISS"),
                title = "コイコガレ - koikogare",
                artist = "MUGI",
                durationSec = 159,
            ),
        )
        // Same title, different recording (Demon Slayer ED): duration vetoes.
        assertFalse(
            matches(
                song("Koi Kogare", "milet, MAN WITH A MISSION", "3:36"),
                title = "コイコガレ - koikogare",
                artist = "MUGI",
                durationSec = 159,
            ),
        )
    }

    @Test
    fun `matches the instrumental twin for an instrumental Kizuna request`() {
        assertTrue(
            matches(
                song(
                    "Kizuna No Kiseki Instrumental", "MAN WITH A MISSION, milet", "3:43",
                    album = "Kizuna No Kiseki / Koi Kogare",
                ),
                title = "絆ノ奇跡 -Instrumental- - Kizuna No Kiseki Instrumental",
                artist = "MAN WITH A MISSION & milet",
                durationSec = 223,
            ),
        )
        assertFalse(
            matches(
                song("Kizuna No Kiseki", "MAN WITH A MISSION, milet", "3:43", album = "Kizuna No Kiseki"),
                title = "絆ノ奇跡 -Instrumental- - Kizuna No Kiseki Instrumental",
                artist = "MAN WITH A MISSION & milet",
                durationSec = 223,
            ),
        )
    }

    @Test
    fun `separates vocal from instrumental blue`() {
        assertTrue(
            matches(
                song("blue (instrumental)", "yung kai", "3:36", album = "shades of blue (instrumental)"),
                title = "blue (instrumental)",
                artist = "yung kai",
                durationSec = 216,
            ),
        )
        assertFalse(
            matches(
                song("blue", "yung kai", "3:36", album = "shades of blue"),
                title = "blue (instrumental)",
                artist = "yung kai",
                durationSec = 216,
            ),
        )
    }

    @Test
    fun `transliterates kana to romaji`() {
        assertEquals("koikogare", TrackMatcher.romajiOf("コイコガレ"))
        assertEquals("abunaikioku", TrackMatcher.romajiOf("アブナイキオク"))
        assertEquals("kiseki", TrackMatcher.romajiOf("きせき"))
        assertEquals("gakkou", TrackMatcher.romajiOf("がっこう"))
        assertEquals("shimbun", TrackMatcher.romajiOf("しんぶん"))
        assertEquals("kyou", TrackMatcher.romajiOf("きょう"))
        // Kanji passes through (kana around it still resolves); English loans don't.
        assertEquals("第zero感", TrackMatcher.romajiOf("第ゼロ感"))
        assertEquals("doa", TrackMatcher.romajiOf("ドア"))
        // sh/ch/j carry the glide themselves.
        assertEquals("sharuru", TrackMatcher.romajiOf("シャルル"))
        assertEquals("janki", TrackMatcher.romajiOf("ジャンキ"))
        assertEquals("chotto", TrackMatcher.romajiOf("ちょっと"))
        assertEquals("jetto", TrackMatcher.romajiOf("ジェット"))
        // No apostrophe after ん: catalogue romaji doesn't write one.
        assertEquals("renai", TrackMatcher.romajiOf("レンアイ"))
    }

    @Test
    fun `matches the romaji row of a kana title with a syllabic n`() {
        assertTrue(matches(song("Renai", "A", "3:30"), "レンアイ", "A", 210))
    }

    /** The album only ever supplies markers the request asked for, never extra ones. */
    @Test
    fun `album naming beyond the wanted take does not refuse the row`() {
        assertTrue(
            matches(song("Song (Remix)", "Artist", "3:30", album = "Song (Remixes)"), "Song (Remix)", "Artist", 210),
        )
        assertTrue(
            matches(song("Song (Live)", "Artist", "3:30", album = "MTV Unplugged"), "Song (Live)", "Artist", 210),
        )
        assertTrue(
            matches(
                song("Song (Acoustic)", "Artist", "3:30", album = "Acoustic Sessions"),
                "Song (Acoustic)", "Artist", 210,
            ),
        )
    }

    /** A version word that is the title's last word is still the title. */
    @Test
    fun `a title ending in a version word does not take the live recording`() {
        assertFalse(matches(song("Let Me Live (Live)", "Queen", "4:45"), "Let Me Live", "Queen", 285))
        assertTrue(matches(song("Let Me Live", "Queen", "4:45"), "Let Me Live", "Queen", 285))
    }

    /** The katakana middle dot joins a transliterated name; it doesn't separate artists. */
    @Test
    fun `a katakana full name is one artist`() {
        assertFalse(TrackMatcher.sharesArtist("ジョン・レノン", "ジョン・ウィリアムズ"))
        assertTrue(TrackMatcher.sharesArtist("ジョン・レノン", "ジョン・レノン、オノ・ヨーコ"))
    }

    // ---- The mid-track swap guard ------------------------------------------

    /**
     * The check standing between a listener and having their audio cut for a
     * different recording. Stricter than ordinary matching on purpose, and it
     * refuses anything it cannot actually check.
     */
    @Test
    fun `only swaps in a copy of demonstrably the same length`() {
        val playing = TrackMatcher.Target("Jo Tere Sang", "Jeet Gannguli", durationSec = 306)
        assertTrue(TrackMatcher.withinSeconds(song("Jo Tere Sang", "x", "5:06"), playing, 2))
        assertTrue(TrackMatcher.withinSeconds(song("Jo Tere Sang", "x", "5:04"), playing, 2))
        assertFalse(TrackMatcher.withinSeconds(song("Jo Tere Sang", "x", "5:12"), playing, 2))
        // A candidate that never said how long it is cannot be checked, and an
        // unverifiable swap is not worth making.
        assertFalse(TrackMatcher.withinSeconds(song("Jo Tere Sang", "x"), playing, 2))
        // Neither is one where nothing is playing to compare against.
        assertFalse(
            TrackMatcher.withinSeconds(
                song("Jo Tere Sang", "x", "5:06"),
                TrackMatcher.Target("Jo Tere Sang", "Jeet Gannguli"),
                2,
            ),
        )
    }

    // ---- Stream URLs a module should not be trusted with --------------------

    /**
     * The August 2026 Tidal fault: the module pasted its own origin into the
     * path of the URL it was building, and the server 404'd every one. Rejected
     * on sight so the resolver walks on to the next source instead of spending
     * a playback attempt discovering it.
     */
    @Test
    fun `rejects a stream URL carrying a second copy of its own origin`() {
        val blob = "eyJhbGciOiJIUzI1NiJ9"
        assertTrue(
            ModuleSource.malformed(
                "https://sp-ad-fa.audio.tidal.com/mediatracks/$blob/" +
                    "https://sp-ad-fa.audio.tidal.com/mediatracks/$blob/0.mp4?token=1756000000~c2ln",
            ),
        )
        // The URL the module meant to send, which must still be played.
        assertFalse(
            ModuleSource.malformed(
                "https://sp-ad-fa.audio.tidal.com/mediatracks/$blob/0.mp4?token=1756000000~c2ln",
            ),
        )
    }

    /**
     * Two schemes in a URL is not the fault — handing a proxy its target is a
     * legitimate thing for a module to do, in the query or in the path, and
     * refusing those would take working catalogues offline.
     */
    @Test
    fun `accepts a URL that passes another URL along to a proxy`() {
        assertFalse(ModuleSource.malformed("https://cdn.example.com/get?url=https://real.host/f.flac"))
        assertFalse(ModuleSource.malformed("https://cdn.example.com/https://real.host/f.flac"))
    }

    /**
     * The Xiaomi report, which failed a step earlier than the doubled URL: the
     * player threw `HttpDataSourceException: Malformed URL` out of OkHttp's
     * parser without making a request. Anything that parser refuses has to be
     * refused here too, or it becomes an unplayable track.
     */
    @Test
    fun `rejects a stream URL the player's own parser would refuse`() {
        assertTrue(ModuleSource.malformed("/mediatracks/blob/0.mp4"))
        assertTrue(ModuleSource.malformed("sp-ad-fa.audio.tidal.com/mediatracks/blob/0.mp4"))
        assertTrue(ModuleSource.malformed("bitchord://watch?v=rpemDBaFK0c"))
        assertTrue(ModuleSource.malformed(""))
        // A module returning its error text, or nothing, in the URL field.
        assertTrue(ModuleSource.malformed("undefined"))
        assertTrue(ModuleSource.malformed("null"))
    }

    /**
     * A module gets to name a server, not a file on this device. Anything but
     * http(s) is refused, so a module cannot have the player read local storage
     * on its behalf.
     */
    @Test
    fun `refuses to let a module point the player at anything but http`() {
        assertTrue(ModuleSource.malformed("file:///data/data/com.music.bitchord/files/x.flac"))
        assertTrue(ModuleSource.malformed("content://media/external/audio/media/42"))
        assertTrue(ModuleSource.malformed("ftp://cdn.example.com/f.mp3"))
    }

    @Test
    fun `accepts an origin with no path of its own`() {
        // Nothing duplicated and the parser is happy; whether a server answers
        // it is for the server to say.
        assertFalse(ModuleSource.malformed("https://sp-ad-fa.audio.tidal.com"))
    }

    // ---- Quality tiers -----------------------------------------------------

    /**
     * Every module spells its quality differently, and the spelling is all
     * there is to go on when choosing which catalogue to open a track from.
     */
    @Test
    fun `reads a tier out of whatever a module calls it`() {
        assertEquals("LOSSLESS", ModuleSource.qualityTier("LOSSLESS"))
        assertEquals("LOSSLESS", ModuleSource.qualityTier("FLAC 16-bit / 44.1kHz"))
        assertEquals("LOSSLESS", ModuleSource.qualityTier("hires-96"))
        assertEquals("HIGH", ModuleSource.qualityTier("HIGH"))
        assertEquals("HIGH", ModuleSource.qualityTier("320kbps"))
        assertEquals("LOW", ModuleSource.qualityTier("128kbps"))
        assertEquals("LOW", ModuleSource.qualityTier("LOW"))
        assertNull(ModuleSource.qualityTier(""))
        assertNull(ModuleSource.qualityTier("Deadbeat"))
    }

    /** The codec wins the tie: a bit depth alongside FLAC is still FLAC. */
    @Test
    fun `does not mistake a bit depth for a bitrate tier`() {
        assertEquals("LOSSLESS", ModuleSource.qualityTier("24-bit / 192 kHz"))
        assertEquals("LOSSLESS", ModuleSource.qualityTier("FLAC 128"))
    }

    @Test
    fun `orders tiers worst to best`() {
        assertEquals(listOf("LOW", "HIGH", "LOSSLESS"), ModuleSource.TIERS)
    }

    // ---- Runtime parsing ---------------------------------------------------

    @Test
    fun `reads a runtime off a queue row`() {
        assertEquals(225, TrackMatcher.secondsOf("3:45"))
        assertEquals(3723, TrackMatcher.secondsOf("1:02:03"))
        assertNull(TrackMatcher.secondsOf(null))
        assertNull(TrackMatcher.secondsOf("live"))
        assertNull(TrackMatcher.secondsOf("0:00"))
    }
}
