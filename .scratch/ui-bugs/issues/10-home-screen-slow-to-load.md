# 10 — Home screen takes a long time to load

Status: ready-for-agent
Release: v4 (not the v3.2 draft)
Type: task
Source: maintainer (2026-11-17)
Platform: mobile (Android)

## Report

The home page takes a lot of time to load.

Not yet known (cover all of these; the diagnosis will show which one is slow):

- Which catalogue: YouTube Music, Spotify, or both.
- Which load: cold app start to a populated home, returning to home from another tab or the player, or a pull-to-refresh / catalogue switch.
- Whether the delay is waiting on the network (feed requests, sequential instead of parallel, no cache), on the main thread (heavy first composition, synchronous disk/DB/JSON work, image decoding at full size), or both.

## Expected

- Home shows content fast: cached feed (or a skeleton) on the first frame, fresh data swapped in when it arrives.
- No main-thread work that blocks the first frame; network requests run in parallel; artwork loads at tile size.

## Constraints

- **Measure before and after**: time from launch/tab-select to first populated frame, per catalogue, plus the number and timing of feed requests. If a number can't be measured here, say "unmeasured".
- Pure performance fixes need no mock-up. **Anything the user would see differently** (a skeleton, a placeholder, a reordered or removed section, stale-while-refreshing content) needs a mock-up and approval first.
- No icon changes. Don't undo tickets 06, 07 and 09 (Recents snapping, Spotify tiles, tile artwork).
- Separate commits per fix, each with its own measured number.

## Comments

### 2026-11-17: fix (PR https://github.com/OreoMuncher45/Auris/pull/46)

**Root cause.** It's the network and the lack of a cache, not the main thread. Parses are under 15 ms for Spotify and under 0.6 s off the main thread for YouTube Music, and artwork is already loaded at tile size.
1. Neither catalogue kept a copy of the home page, so every cold start showed a skeleton until the network answered.
2. Spotify cached its token in memory only. Every process start loaded the whole web player in an offscreen WebView first (2.8–3.9 s), then fetched the session page, client token and home GraphQL one after another.

Returning to home from a tab or the player makes 0 requests, because the ViewModel keeps the page. Not affected.

**Changes**, one commit each, on `fix/ui-10-home-load-time`:
- `ReportDrawnWhen` hook: "Fully drawn" in logcat is now the time to a populated home.
- Spotify access and client tokens are kept in app-private prefs until they expire. The listener's token is keyed to a SHA-256 of the cookie.
- Spotify's session page is fetched in parallel with the token harvest. The device id and client version (12 h) are kept.
- Visible change (mock-up approved): `HomeFeedCache` keeps the page per catalogue and per hashed listener for up to 24 h. It is drawn on the first frame, the fresh feed swaps in place, and a failed fetch keeps the cached page.
- Dropped: `blockNetworkImage` on the harvest WebView made no measurable difference.

**Numbers** (cold start to first populated frame; API 35 emulator, prodDebug, signed out, medians of 5–6 runs):
- Spotify, baseline: 5.98 s (5.62–7.21).
- Spotify, live token: 3.17 s (3.02–3.32).
- Spotify, token to mint, cache removed vs present: 6.26 s → 3.17 s.
- Spotify, token to mint, token-to-feed path: 922 ms → 670 ms.
- YouTube Music, throttled to UMTS/HSDPA: 3.53 s → 2.95 s.
- YouTube Music, unthrottled: 3.18 s vs 3.60 s, no measurable change. The feed lands about when the first frame does. Baseline 2.90 s (2.75–3.33).
- YouTube Music feed requests: 3 parallel (4 when signed in). Core feed: 0.9–1.45 s on the network plus 0.14–0.58 s parse.
- Unmeasured: YouTube Music signed in (its shell fetch is about 0.5 s by curl) and real-device frame times.

### 2026-11-17: merged

PR #46 merged into `feature/automix-core-v2` as `e88bad9a7dcfb934cb26196472caa90cd359f31c`. CodeRabbit asked for five rounds of review fixes, all of them Spotify-session and cache-race hardening with no change to the measured path:
- the token cache is one immutable snapshot per identity, guarded by an invalidation epoch;
- `sp_dc` is expired before a visitor harvest;
- the session and client-token requests have 10 s call deadlines;
- the cache is keyed to the Spotify session too;
- writes are serialized;
- refreshes keep their own generation;
- a session change clears the header and reloads.

Regression tests are `HomeFeedCacheTest` (5) and `SpotifyTokenSessionTest` (3). CI was green apart from the known Genius and 15-locale failures; one run hit a flaky, unrelated `SflxSearchMemoTest`, which passed 3/3 locally and on the next run. The entry is added to `v3.2-draft-notes.md`. Phone checks are listed in the PR's Testing section.
