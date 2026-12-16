package com.music.bitchord.data

import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.delay

/**
 * Whether a rating just written to YouTube Music actually took.
 *
 * The rating call answering is not proof: YouTube answers a write it declines
 * with HTTP 200 and a toast, so a successful-looking response and "the song is
 * in Liked Music" are two different facts. Something has to be read back — but
 * the wrong witness puts a like that landed back on the screen, which is the
 * failure this exists to end, so the witness has to be the one that matters.
 *
 * For a like that witness is **membership in Liked Music**, not the row's own
 * menu. A video upload's menu can report a rating that disagrees with what the
 * account actually has, and a catalogue row is not even the copy being liked;
 * the list the song is supposed to end up in is the ground truth. A song
 * already in the list at an old position may not be on the first page after a
 * re-like, so the row's own statement is kept as a second opinion: either one
 * saying the like took is enough.
 *
 * A disagreement is read twice, [RETRY_DELAY_MS] apart. YouTube's own reads lag
 * its writes by a moment, and a single slow page must never undo a like.
 *
 * A page that cannot be read is not evidence against the write, and neither is
 * one that comes back empty — an empty first page is likelier a read that
 * returned nothing usable than an account with no liked music. In those cases
 * the write is believed: putting a landed like back is the worse mistake.
 */
object LikeVerification {

    /** How long YouTube is given to show a write before it is disbelieved. */
    const val RETRY_DELAY_MS = 1_200L

    /**
     * The verdict, and the Liked Music page it was read from — the caller
     * needs that page anyway to place a new like at the top of the list, and
     * fetching it a second time for that would be one request too many.
     */
    data class Outcome(
        val accepted: Boolean,
        /** First page of Liked Music as it was read, or null if unreadable. */
        val likedPage: List<Song>?,
    )

    /**
     * One look at what YouTube says about [videoId]'s rating, asking the row
     * itself only when the list leaves the answer in doubt.
     */
    internal class Reading(
        /** Whether the song is on the readable first page; null if unreadable. */
        val inLiked: Boolean?,
        /** The rating the row states, or null when it states none or was not asked. */
        val stated: LikeStatus?,
        val likedPage: List<Song>? = null,
    )

    /** Reads YouTube back and decides whether a write of [target] landed. */
    suspend fun verify(videoId: String, target: LikeStatus): Outcome {
        val first = read(videoId, target)
        if (agrees(first, target)) return Outcome(true, first.likedPage)
        delay(RETRY_DELAY_MS)
        val second = read(videoId, target)
        val accepted = settles(first, second, target)
        if (!accepted) {
            TrackLog.d(
                "BitChord",
                "like: $target for $videoId read back as not taken " +
                    "(liked page: ${second.inLiked}, row: ${second.stated})",
                about = videoId,
            )
        }
        return Outcome(accepted, second.likedPage ?: first.likedPage)
    }

    /**
     * The verdict for a write that the first reading did not already confirm.
     *
     * A reading that could not read Liked Music leaves the write unproven
     * rather than disproven, so it counts as accepted — either reading may
     * supply that. Otherwise the second reading has to agree, which it is only
     * asked to do after [RETRY_DELAY_MS]: one slow page is not a refusal.
     */
    internal fun settles(first: Reading, second: Reading, target: LikeStatus): Boolean =
        agrees(second, target) || first.inLiked == null || second.inLiked == null

    /** Whether one reading, on its own, already proves the write took. */
    internal fun agrees(reading: Reading, target: LikeStatus): Boolean = when (target) {
        // In Liked Music is the answer. Failing that, the copy itself saying
        // LIKE is still a like the account has, even if the list did not put
        // it on its first page.
        LikeStatus.LIKE -> reading.inLiked == true || reading.stated == LikeStatus.LIKE
        // Anything else is about a song leaving the list: asked for a dislike,
        // a row that now states it, or no longer being listed at all, both say
        // the write took.
        else -> reading.inLiked == false || reading.stated == target
    }

    private suspend fun read(videoId: String, target: LikeStatus): Reading {
        val page = YtMusicRepository.browseSongs(YtMusicRepository.LIKED_MUSIC)
            .getOrNull()?.songs.orEmpty()
            .takeIf { it.isNotEmpty() }
        val inLiked = page?.any { it.videoId == videoId }
        // The row is asked only when the list cannot answer: a like missing
        // from the page might sit deeper in it, and an un-like only counts as
        // confirmed once the row agrees too. On the ordinary path — a fresh
        // like at the top, an un-like of something not listed — one read of
        // the list is enough.
        val needsRowState = when (target) {
            LikeStatus.LIKE -> inLiked != true
            else -> inLiked == true
        }
        val stated = if (needsRowState) {
            YtMusicRepository.songMenu(videoId).getOrNull()?.likeStatus
        } else {
            null
        }
        return Reading(inLiked, stated, page)
    }
}
