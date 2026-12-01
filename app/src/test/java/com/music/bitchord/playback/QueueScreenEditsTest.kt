package com.music.bitchord.playback

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The queue screen's edits on a real player whose queue has moved on since
 * the screen drew it: rows are found by entry, and what goes back in is the
 * player's current item, not the screen's copy of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class QueueScreenEditsTest {

    private lateinit var player: ExoPlayer

    private fun song(id: String, entry: String = "q-$id", tier: QueueTier = QueueTier.CONTEXT) =
        Song(videoId = id, title = id, artist = "", thumbnailUrl = null, queueTier = tier, queueEntryId = entry)

    /** A restored row as the session takes it, without asking the download store. */
    private val toItem: (Song) -> androidx.media3.common.MediaItem = { handedBackQueueItem(it.toMediaItem(), isMissingFile = { false }) }

    private fun liveIds() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    @Before
    fun setUp() {
        player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
    }

    @After
    fun tearDown() = player.release()

    @Test
    fun removeFindsTheRowAfterTheQueueGrewAndUndoPutsItBack() {
        val snapshot = listOf("now", "a", "b", "c").map { song(it) }
        player.setMediaItems(snapshot.map { it.toMediaItem() })
        // AutoPlay appended, and a song was queued at the head, after the screen drew.
        player.addMediaItem(1, song("x").toMediaItem())
        player.addMediaItem(song("auto").toMediaItem())

        val removal = (player.removeQueueRows(QueueEdits.targetsAt(snapshot, listOf(2)), snapshot) as QueueEditGate.Applied).removal!!
        assertEquals(listOf("now", "x", "a", "c", "auto"), liveIds())

        assertEquals(QueueEditGate.Restore(setOf(0), 1), player.restoreQueueRows(removal, toItem))
        assertEquals(listOf("now", "x", "a", "b", "c", "auto"), liveIds())
    }

    @Test
    fun undoAfterTheQueueWasReplacedRestoresNothingAndSaysSo() {
        val snapshot = listOf("now", "a", "b").map { song(it) }
        player.setMediaItems(snapshot.map { it.toMediaItem() })
        val removal = (player.removeQueueRows(QueueEdits.targetsAt(snapshot, listOf(1)), snapshot) as QueueEditGate.Applied).removal!!
        // A new queue in its place: fresh entries throughout.
        player.setMediaItems(listOf("x", "y").map { song(it, entry = "new-$it").toMediaItem() })
        assertEquals(QueueEditGate.Failed, player.restoreQueueRows(removal, toItem))
        assertEquals(listOf("x", "y"), liveIds())
    }

    @Test
    fun aRowThatIsGoneIsNotReplacedByWhateverTookItsIndex() {
        val snapshot = listOf("now", "a", "b").map { song(it) }
        // Same length, different rows.
        player.setMediaItems(listOf("now", "p", "q").map { song(it).toMediaItem() })
        // Keyed rows that left are not replaced: the edit is refused and nothing changes.
        assertEquals(QueueEditGate.Failed, player.removeQueueRows(QueueEdits.targetsAt(snapshot, listOf(1, 2)), snapshot))
        assertEquals(listOf("now", "p", "q"), liveIds())
        assertEquals(QueueEditGate.Failed, player.moveQueueRowsToUser(QueueEdits.targetsAt(snapshot, listOf(2)), true, snapshot))
        assertEquals(listOf("now", "p", "q"), liveIds())
    }

    @Test
    fun moveAndUndoUseThePlayersItemWhenItsMediaWasReplacedInPlace() {
        val video = song("vid", entry = "e1")
        val snapshot = listOf(song("now"), song("c1"), video)
        // The service swapped the video for its catalogue audio, keeping entry and tier.
        val audio = song("aud", entry = "e1")
        player.setMediaItems(listOf(song("now"), song("c1"), audio).map { it.toMediaItem() })

        assertTrue(player.moveQueueRowsToUser(QueueEdits.targetsAt(snapshot, listOf(2)), true, snapshot) is QueueEditGate.Move)
        assertEquals(listOf("now", "aud", "c1"), liveIds())

        val removal = (player.removeQueueRows(QueueEdits.targetsAt(snapshot, listOf(2)), snapshot) as QueueEditGate.Applied).removal!!
        assertEquals("aud", removal.rows.single().song.videoId)
        assertTrue(player.restoreQueueRows(removal, toItem) is QueueEditGate.Restore)
        assertEquals(listOf("now", "aud", "c1"), liveIds())
    }

    @Test
    fun aRowTheQueueHandsBackKeepsItsEntryAndTierThroughTheSession() {
        // A move into Next in queue, sent through the session: the item keeps
        // the queue's entry id and its new tier on the way back in.
        val moved = song("a", tier = QueueTier.USER_QUEUE).toMediaItem()
        assertEquals(true, isHandedBackQueueRow(moved.queueEntryId, moved.queueTier, moved.requestMetadata.searchQuery))
        val back = moved.toSong().toMediaItem()
        assertEquals("q-a", back.queueEntryId)
        assertEquals(QueueTier.USER_QUEUE, back.queueTier)
        // A plain track id or a search, as Android Auto adds them, still resolves.
        val bare = Song(videoId = "b", title = "b", artist = "", thumbnailUrl = null).toMediaItem()
        assertFalse(isHandedBackQueueRow(bare.queueEntryId, bare.queueTier, bare.requestMetadata.searchQuery))
        assertFalse(isHandedBackQueueRow("q-c", QueueTier.USER_QUEUE, "some search"))
    }

    @Test
    fun anEntryLessRowKeepsItsTierThroughTheSession() {
        // A restored or party row with no entry id still carries the tier the
        // queue gave it: it is the queue's row, not a catalogue request.
        val row = song("a", tier = QueueTier.USER_QUEUE).copy(queueEntryId = null).toMediaItem()
        assertEquals(null, row.queueEntryId)
        assertTrue(isHandedBackQueueRow(row.queueEntryId, row.queueTier, row.requestMetadata.searchQuery))
        assertFalse(isHandedBackQueueRow(null, QueueTier.CONTEXT, null))
    }

    @Test
    fun aHandedBackRowKeepsItsUpgradedUriAndConfiguration() {
        val upgraded = song("a", tier = QueueTier.USER_QUEUE).toMediaItem().buildUpon()
            .setUri("bitchord://watch?v=a&q=hifi-24")
            .setCustomCacheKey("a-hifi")
            .build()
        val kept = handedBackQueueItem(upgraded, isMissingFile = { false })
        assertEquals("bitchord://watch?v=a&q=hifi-24", kept.localConfiguration!!.uri.toString())
        assertEquals("a-hifi", kept.localConfiguration!!.customCacheKey)
        assertEquals("q-a", kept.queueEntryId)
        assertEquals(QueueTier.USER_QUEUE, kept.queueTier)
    }

    @Test
    fun aHandedBackRowWithAMissingLocalFileIsRebuiltNotTrusted() {
        val stale = song("a").toMediaItem().buildUpon().setUri("file:///gone/a.flac").build()
        val rebuilt = song("a").toMediaItem()
        val out = handedBackQueueItem(stale, isMissingFile = { true }, rebuilt = { rebuilt })
        assertEquals(rebuilt, out)
        val present = handedBackQueueItem(stale, isMissingFile = { false }, rebuilt = { rebuilt })
        assertEquals("file:///gone/a.flac", present.localConfiguration!!.uri.toString())
    }
}
