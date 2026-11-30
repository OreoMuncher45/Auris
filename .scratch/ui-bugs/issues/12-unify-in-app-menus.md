# 12 — Unify the in-app menus (one look, one implementation)

Status: ready-for-agent
Release: v4 (not the v3.2 draft)
Type: task
Source: maintainer (2026-11-17)
Platform: mobile (Android)

## Report

The in-app menus look different and are built differently from one another. The maintainer wants one look and one implementation, and expects that to make the app smoother and faster too.

A first survey of `origin/feature/automix-core-v2` @ 20afd89c (rough counts of non-test files):

- Anchored/pop-up menus: `GlassActionMenu` (Now Playing ⋯, with live glass from ticket 08), the held-menu morph (`HeldMenuGlass.kt`, `HeldMenuMorph.kt`), `FrostedSortMenu` (MainActivity), Material `DropdownMenu` (6 files), raw `Popup` (6), and context menus (7).
- Action sheets: `SongActionsSheet` (with its own `TintedSheet` and `neutralMenuPalette`), `BrowseActionsSheet`, `PodcastEpisodeSheet`, `PlaylistPickerSheet` and `FolderPickerSheet`.
- Settings and option sheets: `ModalBottomSheet` (7 files) and roughly 20 `*Sheet` composables, including Quality, DownloadQuality, HomeProvider, AutomixPerformance, Font, PlayerColors, HomeShelfOrder, Preset, JamesDsp, BlockedArtists and the ListenTogether sheets. Many have their own `SheetHeader` / `SheetHeading` / `SheetCollectionHeader` copies.
- `AlertDialog` (10 files).
- Desktop and Classipod have their own menus. They're out of scope unless sharing is trivial.

## Expected

- One menu system with a small number of variants (for example an anchored menu and a bottom sheet, sharing row, header, divider, colour and motion specs), so every menu in the app looks and moves the same way.
- Existing menus migrated onto it, so the duplicate headers, palettes and sheet wrappers go away.
- Smoother open/close and scrolling, and lower cost per open: measured.

## Reference: Zenith (maintainer, 2026-11-17)

