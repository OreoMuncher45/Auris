# 09 — The app root recomposes on every file a batch download saves

Status: done (local, in feat/v4)
Type: task (perf, battery)
Branch: `perf/v4-09-download-recompose`, based on the local combined branch `feat/v4`
Source: found by ticket 08 (2026-11-17), opened by the user 2026-11-19

## Problem
`BitChordApp` (`MainActivity.kt`) reads `Downloads.saved` whole at its top level, in four places: Quick Picks offline, `downloadedReleases`, the local-page reload effect, and a menu row. So every file a batch download saves recomposes the whole ~8,000-line root, about once every second or two for a whole playlist download. Each of those recomposes runs the root composable's body and invalidates whatever reads from it. That costs frames and battery during long downloads.

## Goal
Saving a file recomposes only what actually shows download state. The root is untouched.
- Move the three computations (Quick Picks offline, `downloadedReleases`, the local-page reload effect) and the menu row's read out of the root body. Push them down to their consumers, or use `derivedStateOf` / `snapshotFlow` for what the root really needs.
- Extend ticket 08's `RootRecomposeOnPageAppendTest` (or add a sibling test) asserting zero root recompositions for N saved files, and check that the consumers still see every save.
- Measure root and consumer recomposition counts before and after with the Robolectric probe. Measure frame time only if `perf35` is free, and kill it after each pass.
- Behaviour must stay identical: offline Quick Picks, downloaded releases, the local page refresh and the menu row all update as they do now.
- No visible change is expected. If one turns out to be needed, it needs a mock-up first.

Note: UI 13 (`fix/ui-13-overlapping-pages`, separate thread) is changing the `LaunchedEffect(detail)` that closes Settings in `MainActivity.kt`. Stay clear of it.

## Comments

### 2026-11-19 — fix, probe, numbers, draft PR body

Branch `perf/v4-09-download-recompose`, 3 commits on `feat/v4` @ 8e3e3156 (head 7cd37669). LOCAL ONLY (not pushed, no PR, no CodeRabbit). It sits directly on `feat/v4` (merge-base = feat/v4 tip), so it rebases or fast-forwards cleanly. UI 13's `LaunchedEffect(detail)` is untouched.

| commit | what |
|---|---|
| ce1280d2 | fix(downloads): write a save's metadata before announcing the file |
| df09b722 | perf(app): stop saved downloads recomposing the app root (+ 3 probe cases) |
| 7cd37669 | perf(ui): redraw only the downloading episode's download button (found in passing, + its own probe) |

**What changed**
1. `BitChordApp` keeps `Downloads.saved` as a `State` it never reads. Quick Picks (`quickPicksSongsState`) and `downloadedReleasesState` are `derivedStateOf`s that the Quick Picks and Library pages read through `PageInputs`. The local-page reload is `LaunchedEffect(savedCollections, detail?.browseId) { snapshotFlow { saved }.collect { … } }`, so it still runs once per change of the record and once per key change. The menu's upgrade row reads a per-track derived `onDisk`. (It was already inside `songMenuBody`'s own scope, not the root's, but it recomposed the open menu on every save.)
2. **Latent race, fixed (needed for identical behaviour):** `Downloads.record` wrote `_saved` before `_savedMetadata`. Consumers react to `saved` and read rows from the metadata, so a collector that ran between the two writes missed the newest file. The old code's one-frame delay (effect restart on recompose) mostly hid this. With the snapshotFlow effect, the probe caught it: the last file of a batch was missing from the open Downloads page. Metadata is now written first, in `record` and in `init`'s merge.
3. Test seam: `BitChordApp(nav = …, sheets = …)` defaulted params, and `TAB_LIBRARY` is now `internal`, so the probe can open a page.
4. In passing: `MediaDownloadButton` (one per podcast episode or audiobook chapter) read `Downloads.active` and `saved` whole, so every button recomposed on every progress tick of any download. It now reads its own entry through `derivedStateOf`.

**Probe.** `RootRecomposeOnPageAppendTest` gains 3 cases. Files are saved through `Downloads.remember` (the real record path: generation bump, cache patch, real files on disk) one frame apart, with the consumer page open. Each case asserts root = 0 and that the consumer saw every save: Quick Picks runs ≥ saves and the newest row is on screen; Library runs ≥ saves; and a Downloads-page snapshot exists for every save's count. The probe now also names runs by the composable frame that opened the restart group (`runsByFunction`), because sharedUi/K2 lambdas compile to anonymous `$$Lambda` classes the block-name match can't see. The ticket 08 numbers are unchanged.

