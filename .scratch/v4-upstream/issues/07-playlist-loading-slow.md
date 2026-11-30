# 07 — Playlists take a long time to finish loading (songs trickle in)

Status: ready-for-agent
Type: task (perf bug)
Branch: `perf/v4-07-playlist-loading`
Source: user report 2026-11-17

## Report
Opening a playlist: the first songs appear quickly, but the rest of the list (and the song count) take a long time to complete. The user isn't sure which playlist types are affected, so measure all of them: YouTube Music online playlists (library, Home and search), imported/saved Spotify playlists (per-track matching), and local/downloaded playlists and folders.

## Notes
- Ticket 01 (`feat/v4-01-upstream-small-fixes`, local) changed InnerTube playlist continuation extraction (upstream ff4f2d69, e517e767). Measure on v2 and on v2 + ticket 01, so we know whether 01 helps, hurts or is neutral.
- Likely areas to measure, not conclusions: serial continuation fetching (one page at a time and waiting on each), per-page work such as full-list recompose, DB writes, sorting and artwork, and per-track matching for Spotify playlists (serial, uncached).

## Comments

### 2026-11-17 — baseline and hypotheses (before any fix)

Branch `perf/v4-07-playlist-loading` from `origin/feature/automix-core-v2` @ 20afd89c. LOCAL ONLY.

**Feedback loop.** `shared/src/jvmTest/.../data/PlaylistLoadTimingTest.kt`, opt-in like GeniusTest's live case (`AURIS_LIVE=1`; CI skips it):
`AURIS_LIVE=1 ./gradlew :shared:jvmTest -Pbitchord.target=linux --tests '*PlaylistLoadTimingTest*' -i`
It loads public 500/600-track YouTube Music playlists (found by a playlist search) page by page and prints time to first page, time to the full list, request count, and network vs parse time per page. A second opt-in case (`AURIS_FIXTURES=<dir>`) re-parses recorded continuation pages (`AURIS_LIVE_DUMP=<dir>` records them) to time the client-side parse alone. A third times song searches six at a time, the way the Spotify matcher asks them.
Desktop JVM, anonymous, home broadband. A phone on mobile data will be slower in every column; ART runs this kind of tree walk several times slower than warm HotSpot.

**Baseline, YouTube Music online playlists (v2):**

| playlist | first page | full list | songs | requests | net/page | parse/page |
|---|---|---|---|---|---|---|
| 500 tracks | 411–929 ms | 2,417–2,660 ms | 500 | 5 | 350–417 ms | 13–48 ms (cold JIT) |
| 600 tracks | 385–532 ms | 2,678–3,174 ms | 600 | 6 | 420–549 ms | 7–11 ms |
| 173 tracks | 413 ms | 716 ms | 173 | 2 | 289 ms | 13 ms |

