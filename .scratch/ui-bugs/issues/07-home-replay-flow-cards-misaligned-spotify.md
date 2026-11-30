# 07 — Home: Replay / Flow cards misaligned with the shortcut grid (Spotify catalogue)

Status: resolved
Type: task
Source: user report (2026-11-17)
Platform: mobile (Android)

## Report

With the Spotify catalogue selected (instead of YouTube Music), the home screen shows the 2-column shortcut grid (Top 50, On Repeat, etc.) followed by the Replay and Flow cards. The cards don't line up with the grid above them:

- The shortcut grid spans the full content width (leading inset → trailing inset), split into two equal columns.
- The Replay/Flow cards are fixed-size squares, and the pair stops well short of the trailing edge. Flow's right edge sits ~85px (at 720px screenshot width) inside the grid's right edge.
- The second card's left edge doesn't line up with the grid's second column (Flow starts at ~330px; grid column 2 starts at ~367px).
- Vertical spacing between the grid's last row and the cards is tighter than the gaps between other home sections, so the cards look glued to the grid.

Presumably the cards render as a horizontal carousel item size meant for the YouTube Music layout, but here they share a 2-column row under a full-width grid.

## Expected

- Replay and Flow cards use the same two-column geometry as the shortcut grid: same leading/trailing insets, same column gutter, each card = one column wide (square aspect).
- Section spacing above the cards matches the rest of the home layout.
- The YouTube Music layout is unaffected (or gets the same alignment if it shows the same issue).

## Notes

- Repro: switch catalogue to Spotify → Home → "All" filter.
- Check the "Music" filter chip state too.
- If Replay/Flow is meant to be a horizontally scrolling row (more cards possible), decide during triage: column-aligned fixed 2-up vs. carousel with a peek. If carousel, it should follow ticket 06's snapping.

## Comments

**Resolved: PR #38 merged into `feature/automix-core-v2` (merge commit `b0c0e30d`; fix commit `fe61dcc2` after rebasing onto #35/#37/#39/#40).**

**Fixed: branch `fix/ui-07-replay-flow-alignment`, commit `adca479b`, based on `origin/feature/automix-core-v2`. Not pushed.**

- **Root cause:** Spotify's feed has no Quick Picks row, so Replay and Flow fell back to their own row (`auris:leading-cards` in `HomeScreen.kt`). That row was a horizontal `LazyRow` of fixed 150dp cards with a 14dp gap, sitting under a grid of two equal columns (16dp insets, 8dp gutter). The grid's 4dp bottom padding left the cards almost touching it. The row only ever holds those two cards, so a carousel wasn't needed.
- **Change (Option B, approved mock-up):** on the Spotify catalogue only (`leadingCardsAsTiles = homeProvider == SPOTIFY`), Replay and Flow are two more tiles in the quick-access grid. They use the same tile as the shortcuts, so they share its columns, insets and gutter. Each tile shows its card's own gradient and icon, with the icons unchanged. The Flow tile doesn't play the mix's clip. The grid now ends with 26dp of bottom padding, the same as every shelf. YouTube Music is unchanged: the two cards still lead Quick Picks, and a feed with no Quick Picks keeps the fallback row.
- **Perf:** measured with a local desktop Compose benchmark of the page's top section, 3 alternating runs. First frame p50 went from 4.7–6.1ms to 3.4–3.8ms; scroll frame p50 went from 2.4–2.8ms to 1.5–1.6ms. On a phone with animated canvas on, Flow's video decoder no longer runs on home; that saving is unmeasured.
- **Tried and dropped:** replacing the grid's `BoxWithConstraints` with a plain `Layout` showed no measurable difference, so it isn't committed.
- **Not run:** `:app` wasn't compiled because there's no Android SDK on the dev machine; the app change is one named argument. Desktop and `sharedUi` compile and their tests pass. Not yet tested on a phone.
