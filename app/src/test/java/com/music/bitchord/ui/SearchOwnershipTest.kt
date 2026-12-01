package com.music.bitchord.ui

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.SearchFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Library search answers from the signed-in account, so an answer still in
 * flight when the listener changes must never be published. The listener
 * generation is driven by hand here the way [com.music.bitchord.data.innertube.Innertube]
 * bumps it on every cookie or channel change; the view model supersedes
 * the search on sign-out and on every switch.
 */
class SearchOwnershipTest {

    private var generation = 0L
    private val ownership = SearchOwnership({ Innertube.ListenerStamp(null, generation) }) { generation }

    /** What the view model does on a change of listener. */
    private fun listenerChanged() {
        generation++
        ownership.supersede()
    }

    @Test
    fun `an unchallenged library search publishes`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        assertTrue(ownership.owns(ticket))
    }

    @Test
    fun `sign-out during an in-flight library search publishes nothing`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        listenerChanged() // signOut: cookie cleared, search superseded
        assertFalse(ownership.owns(ticket))
    }

    @Test
    fun `account switch A to B during a library search publishes nothing`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        listenerChanged() // A -> B
        assertFalse(ownership.owns(ticket))
    }

    @Test
    fun `account switch A to B to A during a library search publishes nothing`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        listenerChanged() // A -> B
        listenerChanged() // B -> A: same listener key as when it was asked
        assertFalse(ownership.owns(ticket))
    }

    @Test
    fun `credentials changed without a supersede still drop a library answer`() {
        // A candidate session under validation moves the generation before
        // the view model has adopted anyone.
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        generation++
        assertFalse(ownership.owns(ticket))
        // Still the newest search, which is how the view model knows to ask
        // it again rather than leave the page loading.
        assertTrue(ownership.isNewest(ticket))
    }

    @Test
    fun `the search re-asked after a switch belongs to the new listener`() {
        ownership.issue(SearchFilter.LIBRARY)
        listenerChanged()
        val again = ownership.issue(SearchFilter.LIBRARY)
        assertTrue(ownership.owns(again))
    }

    @Test
    fun `a catalogue search is not tied to the listener`() {
        val ticket = ownership.issue(SearchFilter.SONGS)
        generation++
        assertTrue(ownership.owns(ticket))
    }

    @Test
    fun `a newer search supersedes an older one`() {
        val old = ownership.issue(SearchFilter.SONGS)
        val new = ownership.issue(SearchFilter.ALBUMS)
        assertFalse(ownership.owns(old))
        assertTrue(ownership.owns(new))
    }

    @Test
    fun `only library answers are evicted from the search cache on a switch`() {
        assertTrue(isAccountPrivateSearchKey(searchCacheKey("coldplay", SearchFilter.LIBRARY, SearchSource.YOUTUBE)))
        assertTrue(isAccountPrivateSearchKey(searchCacheKey("a:b", SearchFilter.LIBRARY, SearchSource.YOUTUBE)))
        assertFalse(isAccountPrivateSearchKey(searchCacheKey("coldplay", SearchFilter.SONGS, SearchSource.YOUTUBE)))
        assertFalse(isAccountPrivateSearchKey(searchCacheKey("LIBRARY", SearchFilter.ALL, SearchSource.SPOTIFY)))
    }

    @Test
    fun `a cached library answer is shown only to the listener it was answered for`() {
        val key = searchCacheKey("love", SearchFilter.LIBRARY, SearchSource.YOUTUBE)
        assertTrue(cachedSearchUsable(key, answeredFor = "A#0", now = "A#0"))
        // The same cache key after a scope or account change (a new stamp).
        assertFalse(cachedSearchUsable(key, answeredFor = "A#0", now = "A#1"))
        assertFalse(cachedSearchUsable(key, answeredFor = null, now = "A#0"))
        // A catalogue answer is anyone's.
        val catalogue = searchCacheKey("love", SearchFilter.SONGS, SearchSource.YOUTUBE)
        assertTrue(cachedSearchUsable(catalogue, answeredFor = null, now = "B#3"))
    }

    @Test
    fun `a newest search that lost ownership to a credentials change is asked again`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        generation++ // credentials moved, no newer search
        assertTrue(shouldReissueSearch(ownership.owns(ticket), ownership.isNewest(ticket)))
        // Superseded by a newer search: that one answers, not this.
        val newer = ownership.issue(SearchFilter.LIBRARY)
        assertFalse(shouldReissueSearch(ownership.owns(ticket), ownership.isNewest(ticket)))
        assertFalse(shouldReissueSearch(ownership.owns(newer), ownership.isNewest(newer)))
    }

    @Test
    fun `a load-more that lost ownership releases the flag only while its search is still shown`() {
        // Ownership lost before the merge: nothing settled, the search is still the one shown.
        val beforeMerge = ownership.issue(SearchFilter.LIBRARY)
        generation++
        assertTrue(loadMoreReleasesFlag(settledWhileOwned = false, stillShown = true, ownsNow = ownership.owns(beforeMerge)))
        // Ownership lost during the merge: owned at the first check, not after it.
        val duringMerge = ownership.issue(SearchFilter.LIBRARY)
        assertTrue(ownership.owns(duringMerge))
        generation++
        assertTrue(loadMoreReleasesFlag(settledWhileOwned = false, stillShown = true, ownsNow = ownership.owns(duringMerge)))
        // A newer search started meanwhile: it manages its own flag.
        val older = ownership.issue(SearchFilter.LIBRARY)
        ownership.issue(SearchFilter.LIBRARY)
        assertFalse(loadMoreReleasesFlag(settledWhileOwned = false, stillShown = false, ownsNow = ownership.owns(older)))
        // Published (or failed) while still owned: released as always.
        assertTrue(loadMoreReleasesFlag(settledWhileOwned = true, stillShown = false, ownsNow = true))
    }

    @Test
    fun `a shown search whose load-more lost ownership is reissued and can page again`() {
        val shown = ownership.issue(SearchFilter.LIBRARY)
        generation++ // credentials moved under it; no newer search
        // Its continuation would fail ownership from here on...
        assertFalse(ownership.owns(shown))
        // ...so it is reissued, not merely unblocked,
        assertTrue(shouldReissueSearch(ownership.owns(shown), ownership.isNewest(shown)))
        // and the reissued search's ticket owns, so its pages publish again.
        val reissued = ownership.issue(SearchFilter.LIBRARY)
        assertTrue(ownership.owns(reissued))
        // A newer search started meanwhile is left alone: the old one is not reissued.
        val older = ownership.issue(SearchFilter.LIBRARY)
        ownership.issue(SearchFilter.LIBRARY)
        assertFalse(shouldReissueSearch(ownership.owns(older), ownership.isNewest(older)))
    }

    @Test
    fun `a library answer is stamped with the listener it was asked as, not the one at publication`() {
        var listener = Innertube.ListenerStamp("a", 0L)
        val stamped = SearchOwnership({ listener }) { generation }
        val ticket = stamped.issue(SearchFilter.LIBRARY)
        // A session-scope install moves the listener after the request went out.
        listener = Innertube.ListenerStamp("a2", 1L)
        assertEquals(Innertube.ListenerStamp("a", 0L), ticket.stamp)
        // A catalogue search carries none: its answer is anyone's.
        assertNull(stamped.issue(SearchFilter.SONGS).stamp)
    }

    @Test
    fun `a search whose credentials keep moving is asked again a bounded number of times`() {
        // One scope install: asked again once.
        assertTrue(mayReissueForCredentials(0))
        assertTrue(mayReissueForCredentials(MAX_CREDENTIAL_REISSUES - 1))
        // A 403 every recovery answers with another generation: it stops.
        assertFalse(mayReissueForCredentials(MAX_CREDENTIAL_REISSUES))
    }

    @Test
    fun `a library search's pages go out bound to the listener it was asked as`() {
        val asked = Innertube.ListenerStamp("listener-a", 7L)
        val ticket = SearchTicket(1L, 7L, asked)
        val bound = kotlinx.coroutines.runBlocking { ticket.bound { Result.success(Innertube.boundStamp()) } }
        assertEquals(asked, bound.getOrNull())
    }

    @Test
    fun `a library search's first page is bound recoverably, its continuations strictly`() {
        val asked = Innertube.ListenerStamp("listener-a", 7L)
        val ticket = SearchTicket(1L, 7L, asked)
        // Bound to the same listener, but not strictly: a stale session may be refreshed for it.
        val first = kotlinx.coroutines.runBlocking {
            ticket.boundRecoverably { Result.success(Innertube.boundStamp() to Innertube.boundToSession()) }
        }
        assertEquals(asked to false, first.getOrNull())
        val next = kotlinx.coroutines.runBlocking {
            ticket.bound { Result.success(Innertube.boundToSession()) }
        }
        assertEquals(true, next.getOrNull())
        // And a page that would go out as another listener still fails rather than throws.
        val refused = kotlinx.coroutines.runBlocking {
            ticket.boundRecoverably<Unit> { throw Innertube.ListenerChangedException() }
        }
        assertTrue(refused.exceptionOrNull() is Innertube.ListenerChangedException)
    }

    @Test
    fun `a catalogue search's pages go out unbound`() {
        val ticket = SearchTicket(1L, null)
        val bound = kotlinx.coroutines.runBlocking { ticket.bound { Result.success(Innertube.boundStamp()) } }
        assertNull(bound.getOrNull())
    }

    @Test
    fun `a page refused for another listener fails rather than throws`() {
        val ticket = SearchTicket(1L, 7L, Innertube.ListenerStamp("listener-a", 7L))
        val result = kotlinx.coroutines.runBlocking {
            ticket.bound<Unit> { throw Innertube.ListenerChangedException() }
        }
        assertTrue(result.exceptionOrNull() is Innertube.ListenerChangedException)
    }

    @Test
    fun `a listener change mid-edit ends the old search rather than asking it again`() {
        // Signed in or out: typed "new" after submitting "old", nothing submitted since.
        assertTrue(editEndsOnListenerChange(accountFilter = true, submitted = false, query = "new"))
        // A submitted search, untouched since, is asked again.
        assertFalse(editEndsOnListenerChange(accountFilter = true, submitted = true, query = "old"))
        // An empty field has nothing to carry on with.
        assertFalse(editEndsOnListenerChange(accountFilter = true, submitted = false, query = " "))
        // Catalogue filters, Spotify and the device Library are not the listener's to lose.
        assertFalse(editEndsOnListenerChange(accountFilter = false, submitted = false, query = "new"))
    }

    @Test
    fun `a ticket whose stamp is stale when issued is not owned, so the newest search is asked again`() {
        // A scope install published generation 1 between the stamp's read and the check.
        val stale = SearchOwnership({ Innertube.ListenerStamp("a", 0L) }) { 1L }
        val ticket = stale.issue(SearchFilter.LIBRARY)
        assertEquals(0L, ticket.credentials)
        assertFalse(stale.owns(ticket))
        assertTrue(shouldReissueSearch(stale.owns(ticket), stale.isNewest(ticket)))
    }

    @Test
    fun `clearing the field supersedes a first page still in flight, and it is not reissued`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        ownership.supersede() // onQueryChange("")
        assertFalse(ownership.owns(ticket))
        assertFalse(ownership.isNewest(ticket))
        assertFalse(shouldReissueSearch(ownership.owns(ticket), ownership.isNewest(ticket)))
    }

    @Test
    fun `sign-out with a blank field leaves a cleared field's late answer unowned`() {
        val ticket = ownership.issue(SearchFilter.LIBRARY)
        ownership.supersede() // field cleared
        listenerChanged() // sign-out, blank-query branch supersedes again
        assertFalse(ownership.owns(ticket))
        assertFalse(ownership.isNewest(ticket))
    }

    @Test
    fun `a typeahead answer is dropped once the source has changed`() {
        fun wanted(current: SearchSource, sameListener: Boolean = true, needsSignIn: Boolean = false, now: String = "q") =
            typeaheadAnswerStillWanted("q", now, SearchSource.YOUTUBE, current, sameListener, needsSignIn)
        assertTrue(wanted(SearchSource.YOUTUBE))
        assertFalse(wanted(SearchSource.LIBRARY))
        assertFalse(wanted(SearchSource.SPOTIFY))
        assertFalse(wanted(SearchSource.YOUTUBE, now = "qu"))
        assertFalse(wanted(SearchSource.YOUTUBE, sameListener = false))
        assertFalse(wanted(SearchSource.YOUTUBE, needsSignIn = true))
    }
}