- Pages are 100 rows and about 950 KB of JSON each. Every token comes out of the page before it, so the chain is strictly serial.
- Warm parse of one continuation page as `moreSongs` → `pageOf` reads it: **15.9 ms/page**. Decoding the JSON itself takes 5.7 ms/page, so the parse costs about 3× the decode. `pageOf` walks the whole tree about 12 times per continuation page: library state, two header renderers, podcast check, the deep song walk plus two header walks for the page credit, the token, and four more walks for the description. A continuation has no header, library state or description, so 9 of those 12 walks find nothing.
- App side, per page (`MainViewModel.fillIn`, on Main): a fixed `delay(150)` before page two; the response is merged, blocked artists filtered and artwork filled on Main; then the next request is issued. So request N+1 waits for Main to process page N. Each page publishes a new `DetailPage`, which `BitChordApp` reads at its top level, so the root recomposes once per page.
- Detail list keys are `"${index}_${videoId}"`. Appending keeps existing keys stable, so existing rows are not rebuilt. Sort is identity by default; `matching`, `queue` and `originalTrackNumbers` are O(n) per page, well under 1 ms at 600 rows.
- **Ticket 01 differential** (v2 + 01's `InnertubeParser`): 500 tracks 2,525–2,590 ms, 600 tracks 2,678–3,174 ms. **Neutral.** These pages still carry the plain `continuationCommand` token. 01 matters only for pages that wrap it in `commandExecutorCommand`; on those, v2 *stops after page one*, which shows up as a truncated list, not a slow one.

**Baseline, saved Spotify playlists opened online (`openSpotifyPage`):** all rows go up at once as pending (so the count is right straight away), then each row is matched by a YouTube song search, 6 in parallel, and swapped in. Live search: 12 queries ×6 = 1,422–1,453 ms wall, 663–667 ms mean, so **about 118–121 s per 1,000 rows, roughly 60 s for a 500-track playlist, on every open**. Nothing caches a match, so a reopen pays the full cost again. Each match publishes a full-list copy: about 500 `_detailStack` emissions, each one a root recompose (conflated to frames).

**Baseline, local, imported and downloaded playlists:** `LocalPlaylistStore.getPlaylist` is an in-memory lookup and publishes once. Downloads and folders publish a snapshot first, then the verified list. No paging and no trickle; no change proposed.

**Ranked hypotheses:**
1. **H1: the serial continuation chain is the floor.** Prediction: full ≈ first + (N−1) × RTT, and client work is a small share of it on desktop. *Measured:* net is 90–97% of each page on desktop. There is no safe way around the chain: tokens could be synthesised (they encode an offset) to fetch every page at once, but that is a request burst and depends on an undocumented format. Rejected.
2. **H2: redundant whole-tree walks per continuation page.** Prediction: reading the page's own `appendContinuationItemsAction` item list, and skipping header, library and description (which a continuation cannot carry), cuts parse/page from ~16 ms to ~1–2 ms on JVM. The full-list time drops by about (N−1) × that on device, where the walk costs several times more. Making it worse: more walks per page would scale linearly.
3. **H3: the fetch loop waits on Main and a fixed delay.** Prediction: issuing request N+1 as soon as page N's token is read, with merge, filter and publish done off the request path and pages that pile up while Main is busy published as one, makes the gap between requests about 0. It also takes the 150 ms off the critical path (the first publish of page two is still held 150 ms so the first screen draws first). With a fake fetch of latency L and client work P per page, total goes from N(L+P)+150 to about NL+P. A unit test can show that red and then green.
4. **H4: Spotify reopen cost and per-row publishes.** Prediction: a process-lifetime cache of Spotify track id → match makes a reopened Spotify playlist finish matching in about 0 s instead of ~60 s, and saves those searches (battery and data). Coalescing matches into frame-sized batches cuts the ~500 emissions to dozens without delaying any row by more than one batch window.
5. **H5: ticket 01 changes speed.** Prediction: neutral for pages that use the old token shape. Measured neutral, as above.

### 2026-11-17 — fixes, numbers, draft PR body

Branch `perf/v4-07-playlist-loading`, 4 commits on `origin/feature/automix-core-v2` @ 20afd89c. LOCAL ONLY (not pushed, no PR, no CodeRabbit).

| commit | what |
|---|---|
| 59cab970 | test: opt-in live timing harness (`PlaylistLoadTimingTest`, `AURIS_LIVE=1` / `AURIS_FIXTURES`) |
| 54c3c395 | perf(innertube): read playlist continuation pages from their own item list (H2) |
| 4ad110a1 | perf(app): ask for the next page as soon as its token is read (H3) |
| 26b1b29a | perf(spotify): remember track matches for playlist pages too (H4) |

**Hypothesis outcomes**
- H1 (serial chain is the floor): confirmed. On desktop the network is 90–97% of each page. Kept: one request in flight at a time, no synthesised tokens, no parallel pages.
- H2 (redundant whole-tree walks): confirmed. Parse goes from 6.4–15.9 ms/page to 2.4–2.8 ms/page (warm JVM, 4 recorded pages, 3 runs). Rows and tokens match the old walk exactly.
- H3 (loop waits on Main and on a fixed delay): confirmed with a regression test that went red on the serial shape (2,650 ms) and green on the pipelined one (2,100 ms, the 5 × RTT + one page of work floor). Max in-flight stays 1. Pages that land during a stall publish together.
- H4 (Spotify): confirmed. Matching costs 118–121 s per 1,000 rows live, and a reopen did all of it again. Now a reopen costs 0 searches and the rows are matched in the first publish. A first open is still bound by the search rate (6 in flight, left alone).
- H5 (ticket 01): neutral on speed for the old token shape; measured. **No dependency on 01**, and the branch merges cleanly with it. Once 01 lands, the new continuation parser picks up its `commandExecutorCommand` handling, because it reads tokens through `continuationToken`. Without 01, v2 truncates (does not slow) playlists whose pages use the wrapped token.

**Not fixed, flagged**
- `BitChordApp` reads `detailStack` at its top level (MainActivity.kt ~1024–1026), so every publish of a detail page recomposes the app root: once per playlist page, and once per matched row on a first-open Spotify page (~9/s at the measured search rate, conflated to frames). Narrowing that read is a wide refactor of a 7,000-line composable. Worth its own ticket, with a recomposition probe.
- Device numbers are unmeasured. The only emulator (emulator-5554) had another session's build of `com.music.bitchord` in the foreground, so I left it alone. ART runs the H2 tree walk and the H3 Main work several times slower than desktop HotSpot, so the device savings should be larger than the desktop ones, but that is not measured.
- Local, imported and downloaded playlists: one publish from memory or a snapshot. Nothing to fix.
- No visible behaviour change, so no mock-up was needed.

**Build/tests:** `:app:assembleProdDebug -Pbitchord.target=linux` ✅. `:app:testProdDebugUnitTest`: 1,425 tests, 15 failed, all of them the known LocaleStringsTest locales. `:shared:jvmTest`: 196 tests, 0 failed, 3 skipped (the opt-in live/fixture cases).

#### Draft PR body

> **perf: playlists finish loading sooner (YouTube Music pages, Spotify reopen)**
>
> Opening a long playlist showed the first songs quickly, and then the rest trickled in. Measured on all three playlist kinds with a new opt-in harness (`PlaylistLoadTimingTest`; skipped unless `AURIS_LIVE=1`, so CI never touches the network):
>
> - **YouTube Music playlists**: 100 rows per page, each page's token inside the page before it, 350–550 ms per round trip. A 500-track list was 5 requests and 2.4–2.7 s on desktop. Two things added to each page on top of the round trip:
>   - Every continuation page went through the first-page parser, which walked the ~950 KB response about 12 times looking for a header, library state and description that a continuation never has. Now read from its own item list: **6.4–15.9 → 2.4–2.8 ms/page** (warm JVM), with rows identical to before.
>   - The next request waited for Main to merge and publish the previous page, and the first one waited a fixed 150 ms. Now the next page is requested the moment its token is known, still one request at a time. The 150 ms holds only the first publish, and pages that arrive during a stall publish together. Modelled with 5 pages at 400 ms RTT and 100 ms of Main work: **2,650 → 2,100 ms** (the floor).
> - **Spotify playlists opened as pages**: every row is a YouTube search (6 at a time, about 2 minutes per 1,000 rows), and every reopen searched again. Matches are now remembered for the session, shared with Home, bounded, and keyed by the source setup. A reopened 500-track playlist goes from **~60 s and 500 searches to 0**, matched in the first publish.
> - **Local, imported and downloaded playlists**: already a single publish; unchanged.
>
> Root causes: per-page parse work and a request loop serialised behind Main, on top of a chain that is inherently serial; and no match cache on the Spotify page path.
>
> ### Performance
> - Continuation parse: 6.4–15.9 → 2.4–2.8 ms/page (desktop JVM). Device unmeasured.
> - Continuation loop: per-page client work and the 150 ms head start are off the critical path. Requests in flight stay at 1.
> - Spotify reopen: 500 searches → 0; ~500 publishes → 1.
> - Found, not fixed (follow-up): the app root recomposes on every detail-page publish (`BitChordApp` reads `detailStack` at its top level).
>
> ### Tests
> - `PlaylistContinuationTest`: the new parser against the old walk, the last page, and pages it must step aside for.
> - `FollowContinuationsTest`: round-trip floor, one request in flight, batching under a stall, first-screen hold, stop and failure.
> - `SpotifyMatchCacheTest`: setup-keyed lookups, LRU, no blank ids.
> - Build ✅. Unit tests: only the known LocaleStringsTest failures.
>
> No visible UI change. No dependency on ticket 01; merges cleanly with it.
