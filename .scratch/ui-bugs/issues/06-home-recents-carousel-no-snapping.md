# 06 — Home "Recents" horizontal list stops mid-column; needs snapping

Status: resolved
Type: task
Source: user report (2026-11-17)
Platform: mobile (Android)

## Report

On the home screen, the "Recents" section is a horizontally scrolling grid (4 rows of track items arranged in columns). Swiping it scrolls freely and comes to rest wherever the fling ends, often halfway through a column. Both the left and right columns end up cut off: titles and artwork are clipped at the screen edges.

Reference: Zenith's equivalent section, which snaps cleanly.

## Expected

- Scrolling snaps so a column always settles aligned to the section's leading content edge (same inset as the "Recents" header).
- A fling advances by whole columns/pages, not to an arbitrary offset.
- The next column peeks in a little at the trailing edge, so it's still clear the list scrolls.
- The first column aligns to the leading inset at rest; the last column aligns sensibly at the end (no overscroll gap).

## Notes

- Likely fix: add snap behaviour to the horizontal list/pager, e.g. Compose `rememberSnapFlingBehavior` / `SnapLayoutInfoProvider`, a `PagerSnapHelper`/`LinearSnapHelper` for RecyclerView, or the platform equivalent for whatever renders this.
- Column width should be slightly less than the viewport (viewport minus leading inset minus peek), so one column plus a peek fits.
- Check the other horizontal rows on home ("Jump back in", album rows) for the same issue and apply consistent snapping if they also stop mid-card.
- Look at Zenith's behaviour during implementation (snap granularity, peek width, fling distance) and match it.

## Comments

- 2026-11-17, branch `fix/ui-06-recents-snapping` (commits 41b2d6fc, fc170a76, not pushed):
  - `ShelfRow` now uses a snap fling (`SnapPosition.Start`, measured from the 16dp content padding), so every Home shelf settles with an item on the heading's inset and the last item against the trailing inset. Dragging is unchanged; only the fling is replaced.
  - Recents' list view uses `ShelfSnap.OneItemPerFling`: one column per fling, nearest column on a slow release. Jump back in, album rows and Library shelves snap to the nearest card after a flick.
  - Sizes unchanged: column `min(0.88 × width, 400dp)`, 12dp gap, 15–17dp peek on phones.
  - Separate perf commit: Recents' columns are remembered instead of re-chunked on every recomposition.
  - Tests: `ShelfRowSnapInteractionTest` (Robolectric; runs on CI x86_64 only). Nothing was compiled or run locally (no JDK/SDK on this machine). Frame timing unmeasured.
  - Not done: artist page "Top songs" has the same free-scroll row (own `LazyRow` in `DetailScreen.kt`).
- 2026-11-17, rebased: the fix is now one commit, `1478e3bb`, on branch `fix/ui-06-recents-snapping`, based on `origin/feature/automix-core-v2` @ `43f608d0` (the build testers run). Not pushed; nothing committed to v2 itself. This replaces the main-based commits 41b2d6fc and fc170a76 in the entry above.
  - `fc170a76` (remember Recents' columns) was dropped: v2 already does this.
  - On v2, every horizontal carousel on Home goes through `ShelfRow` and snaps: Recents (one column per fling), the hero row, Quick Picks, ordinary shelves, and the Spotify catalogue's shelves. Library and Radio shelves also snap through `ShelfRow`.
  - Not changed: the Replay/Flow leading-cards row (ticket 07's area). Its call site is untouched; it inherits the default snap but fits on a phone (2 × 150dp + 14dp gap), so nothing moves. In Quick Picks, Replay+Flow are one leading item, so a fling steps from that pair to the first pick. The filter-chip row (`horizontalScroll` pills) and the shortcut grid (not scrollable) were left as they are.
  - Tests: `ShelfRowSnapInteractionTest` still matches v2's Robolectric setup and aarch64 exclusion; it runs on CI x86_64 only. Nothing was compiled or run locally (no JDK/SDK on this machine). Frame timing unmeasured.
- 2026-11-17: resolved by PR #37 (https://github.com/OreoMuncher45/Auris/pull/37), merged into `feature/automix-core-v2` as merge commit `5d3fd682`. Branch head `3a9227a1`: the fix `1478e3bb` plus a test-only fix, `3a9227a1`. CodeRabbit clean. CI: Backend and Desktop on Linux and Windows pass. Android fails only on the 16 known v2 failures (GeniusTest plus 15 LocaleStrings locales); all 5 `ShelfRowSnapInteractionTest` tests pass. Frame timing unmeasured; phone check is up to the testers.
