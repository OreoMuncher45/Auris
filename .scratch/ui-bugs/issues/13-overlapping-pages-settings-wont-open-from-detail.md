# 13 — Overlapping pages: Settings won't open from an album/playlist, or opens over the whole app

Status: done
Release: v4 (not the v3.2 draft)
Type: bug
Source: user report (2026-11-19). A known issue that was left unfixed earlier as "niche, random"; it still happens.
Platform: mobile (Android)

## Report

"Overlapping pages have not been fixed. Niche issue, randomly happens. It still happens."

Repro from the report:

1. Open a playlist or album (a detail page).
2. Tap your account (avatar), then Settings.
3. One of two things happens:
   - **Settings doesn't open at all.** You have to go back out of the playlist/album first.
   - **Settings opens on top of the whole app** (overlapping), and while it's open, scrolling in Settings doesn't unfold/collapse the mini player the way scrolling does on other pages.

## Likely area (to confirm)

- More than one navigation layer: detail pages (album/playlist) pushed on top of a tab, an account sheet, and Settings as another overlay or route. Opening Settings from inside a detail page either gets swallowed (the route is pushed under the detail overlay, or ignored because a sheet is dismissing) or ends up in a different host than normal pages, so the mini player's scroll connection isn't wired to it.
- "Randomly" suggests a race, e.g. navigation fired while the account sheet's dismiss animation is still running, or state left over from a previous back gesture.

## Expected

- Settings opens every time, from any page, including album/playlist detail.
- It opens in the same place and the same way as when it's opened from a tab root (one consistent page stack, no overlapping layers).
- Back from Settings returns to the album/playlist you were on.
- Scrolling in Settings collapses/expands the mini player like every other page.
- Look for other pages with the same overlap (any page opened from the account sheet, or from detail pages) and fix them the same way.

## Constraints

- Find and fix the root cause. No delays or retries papering over a race.
- A test that reproduces it first (e.g. a navigation state test, or a Robolectric/Compose test opening Settings from a detail page and during the sheet's dismiss).
- Pure bug fix: no mock-up needed unless the fix changes how a page looks or animates. If it does, mock-up first.
- Performance: no extra recomposition of the page stack. Measure anything that touches the nav host or the mini-player scroll connection.
- No icon changes. Don't touch ticket 12's menu work beyond what's needed (it's migrating menus and sheets in parallel); rebase if it merges first.

## Comments

### 2026-11-19 — fix (PR https://github.com/OreoMuncher45/Auris/pull/53, branch `fix/ui-13-overlapping-pages`)

Root cause (two flaws in one model: `rootPageKey` picks the page on top from a fixed order of flags, not a stack):
1. **Race.** `LaunchedEffect(detail) { showSettings = false }` re-ran on every new copy of the open `DetailPage` (more tracks, like statuses, downloads, matched rows), not only on a push. Settings closed the moment after it opened, or reversed its slide and faded out over the album: the "overlap". The timing depended on the network, which is why it looked random.
2. **Precedence.** History, Flow, Quick picks, Continue listening, the Library grid and Spotify's Home page all show the account button but ranked above Settings, so Settings didn't appear until Back closed them. Spotify-from-Settings was gated on `detail == null`, and Replay from Settings never opened. Settings closed by a push left its sub-pages and category set, so an album opened from the player stayed under the equalizer.

Change: Settings closes only when the stack gets deeper (`snapshotFlow` on its size). `RootNav.closeSettings()` closes Settings with its category and pages. Settings now ranks above every page it opens from, and its own pages rank above it. The top bar's title and Back, and the page back handlers, follow `pageKey`. No look, animation or icon changes.

Tests: `SettingsOverDetailTest` renders the real `BitChordApp` (4 of its 5 cases fail on the base code and pass now) and `RootPageKeyTest` covers the new order. Perf: publishes to an open page cost the same (root 5 / slot 6 / detail 6 / 1253 scope runs over 5 publishes); with Settings open they drop from 1859 to 744. Frame timing is unmeasured.

Not reproduced: Settings not folding the mini player. Settings is always inside the fold's scroll connection. Candidate: with the folding nav bar, nothing pushed over the Search tab folds (`navBarFolded`). Changing that needs a mock-up.

Not ported: the root still recomposes once per detail publish. That's already fixed on the local v4 branch (c2e0a803, v4-08), which also rewrites this effect, so expect a small conflict there.

Review round 1 (eed2a140): History, Flow, Quick picks and Continue listening now give way to a page pushed after them. The search icon closes Spotify's Home page. The audiobook, audiobook list, Apple podcast and Genres back handlers are gated by `pageKey`.
Follow-up, not in this PR: Replay, an audiobook and an Apple podcast page still rank above any release page. A page pushed while one of them is open (from the player, or over Settings opened on one) stays hidden until Back. This was already the case before this PR. The fix is to record the stack depth each was opened at.

Follow-ups (PR https://github.com/OreoMuncher45/Auris/pull/56, branch `fix/ui-13-followups`):
- Replay, the audiobook list, an audiobook and an Apple podcast record the stack depth they were opened at (in their setters, saved in `RootNav`) and rank above release pages only down to that depth. A page pushed after them now comes up on top, and Back returns to them.
- Perf: ported v4's `c2e0a803`. The root no longer recomposes per detail publish: 5 appended pages, root 5 → 0, scope runs 1253 → 968.
- Search-tab fold (folding nav): mock-up shown, waiting for approval. Proposal: search mode and the fold hold only on the Search page itself.
- PR #56 merged as 064a5408bc489e33cff6667375011c907108c0bd after CodeRabbit review rounds:
  - depths read from the view model's StateFlow;
  - every open records the depth;
  - saver restore guarded for 18-entry lists;
  - top-bar scroll state and status-bar glyphs keyed on the page on screen.
- Search-tab fold: implemented and committed locally on `fix/ui-13-search-fold` (0bf6d61c), not pushed. A full-app test fails on base and passes with the fix. Waiting on mock-up approval: the maintainer's, or confirmation that the user's approval counts.
- Search-tab fold: the user approved the mock-up. PR https://github.com/OreoMuncher45/Auris/pull/64 (`fix/ui-13-search-fold`). The search form is shown only on the Search page itself, so pages opened over the tab fold and Back returns to the results.
- Perf fixes found while measuring it, as separate commits:
  - `listPadding` read the bars' height in the root, which recomposed the root on every frame of a fold or the mini player arriving. It's now lazy: root 17 → 2.
  - The folding bar read the search animation's value in composition. It now uses a derived state: FoldingTabBar runs 23 → 4.
  - Overall: 3264 → 2678 scope runs.
- PR #64 merged as 25d0f3811fa26b3e1b653072276717cd5e8dfd0b. A CodeRabbit round also ended keyboard mode when a page opens over Search. Back from Settings opened on a tab root still goes to Home, as it does on every tab; Search wasn't made an exception.
- Ticket 13 done. Merged: #53, #56, #64. Nothing left open.
