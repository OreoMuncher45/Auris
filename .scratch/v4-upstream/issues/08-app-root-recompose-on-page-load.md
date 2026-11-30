# 08 — The app root recomposes on every playlist page arrival

Status: ready-for-agent
Type: task (perf)
Branch: `perf/v4-08-root-recompose`
Source: found by ticket 07 (2026-11-17)

## Problem
`BitChordApp` (`MainActivity.kt`, around line 1024) reads the open detail page's state directly. Every playlist page that arrives therefore recomposes the whole app root, about 9 times a second while a Spotify playlist is matching for the first time. Each of those recomposes runs the 7,000-line root composable's body and invalidates whatever reads from it.

## Goal
Only the detail screen, and only the rows that changed, recompose when a page arrives. The root is untouched.
- Push the state read down into the detail screen: pass a `State`/lambda/`StateFlow` instead of the value, or use `derivedStateOf` for anything the root truly needs, such as a title or a count.
- Measure recomposition counts at the root and on the detail screen, before and after, with the Robolectric recomposition probe from building-auris-on-macos.md, plus frame time if an emulator is free.
- Fix other root-level reads with the same pattern if they're found in passing, as separate commits.
- No visible change is expected. If one turns out to be needed, it needs a mock-up first.

## Comments

### 2026-11-17 — probe, fixes, numbers, draft PR body

Branch `perf/v4-08-root-recompose`, 2 commits on `origin/feature/automix-core-v2` @ 20afd89c. LOCAL ONLY (not pushed, no PR, no CodeRabbit). Based on v2, not on ticket 07. A test merge of `perf/v4-07-playlist-loading` (throwaway worktree, since removed) is clean, with no conflicts because 07 doesn't touch `MainActivity.kt`. The probe and 07's `FollowContinuationsTest` pass on the merged tree, with the same numbers.

| commit | what |
|---|---|
| ee6b38ca | perf(app): stop the app root recomposing on every detail-page publish (+ the probe) |
| 26adc82a | perf(app): stop party heartbeats recomposing the app root (+ probe case) |