Take inspiration from Zenith (github.com/rezapranata089-bit/Zenith, GPL-3.0, the same app #31 ported the unified mini/full player panel from). Study how it builds its menus and sheets (shared component, glass, motion, rows), and base the unified system on its approach, adapted to Auris. Credit Zenith in the PRs as #31 did.

## Constraints

- **Inventory and measure first.** List every menu or sheet, with its file, its trigger, what it's built on, its glass/blur technique and its open animation. Measure the cost of a representative few: open-to-first-frame, dropped frames during the open animation, recompositions and allocations per open.
- **Mock-up first.** The unified design (anchored menu, sheet and dialog variants) and the migration plan need approval before any code change.
- **Performance is the point.** Pick the cheapest technique that gets the look. Measure before and after on the same menus, or label results "unmeasured".
- **Keep ticket 08's behaviour:** live glass sampled only while open, the safe-area band and internal scrolling.
- **No icon changes.** Rows keep the icons they have today.
- Ship in reviewable stages: the shared component first, then migrations grouped by area. Each stage is its own PR.
- New strings: English only.

## Comments

### 2026-11-17 — inventory + baseline (stage 0, no code changes) on `refactor/ui-12-unified-menus` (base `origin/feature/automix-core-v2` @ 20afd89c)

**Inventory (Android).** 12 anchored menus, 31 sheets, 26 dialogs.
- **Anchored menus:** GlassActionMenu, HeldContextMenu (+ HeldMenuGlass/Morph), FrostedSortMenu, AccountProfileSelector, 4 M3 DropdownMenus (MainActivity:4423, LocalMusic:1624, Detail:1776, Detail:2376), AutomixMenu (an M3 DropdownMenu), and the quality-details raw `Popup`.
- **Sheets:**
  - 17 M3 `ModalBottomSheet` sites, plus TintedSheet for the song actions sheet.
  - PlayerDrawer: 5 users, plus a hand copy in LyricsOffsetSheet.
- **Dialogs:**
  - 13 M3 `AlertDialog`s.
  - 16 frosted cards: AlertScaffold plus 6 inline copies, one of them dead (AccountChannelDialog).
  - AudioPopupCard (Cast, AudioPipeline).
- **Duplicates:**
  - 3 artwork-header copies, 5 settings-header copies, 6 back-form headers, the ListenTogether SheetHeader.
  - 7 check-row versions; ActionRow and LoadingActionRow have drifted apart.
  - 4 sort menus built 4 ways.
  - Scrims at 0.10/0.28/0.30/0.32/0.4/0.48/0.5, corners at 4/14/16/22/26/28dp, 4 drag-handle sizes.
- **Zenith** (GPL-3.0, 0728897) was studied as a reference. It uses one panel modifier, one row (Menu/Sheet density), `IosMenuPopover` + `HeldContextMenu` for every menu, and an AlertScaffold-based alert. It has no M3 DropdownMenu, AlertDialog or Popup.

**Baseline.**
- Setup: Android 15 arm64 emulator, dev release (R8), 10 opens each, medians, gfxinfo per window.
- The emulator's GPU is translated GL, so the GPU side is inflated. Use only the UI-thread figures and the JVM probe figures for comparison.
- Columns below: UI ms on the first frame / UI frames over 16.7 ms in 600 ms / UI ms total. JVM figures are first-frame scopes and allocations.

| Menu | First-frame UI ms | UI frames over 16.7 ms | UI ms total | First-frame scopes (JVM) | First-frame alloc (JVM) |
|---|---|---|---|---|---|
| Song actions sheet | 39.7 | 7 | 292.7 | 136 | 3.8 MB |
| BrowseActionsSheet | 45.5 | 5 | 246.2 | – | – |
| Quality sheet | 41.1 | 5 | 236.1 | 74 | 3.3 MB |
| M3 DropdownMenu | 31.8 | 4 | 118.8 | 76 | 1.1 MB |
| M3 AlertDialog | 39.5 | 1 | 48.6 | – | – |
| GlassActionMenu | 3.9 | 0 | 19.7 | 182 | 0.82 MB |
| FrostedSortMenu | 2.9 | 0 | 6.3 | 22 | 0.26 MB |

- The window-based menus also re-compose on 3 frames of their open animation; the in-tree menus re-compose on none.
- The per-open cost is the window, not the rows.
- Not yet measured: a real-phone pass, and the live-glass GPU cost over a Canvas.

**Found in passing:**
- `reportMenuAnchor` recomposes PlayerPanelHost every frame the player moves.
- The held-menu corner morph never animates.
- The artist ⋮ dropdown is mis-anchored.
- The Automix menu's 4dp corners show behind its 16dp fill.
- The quality popup is offset in raw px, and its scale is read in composition.
- PlayerDrawer reads its animation in composition, and its exit never runs.
- The scrims of the sort and account menus ripple across the whole screen.
- The Update and Announcement dialogs have no Back handling.
- BrowseActionsSheet doesn't scroll.

**Mock-up and plan** were shown to the maintainer; waiting for approval. The plan has 6 stages:
1. Shared `ui/components/menu/` + the Now Playing ⋯ menu.
2. Song and release menus.
3. Anchored menus.
4. Library and picker sheets.
5. Settings sheets and dialogs, after ticket 11.
6. Player drawers.
- 2026-11-17, maintainer's answers:
  - The song row ⋮ becomes an anchored menu, the same as Now Playing ⋯. There is no song sheet any more.
  - The settings option pickers become a choice dialog: the frosted card with check rows.
  - Icons get one rendered size per variant: 20dp in menus, 22dp in sheets. The assets themselves don't change.
  - Where a tinted sheet remains, its tint is a palette gradient with no blur.
  - Still waiting on: approval of the plan as a whole, and whether the release ⋯ and podcast ⋯ menus also become anchored menus.
- 2026-11-18, the maintainer approved the plan, with the "anchored menu first" mock-up (page 4):
  - Every list of actions is an anchored menu: song row ⋮, release ⋯, podcast ⋯, Now Playing ⋯, hold menus, sorts, the profile switcher, artist ⋮, quality details, Automix chips, and the Settings option pickers (opened on their row; this replaces the choice dialog).
  - Sheets only for screens with typing, dragging or a full list (playlist/folder picker, download manager, reorder, sing, replay share, player colours, shelf order, fonts, JamesDsp, blocked artists, Listen Together, player drawers).
  - Dialogs only for confirmations and text input.
  - Branch fast-forwarded to V2 e88bad9a (ticket 10 merged).
- 2026-11-18, stage 1 PR opened: https://github.com/OreoMuncher45/Auris/pull/50 (ui/components/menu/ + Now Playing ⋯ on AnchoredMenu, exit spring, anchor read at layout; opt-in MenuOpenCostProbe). Waiting on CI and CodeRabbit.
- Stage 2 note (from CodeRabbit on #50): DownloadRow marks a failure as seen once it's composed, even if its row is scrolled out of view. This is older than the menu work. Decide in stage 2 whether "seen" should mean visible (it would need a cheap visibility signal, not a callback on every row).

- 2026-11-19 — Stage 1 (PR #50): V2 moved (PRs #51/#52 and the sflx fixes), so the PR conflicted in `app/build.gradle.kts` (both sides added arm-host test exclusions). V2 was merged in as `6c2fe898` with both sides kept. On the merged tree, all 1,448 unit tests pass, the menu tests included. The previously known Genius and locale failures are fixed on V2. Waiting on CI for the new head before merging.
- 2026-11-19, stage 1 merged: PR #50 is in V2 as 1075b3a1 (head 6c2fe898). All 5 checks pass. The first Android run failed once in V2's `SflxSearchMemoTest`. That's a race in `SflxSearchMemo.once`, where `flight.complete` runs before `flights.remove`, and it passed when re-run. CodeRabbit is clean with no open threads. Next is stage 2: song and release menus.
- 2026-11-19 — Stage 2 PR opened: https://github.com/OreoMuncher45/Auris/pull/54 (branch `refactor/ui-12-stage2-song-menus`, base V2 1075b3a1). The maintainer approved the stage 2 plan, including items 6–8.
  - What changed:
    - The song row ⋮, release ⋯ and podcast ⋮ open on AnchoredItemMenu. MenuOrigin records the button's position, and a MenuHeader title row sits on top.
    - The hold menu uses the shared parts. The corner morph, which never ran, was dropped; both corners are 22dp.
    - Rename opens TextValueAlert.
    - A download failure counts as seen only once at least half its row has been on screen.
    - Menus over a page get a 0.96 plate, or a 24dp frost when glass is on. This was found on the emulator: at 0.78 the rows behind showed through.
  - Fixed in passing: the artist ⋮ position, and the sort and account scrim ripple.
  - Emulator, song row ⋮, first-frame UI thread: 25.5 → 6.5 ms. UI sum: 90.9 → 19.0 ms. Frames over budget: 15 → 1 across 10 opens.
  - Probe allocation on the first frame: 3.8 → 0.55 MB.
  - Stage 3 note: the artist ⋮ is still the M3 DropdownMenu, now correctly placed.
- 2026-11-19 — Stage 2 merged: PR #54 is in V2 as 9d9ac246 (head 902bf65d). All 5 checks pass.
  - CodeRabbit raised one point: the release ⋯ bypassed openBrowseMenu, so it had no anchor. Fixed in 902bf65d; the thread is resolved and the re-review was clean.
  - Next is stage 3: the anchored menus. That covers the sorts, the profile switcher, artist ⋮ (still M3, now correctly placed), quality details and the Automix chips.
- 2026-11-19, stage 2 merged: PR #54 → 9d9ac246. In passing, PR #55 (the sflx memo race) merged → 67b942cd.
- 2026-11-19, stage 3 PR opened: https://github.com/OreoMuncher45/Auris/pull/59 (branch `refactor/ui-12-stage3-anchored-menus`, base V2 204984c2).
  - Menu primitives moved to sharedUi; MenuHost / LocalMenuHost added. The sorts, the account switcher, the artist ⋮, the Automix choices and the quality card are all on the shared menu.
  - Local Music sort, first-frame UI: 18.4 → 3.5 ms; total UI over the open: 81.7 → 17.8 ms.
  - Not seen on a device: the quality card, the Automix choices, and the account switcher with real profiles.

- 2026-11-19: maintainer: hold the menu work until it is all finished. Stages 3+ are stacked; their PRs may be opened and cleaned, but not merged until the final stage is done, then merged together in order. Stages 1–2 (#50, #54) stay merged.
- 2026-11-19 — The maintainer has put ticket 12 on hold for merging.
  - Stages 1 and 2 stay merged.
  - Stage 3 onward are stacked: stage 4 on `refactor/ui-12-stage3-anchored-menus`, and so on. Each gets a PR, clean CodeRabbit and green CI, but none is merged.
  - Rebase the stack on V2 when other PRs land.
  - Report back when the last stage is clean; all stages then merge together, in order.
  - #59 (stage 3) is open and must not be merged.
- 2026-11-19, stack rebased onto V2 67b942cd with `git replay --contained`. BANNER.png and LOGO.png always show as modified, which blocks a working-tree rebase, so the replay avoids one. Stage 3 = #59 (force-pushed, retitled "don't merge").
- 2026-11-19, stage 4 PR opened: https://github.com/OreoMuncher45/Auris/pull/62 (branch `refactor/ui-12-stage4-sheets`, stacked on stage 3; new commits ba0df0f2 and 207e4c02).
  - AppSheet is an in-place sheet. It replaced ModalBottomSheet for the playlist and folder pickers, the download manager, reorder, Sing and Replay share.
  - Probe, same content: 74/21/3 scopes and 3.6 MB → 54/0/0 and 0.49 MB.
  - Still to do: emulator numbers for these sheets.
  - Stage 5 is next: the Settings sheets, the option pickers as anchored menus on their row, and the dialogs. Stage 6 is the player drawers.
- 2026-11-19, stage 5 PR opened: https://github.com/OreoMuncher45/Auris/pull/66 (branch `refactor/ui-12-stage5-settings`, stacked on stage 4; new commits b10dc038, 9a488919 and 2c2e0445).
  - Settings pickers open on their row; the EQ preset is a menu too.
  - SheetHost and DialogHost are added at the root. AlertScaffold uses DialogHost, so dialogs get Back handling and an exit guard.
  - All 13 AlertDialogs and the 5 hand-copied frames are converted; 4 of the dialogs became sheets.
  - No ModalBottomSheet and no Material AlertDialog remain in the app.
  - Stage 6 (player drawers, PlayerDrawer in sharedUi) is next.
- 2026-11-19, stage 6 PR opened: https://github.com/OreoMuncher45/Auris/pull/67 (branch `refactor/ui-12-stage6-drawers`, stacked on stage 5; new commit dc6b5564).
  - PlayerDrawer now goes through DrawerHost, so its exit plays, and it reads its animation only while drawing. LyricsOffsetSheet uses it instead of its own copy.
  - All six stages are built. Stages 3–6 (#59, #62, #66, #67) stay open and unmerged until every one is clean.
- 2026-11-19, ticket done and ready to merge. Stages 3–6 are all clean: CI green and no open review threads, rebased onto V2 88aeb1a4.
  - Heads: #59 bb2188f4, #62 fc2b9af3, #66 2c783951, #67 f0671cf0. Merge in order: #59, #62, #66, #67.
  - Review rounds added fixes for focus (sheets, dialogs, drawers), stacked sheets and dialogs exiting one at a time, menu close scoping, and drag edge cases. Each fix has a regression test where Robolectric allows one.
  - Emulator, first-frame UI thread: Settings catalogue picker 23.0 → 3.2 ms. New folder sheet 22.9 → 23.5 ms (unchanged; its form is the cost).
  - The emulator pass caught a form sheet putting the keyboard up unasked. Fixed in 4f5a74f3 (now f0671cf0's parent chain).
  - Not covered by automated tests (needs a device): multi-finger sheet drags, an interrupted drag springing back, a drawer drag held through its exit, and TalkBack over sheets.
