package com.music.bitchord.data

import com.music.bitchord.data.model.LikeStatus
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Whether a rating write actually took.
 *
 * The rule exists for one failure: a like that landed being put back on the
 * screen because the check behind it asked the wrong witness. YouTube answers a
 * declined rating with HTTP 200, so *something* has to be read back — and that
 * something must never disagree with a like the account really has.
 */
class LikeVerificationTest {

    private fun reading(inLiked: Boolean?, stated: LikeStatus? = null) =
        LikeVerification.Reading(inLiked = inLiked, stated = stated)

    @Test
    fun aLikeOnTheFirstPageIsTakenOnOneRead() {
        assertTrue(LikeVerification.agrees(reading(inLiked = true), LikeStatus.LIKE))
    }

    @Test
    fun aLikeTheListDoesNotShowYetIsTakenWhenTheRowSaysLiked() {
        // A re-like can land at an old position deeper in the list, or the row
        // may be a video upload whose menu disagrees with the list. Either
        // signal saying LIKE is enough; refusing here is what reverted likes.
        assertTrue(
            LikeVerification.agrees(
                reading(inLiked = false, stated = LikeStatus.LIKE),
                LikeStatus.LIKE,
            ),
        )
    }

    @Test
    fun aWriteTheListAndTheRowBothDenyIsRefused() {
        val refused = reading(inLiked = false, stated = LikeStatus.INDIFFERENT)
        assertFalse(LikeVerification.agrees(refused, LikeStatus.LIKE))
        assertFalse(LikeVerification.settles(refused, refused, LikeStatus.LIKE))
    }

    @Test
    fun aLikedPageThatCannotBeReadNeverRefusesAWrite() {
        val unreadable = reading(inLiked = null)
        assertFalse(LikeVerification.agrees(unreadable, LikeStatus.LIKE))
        assertTrue(LikeVerification.settles(unreadable, reading(inLiked = false), LikeStatus.LIKE))
        assertTrue(LikeVerification.settles(reading(inLiked = false), unreadable, LikeStatus.LIKE))
    }

    @Test
    fun aLikeThatOnlyLandsOnTheSecondReadIsAccepted() {
        assertTrue(
            LikeVerification.settles(
                reading(inLiked = false, stated = LikeStatus.INDIFFERENT),
                reading(inLiked = true),
                LikeStatus.LIKE,
            ),
        )
    }

    @Test
    fun anUnLikeIsTakenOnceTheSongHasLeftTheList() {
        assertTrue(LikeVerification.agrees(reading(inLiked = false), LikeStatus.INDIFFERENT))
        assertTrue(LikeVerification.agrees(reading(inLiked = false), LikeStatus.DISLIKE))
    }

    @Test
    fun anUnLikeTheListStillShowsIsRefusedWhenTheRowStillSaysLiked() {
        val stillLiked = reading(inLiked = true, stated = LikeStatus.LIKE)
        assertFalse(LikeVerification.settles(stillLiked, stillLiked, LikeStatus.INDIFFERENT))
    }

    @Test
    fun aDislikeTheRowNowStatesIsTaken() {
        assertTrue(
            LikeVerification.agrees(
                reading(inLiked = true, stated = LikeStatus.DISLIKE),
                LikeStatus.DISLIKE,
            ),
        )
    }
}