Gotcha: writing the `Downloads` flows directly (not through `remember`) leaves `listingGeneration` alone, so the Downloads page reload serves a stale memoised listing. That made the baseline look cheaper than it is. Use the real path.

**Numbers** (Robolectric probe, 3 runs each. After numbers identical run to run. Quick Picks baseline 1597–1611):

| case | root runs | consumer runs | scopes run total |
|---|---|---|---|
| 8 saves, Quick Picks offline, before | 8 | Quick Picks 8 | 1597–1611 |
| 8 saves, Quick Picks offline, after | **0** | Quick Picks 8 | **864** (−46%) |
| 7 saves, Library On Device shelf, before | 7 | Library 7 | 525 |
| 7 saves, Library On Device shelf, after | **0** | Library 7 | **147** (−72%) |
| 8 saves, Downloads page open, before | 8 | page retaken 8/8 | 1978 |
| 8 saves, Downloads page open, after | **0** | page retaken 8/8 | **1730** (−13%) |
| 20 episode buttons, 1 download (32 publishes), before | – | button runs 640 | – |
| 20 episode buttons, 1 download, after | – | button runs **32** | – |

The root fix without the ordering fix fails the Downloads-page case (save 8 never retaken). The ordering fix alone changes no counts. Frame time on device: unmeasured, `perf35` not used.

**Found, not fixed (flagged)**
- `SongActionsSheet.DownloadRow`, `PodcastEpisodeSheet` and `BrowseActionsSheet`'s download row still collect `active`/`saved` whole. Each is one open sheet, so it costs at most one sheet recompose per tick while it's open. Small.
- Offline Home's Quick Picks row (`homeWithFlowState`) reads `Downloads.snapshotSongs()` without depending on `saved`, so it doesn't update when a file is saved while offline. That's pre-existing; changing it would be a behaviour change.

**Build/tests:** `:app:assembleProdDebug -Pbitchord.target=linux` ✅. `:app:testProdDebugUnitTest`: 1,497 tests, 15 failed, all known LocaleStringsTest locales. `:shared:allTests`: 434 tests, 0 failed.

#### Draft PR body

> **perf: saved downloads no longer recompose the app root**
>
> `BitChordApp`, the ~8,000-line root composable, read `Downloads.saved` at its top level for Quick Picks offline, the Library's downloaded releases and the Downloads page reload. Every file a batch download saved (one every second or two) re-ran the entire root body.
>
> - The root holds the record as a `State` and never reads it. Quick Picks and the downloaded releases are derived states read by their own pages. The Downloads page reload collects the record with `snapshotFlow`, so it still runs once per save. The track menu's upgrade row reads a per-track derived value.
> - **Fix:** `Downloads.record` announced a new file before writing its metadata, so a reaction that ran in between missed the newest row. The metadata is now written first. Without this, the last file of a batch could be missing from the open Downloads page.
> - **Found in passing:** each podcast episode's and audiobook chapter's download button read the whole download queue, so every button recomposed on every progress step of any download. Each button now reads only its own entry.
>
> No visible change.
>
> ### Performance
> Robolectric probe rendering the real `BitChordApp`, files saved through `Downloads` one frame apart:
>
> | | root runs | consumer | scopes run |
> |---|---|---|---|
> | 8 saves, Quick Picks offline | 8 → **0** | 8 → 8 | ~1600 → **864** |
> | 7 saves, Library | 7 → **0** | 7 → 7 | 525 → **147** |
> | 8 saves, Downloads page open | 8 → **0** | every save retaken | 1978 → **1730** |
> | 20 episode buttons, one download | – | 640 → **32** button runs | – |
>
> Device frame time unmeasured.
>
> ### Tests
> - `RootRecomposeOnPageAppendTest`: three new cases asserting zero root recompositions per saved file, and that Quick Picks, the Library and the Downloads page each see every save.
> - `MediaDownloadButtonRecomposeTest`: only the downloading episode's button recomposes.
> - Build ✅. Unit tests: only the known LocaleStringsTest failures. Shared tests ✅.
