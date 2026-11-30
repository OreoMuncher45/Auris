# 04 — Cache survives updates/offline; Remove from history

Status: done-local (not pushed; awaiting OK to push and open PR)
Type: task
Branch: `feat/v4-04-cache-history`

Upstream: `c33e7fd7` keep cached songs across updates and offline, plus download/remove actions · `915d001b` complete #alt copy online · `76ce8124` probe range full-size · `b1353d0d`..`1bfc7719` Remove from history via feedbackToken (v2 has partial token plumbing).
The new menu items/actions are UI: mock-up first.

## Comments

### 2026-11-17 — implementation agent

**Status:** done-local. Branch `feat/v4-04-cache-history`, head `0db510f8`, based on `origin/feature/automix-core-v2` @ `acd8562d`. **Not pushed, no PR, no CodeRabbit** (local-only instruction). v2 has since moved one commit (`bff85212`, UI 08 #41). Rebase onto it before pushing. Against the merge base the branch touches only its own files.

Mock-ups (4 panels: History menu, animated removal success/failure, Remove from cache, Cached songs folder) approved by the user 2026-11-17, including leaving out upstream's per-row download button and multi-select.

Build: `:app:assembleProdDebug` passes (the plain `assembleDebug` task is ambiguous with two flavours). Building on macOS needs `-Pbitchord.target=linux`, because the desktop module refuses macOS at configuration time, plus `sdk.dir` in an untracked `local.properties`.
Tests: app `testProdDebugUnitTest`: 1412 run, 15 failed, all `LocaleStringsTest` (pre-existing; the missing keys don't include this ticket's, which were ported with upstream's translations for all 15 locales). `GeniusTest` passed this run. `:shared:jvmTest`: 189 run, 0 failed. New: `CachedContainerTest` (5), `HistoryRemovalTokenTest` (3).
`BANNER.png` and `LOGO.png` show as modified in this worktree from checkout time. They aren't part of the ticket and are kept out of every commit.

Commits:
1. `f0477d79` fix(cache): keep complete cached songs through network failures and offline
2. `55b4b3d5` fix(cache): play a complete #alt2 copy online when nothing outranks YouTube
3. `ef754bcc` fix(stream): stop the probe's range overflowing on hosts with no range cap
4. `041e2923` feat(cache): Remove from cache, Download all from the cache, and Partial rows
5. `7055cc36` feat(history): Remove from history, via the row's own feedback token
6. `1d5ccbd1` perf(detail): key track rows by the track, not their position (found in passing)
7. `0db510f8` feat(cache): animate a row leaving the Cached songs folder

#### Draft PR body (for when pushing is approved)

Title: `feat(v4-04): cache survives offline, Remove from cache/history (BitChord upstream)`

Base: `OreoMuncher45/Auris` `feature/automix-core-v2`

---

Ports the BitChord upstream cache and history fixes into v2 for the v4.0 draft.

**Upstream commits**

| Upstream | Outcome | Notes |
|---|---|---|
| `c33e7fd7` keep cached songs across updates and offline; download/remove actions | **Adapted** (split into 3 commits) | v2 already had the move to `noBackupFilesDir`, no wipe on update, and `CACHE_FORMAT`; those were kept as they are. Ported: network-fault recovery keeps complete entries, the offline complete-sibling lookup, the Partial label, Remove from cache, and download straight from the cache's complete copy (container sniffed from its bytes) with a network-failure fallback. Offline is read from `AppSettings.effectiveOffline` (callback-maintained), not a binder call per open. **Skipped:** the per-row download button and multi-select (upstream's `LocalFolder` screen doesn't exist in v2, and the button costs two StateFlow collectors per visible row). Download all lives in the folder's existing ⋯ sheet instead. |
| `915d001b` complete #alt copy online | **Adapted** | v2's bucket is `#alt2`. A complete YouTube/JioSaavn sibling is used online when nothing outranks YouTube. |
| `76ce8124` probe range full-size; single upload ask | **Adapted / partly skipped** | Range half ported: v2 had the same overflow when `rangeBytesFor` returns `Long.MAX_VALUE`. Upload-retry half skipped: v2 has no such retry path. |
| `b1353d0d` `f37d5229` `5343ad14` `9a519785` `ed294247` `03ca116f` `ce7a04e3` `0190015a` `21fe2bff` `8f4c4aa2` `1bfc7719` Remove from history | **Adapted** as one commit, ending at `1bfc7719` | Token read only from the DELETE menu item. Also checks `feedbackResponses[].isProcessed`, since YouTube refuses with HTTP 200 and upstream would report that as success. The list is untouched until success; the history cache (v2's per-listener snapshot) is updated only after success. On failure the row pulses once and a toast says so. |

**Behaviour**
- Song menu: **Remove from history** (History screen only, rows with a token) and **Remove from cache** (only while the cache holds the track; one off-main lookup per menu).
- Cached songs folder: **Download all** in the ⋯ sheet saves the cache's own copies from disk, with no network needed, and passes Wi-Fi only because no data is spent. Rows that are only partly cached say **Partial**. A removed row fades out and the rows below slide up.
- Offline: complete cached songs survive network-fault recovery, and play from a sibling key when a settings change moved their preferred key.

**Performance**

Measured with a Robolectric harness that counts recompose scopes entered and disposed via `CompositionObserver` across the root and every lazy-item subcomposition. The scenario is a 40-row list with one row removed, all animation frames included.

| Change | Scopes entered | Scopes disposed |
|---|---|---|
| History removal: v2 HistoryScreen → this branch (with the new animation) | 383 → 244 (−36%) | 51 → 51 |
| Cached songs page removal: v2 DetailScreen → stable keys (`1d5ccbd1`) | 324 → 162 (−50%) | 196 → 49 (−75%) |
| Adding the folder's removal motion (`0db510f8`) | 162 → 169 (+7 total over the whole animation, none per frame) | 49 → 50 |

- Found in passing: DetailScreen keyed rows by `"${index}_${videoId}"`, so a removal rebuilt every row below it on every release, playlist and folder page. Fixed in its own commit (`1d5ccbd1`).
- Motion runs through `LazyItemScope.animateItem` (layer alpha plus placement offset, no relayout per frame) with constant specs. The failure pulse is an `Animatable` read inside `graphicsLayer {}` on that one row only.
- Row click lambdas read the list and index at tap time, so rows that only moved skip recomposition.
- Removed vs upstream: the Wi-Fi-only waiver for a cache copy is a set lookup on the enqueue path. Upstream scanned the cache index and read a file header per track there, under the queue lock on the main thread. The real check runs on IO in `prepare()`.
- Offline sibling lookup: an in-memory span check runs first, and offline status comes from a callback flow (no `ConnectivityManager` binder call per open as upstream had).
- **Unmeasured:** on-device frame time (`dumpsys gfxinfo`) for the History and Cached songs removal, which needs a signed-in account and network-cached songs. Battery/wakeups: no new work is scheduled (no timers, no wakelocks); the cache copy-out is one 64 KiB buffer per download on IO.

**Tests**
- New: `CachedContainerTest` (container sniffing; manifests refused), `HistoryRemovalTokenTest` (only the DELETE item's token is taken).
- App unit tests: only the known pre-existing `LocaleStringsTest` failures (15 locales). The new strings ship with upstream's translations for every locale.