**Feedback loop.** `app/src/test/java/com/music/bitchord/RootRecomposeOnPageAppendTest.kt` renders the real `BitChordApp` under Robolectric. `BitChordApp` is now `internal` for this test only. A playlist is open, and the test publishes to `MainViewModel._detailStack` the way `fillIn` and the Spotify matcher do, one frame apart. It counts the restart scopes that actually run, using `Recomposer.observe` + `setObserver`: the root (BitChordApp's own scope), the `RootPage` slot, `DetailScreen`, and the total across every composition, rows included.
`./gradlew :app:testProdDebugUnitTest -Pbitchord.target=linux --tests '*RootRecomposeOnPageAppendTest*' -i` prints `PROBE v4-08 …` lines.

**Probe gotcha (worth knowing for the memory note).** In Compose 1.10.5, a scope that was invalidated only by derived states whose values did not change still gets `onScopeEnter`, a replay of its reads, and `onScopeExit` (`ComposerImpl.recomposeToGroupEnd` → `rereadTrackedInstances`). Its body never runs. A naive counter reports that as a recomposition. The probe tells the two apart by the call site: a run enters from `ComposerImpl.enterRecomposeScope`, a re-read straight from `recomposeToGroupEnd`. Re-reads are printed separately and are not counted.

**Numbers** (deterministic; 3 runs each, identical):

| case | root runs | detail screen | RootPage slot | scopes run per publish |
|---|---|---|---|---|
| 5 appended 100-row pages, before | 5 (1/page) | 6 | 6 | 249.6 |
| 5 appended 100-row pages, after | **0** | 6 | 6 | **193.6** (−22%) |
| 10 rows matched in place, before | 10 (1/match) | 11 | 11 | 267.6 |
| 10 rows matched in place, after | **0** | 11 | 11 | **211.6** (−21%) |
| 9 party heartbeats (state/pong/members), before | 9 | 0 | 9 | 52.0 |
| 9 party heartbeats, after | **0** | 0 | 0 | **0.0** |

The detail screen still recomposes once per publish, as it must. Only the root and what hangs off it drop out. Frame time on device is unmeasured: no free emulator was used.

**What changed**
1. Detail stack. The root read `detailStack` at its top level. It now reads the open page through `derivedStateOf(DetailHeadPolicy)`, which changes only when browse id, title, type or artwork change. Those are the only fields the root reads; I checked every use. The stack's ids come through a structural `derivedStateOf`. `RootPage` already read `detailStackState` itself, so the songs still reach the page. The two effects that need the live page read `detailStackState.value` when they run. `LaunchedEffect(detail)`, which closes Settings when a page is pushed, was keyed on the whole page, so it fired on every publish. It is now a `snapshotFlow` over the same value, so it still fires on every publish and behaviour is identical.
2. Party state. The root collected `ListenTogether.state` whole. That state is republished on every pong (15 s), every server `state` heartbeat and every `members` frame (`lastSeenMs`). The root now reads it through `derivedStateOf(PartyHeadPolicy)`: in party, lock, AutoPlay, the current track's id and who started it, and each member's id and name.

No visible change, so no mock-up was needed.

**Found, not fixed (flagged)**
- **Latent quirk, preserved on purpose:** with Settings open over a detail page that is still loading, the next page that arrives closes Settings. That happened before this change too (the effect was keyed on the whole page). Fixing it would be a behaviour change, so it is left for a decision.
- `Downloads.saved` is read at the root: Quick Picks offline, `downloadedReleases`, the local-page reload effect, and a menu row. So every file a batch download saves recomposes the root, about one every second or two during a playlist download. Narrowing it means moving three computations out of the root, which is more than a minimal diff. Worth its own ticket.
- `viewModel.home` is read at the root (`homeWithFlowState`, `radioSeeds`), so each Home load or refresh recomposes it. That's a few times per load and the root genuinely derives the Home pages' inputs from it. Left alone.
- `lyricsProviderStates` is read at the root and handed to `NowPlayingScreen`: a short burst per track while providers answer. Left alone; changing it touches the player's signature.
- Player reads were already narrowed per field (`PlayerReads` derived states, deferred `PlaybackPosition`). Nothing to do.

**Build/tests:** `:app:assembleProdDebug -Pbitchord.target=linux` ✅. `:app:testProdDebugUnitTest`: 1,419 tests, 15 failed, all of them the known LocaleStringsTest locales. `:shared:jvmTest`: 189 tests, 0 failed.

#### Draft PR body

> **perf: playlist pages and party heartbeats no longer recompose the app root**
>
> `BitChordApp` is the ~8,000-line root composable. It read two fast-changing states whole at its top level, so every change to either re-ran the entire root body:
>
> - **The detail stack.** Every playlist page that arrives (100 rows each) and every row a Spotify page matches publishes a new `DetailPage`. That's several times a second while a Spotify playlist matches for the first time. The root only uses the open page's id, title, type and artwork, and now reads it through a derived state that changes only when those do. The songs reach the page through `RootPage`, which already read the stack itself.
> - **The Listen Together state.** In a party it is republished for every server heartbeat, pong and members frame. The root only uses the membership, the lock and who started the current track, and now reads it the same way.
>
> No visible change. The Settings-closing effect still fires on every publish of the open page, as before.
>
> ### Performance
> Measured with a new Robolectric probe that renders the real `BitChordApp` and counts the restart scopes that actually run:
>
> | | root runs | scopes run per publish |
> |---|---|---|
> | 5 appended playlist pages | 5 → **0** | 249.6 → **193.6** |
> | 10 Spotify rows matched | 10 → **0** | 267.6 → **211.6** |
> | 9 party heartbeats | 9 → **0** | 52.0 → **0.0** |
>
> The detail screen still recomposes once per publish, as it must. Device frame time unmeasured.
>
> Found, not fixed: `Downloads.saved` is read at the root (one root recompose per file saved during a batch download). Follow-up.
>
> ### Tests
> - `RootRecomposeOnPageAppendTest`: asserts zero root recompositions on a page append, an in-place row match and a party heartbeat, and that the detail screen still sees every publish. Re-reads of unchanged derived states (Compose reports them through `onScopeEnter` without running the scope) are excluded.
> - Build ✅. Unit tests: only the known LocaleStringsTest failures.
>
> Merges cleanly with the playlist-loading branch (ticket 07).
