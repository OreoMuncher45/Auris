package com.music.bitchord.ui

import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.model.SearchFilter
import java.util.concurrent.atomic.AtomicLong

/**
 * One search as it was asked for: its place in line, and — for a filter that
 * answers from the signed-in account — the [Innertube.listenerGeneration] it
 * was asked under.
 */
internal data class SearchTicket(
    val id: Long,
    val credentials: Long?,
    /**
     * The listener a Library search was asked as, read once with
     * [credentials]: what its cached answer is stamped with, never the
     * listener at the moment the answer lands.
     */
    val stamp: Innertube.ListenerStamp? = null,
)

/**
 * Runs a request for this search's pages bound to the listener the search was
 * asked as ([SearchTicket.stamp]): one that would go out as anyone else fails
 * instead of being sent, as [Innertube.asListener] does. A catalogue search
 * has no stamp and answers the same for anyone, so it runs as it is.
 */
internal suspend fun <T> SearchTicket.bound(block: suspend () -> Result<T>): Result<T> {
    val stamp = stamp ?: return block()
    return try {
        Innertube.asListener(stamp, block)
    } catch (e: Innertube.ListenerChangedException) {
        Result.failure(e)
    }
}

/**
 * As [bound], for a search's first page: a rejection for stale credentials
 * may refresh that same listener's session and be retried once under it
 * ([Innertube.asListenerRecoverably]), never as anyone else. The refresh
 * moves the generation, so the answer no longer [SearchOwnership.owns] its
 * ticket and the search is reissued under a fresh one. Continuations stay
 * [bound]: strict, their token being the first page's session's.
 */
internal suspend fun <T> SearchTicket.boundRecoverably(block: suspend () -> Result<T>): Result<T> {
    val stamp = stamp ?: return block()
    return try {
        Innertube.asListenerRecoverably(stamp, block)
    } catch (e: Innertube.ListenerChangedException) {
        Result.failure(e)
    }
}

/**
 * Decides whether a search answer may still be put on screen.
 *
 * An answer belongs to the newest search asked for, and nothing older. A
 * Library search is also the account's own songs, so it belongs to the
 * listener it was asked as: a sign-out or account switch while it is in
 * flight makes it someone else's answer. The generation is compared rather
 * than the listener key because a switch A→B→A lands back on the same key
 * with B's request in between.
 */
internal class SearchOwnership(
    private val listenerStamp: () -> Innertube.ListenerStamp = { Innertube.listenerStamp() },
    // Last, so a trailing lambda still names the generation, as callers wrote it.
    private val listenerGeneration: () -> Long = { Innertube.listenerGeneration },
) {
    private val newest = AtomicLong(0L)

    /** A new search: every one before it is superseded. */
    fun issue(filter: SearchFilter): SearchTicket {
        val id = newest.incrementAndGet()
        if (!filter.requiresAuth) return SearchTicket(id, null)
        // One read: the generation is the stamp's own, never one published
        // after it. A stamp already stale is then not owned, and the
        // newest-search reissue asks again.
        val stamp = listenerStamp()
        return SearchTicket(id, stamp.generation, stamp)
    }

    /** Nothing asked for so far may land any more. */
    fun supersede() {
        newest.incrementAndGet()
    }

    /** Whether no search has been asked for since [ticket]'s. */
    fun isNewest(ticket: SearchTicket): Boolean = ticket.id == newest.get()

    fun owns(ticket: SearchTicket): Boolean =
        ticket.id == newest.get() && (ticket.credentials == null || ticket.credentials == listenerGeneration())
}

/**
 * The search cache's key for one answer. The source is in it: Spotify's answer
 * and YouTube Music's answer to the same words are different answers, and one
 * of them must never be shown for the other.
 */
internal fun searchCacheKey(query: String, filter: SearchFilter, source: SearchSource): String =
    "${source.name}:${filter.name}:$query"

/**
 * Whether a [searchCacheKey] holds an answer from the signed-in account — one
 * that must not outlive the listener it was asked as.
 */
/**
 * Whether a cached answer under [key] may be shown now. A catalogue answer is
 * anyone's; an account-private one only for the listener it was answered for
 * ([answeredFor], null when that was never recorded), and never across a
 * session-scope or account change that left the cache key itself unchanged.
 */
internal fun <S> cachedSearchUsable(key: String, answeredFor: S?, now: S): Boolean =
    !isAccountPrivateSearchKey(key) || (answeredFor != null && answeredFor == now)

/**
 * A search that lost ownership while still the newest one asked: only the
 * credentials moved under it, and nothing else will ask again, so it is
 * asked again as the listener now signing requests.
 */
internal fun shouldReissueSearch(owns: Boolean, isNewest: Boolean): Boolean = !owns && isNewest

/**
 * How many times in a row a search is asked again only because its
 * credentials moved under it. One scope install needs one; a 403 that each
 * recovery answers with another generation would otherwise loop.
 */
internal const val MAX_CREDENTIAL_REISSUES = 2

/** Whether a search already asked again [reissues] times for moved credentials may be asked once more. */
internal fun mayReissueForCredentials(reissues: Int): Boolean = reissues < MAX_CREDENTIAL_REISSUES

/**
 * Whether a finished load-more releases the loading-more flag. It does when
 * it settled while still owning its search (published, or failed), and when
 * its search is still the one shown but lost ownership, before or during the
 * merge, since nothing else would clear it. A newer search started meanwhile
 * keeps its own flag.
 */
internal fun loadMoreReleasesFlag(settledWhileOwned: Boolean, stillShown: Boolean, ownsNow: Boolean): Boolean =
    settledWhileOwned || (stillShown && !ownsNow)

internal fun isAccountPrivateSearchKey(key: String): Boolean {
    val filter = key.substringAfter(':', "").substringBefore(':')
    return SearchFilter.entries.any { it.requiresAuth && it.name == filter }
}

/**
 * Whether a change of listener finds the listener mid-edit in the account
 * filter ([accountFilter]: YouTube Music's Library): words typed since the
 * last search was submitted, none submitted. The search last submitted is then
 * over — its words are not the ones in the field — and typing carries on as
 * the new listener instead of that search being asked again. A submitted
 * search, with no typing since, is asked again as before.
 */
internal fun editEndsOnListenerChange(accountFilter: Boolean, submitted: Boolean, query: String): Boolean =
    accountFilter && !submitted && query.isNotBlank()

/**
 * Whether a typeahead answer fetched for [asked] under [askedSource] may still
 * be shown. The field, the listener and the source must all be as they were:
 * a request started under YouTube must not put catalogue cards up under the
 * device Library, which never asks for them.
 */
internal fun typeaheadAnswerStillWanted(
    asked: String,
    current: String,
    askedSource: SearchSource,
    currentSource: SearchSource,
    sameListener: Boolean,
    needsSignIn: Boolean,
): Boolean = asked == current && askedSource == currentSource && sameListener && !needsSignIn
