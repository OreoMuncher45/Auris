# 09 — Spotify home: Replay / Flow tiles lost their real artwork (regression from #38)

Status: resolved
Type: task
Source: maintainer (2026-11-17), after testing the v3.2 draft
Platform: mobile (Android), Spotify catalogue only

## Report

PR #38 (ticket 07, merged as b0c0e30d) turned Replay and Flow on Spotify's home into 56dp tiles in the quick-access grid. Each tile's 48dp art slot draws:

- **Replay:** `REPLAY_GRADIENT` plus the small `ic_note` glyph (18dp, top-end corner). The original `ReplayPickCard` shows the gradient with the "Replay" title, subtitle and note.
- **Flow:** `FLOW_GRADIENT` plus `BitChordIcons.MusicNote` at 40dp, which nearly fills the 48dp square. The original Flow card shows Flow's real artwork (the "FLOW" picture) and its animated clip.

The maintainer says they "look bad now".

## Decision (maintainer, 2026-11-17)

Keep Replay and Flow as tiles in the grid (#38's layout and alignment stay), but show **real artwork** in each tile's art slot instead of a gradient plus a generic note:

- **Flow:** Flow's actual cover image (the same art the Flow card uses), cropped into the 48dp slot like any other shortcut tile's artwork.
- **Replay:** a proper miniature of the Replay card's art: its own look, scaled down to the slot, not a gradient with a stray glyph.

## Constraints

- **Mock-up first:** show current tiles vs proposed tiles, using the real artwork, before changing code.
- **No changes to the existing icon assets.** Using the cards' existing artwork is the point; don't redraw, recolour or replace icons.
- **Performance:** no looping video decoder for a 48dp tile unless the mock-up justifies its cost. A still frame/cover is the default. Load images at tile size (`artworkAt(ROW_ART_PX)`-style).
- YouTube Music's home is unchanged.

## Comments

**Resolved: PR #42 merged into `feature/automix-core-v2` (merge commit `20afd89c`; fix commit `9edcdb81`).**

- **Root cause:** #38 moved Replay and Flow into the quick-access grid but drew each 48dp art slot as the card's gradient plus a generic note (`ic_note` at 18dp for Replay, `BitChordIcons.MusicNote` at 40dp for Flow). Flow's real art, the "FLOW" picture, exists only inside the looping clip `app/res/raw/flow_square.mp4`. There was no still of it, so the tile had nothing but the gradient to draw.
- **Change (approved mock-up):** Flow's tile draws `flow_cover.webp`, a new common resource. It is the first frame of `flow_square.mp4`, scaled to 144×144 px (48dp at xxhdpi) with ffmpeg and encoded with `cwebp -q 85`, which gives 2,438 bytes. Replay's tile is the card in miniature: `REPLAY_GRADIENT`, `ic_note` at 9dp in the top-end corner, and "Replay" at 10sp bold in the bottom-start corner, with the subtitle dropped. `ReplayPickCard` now shares `REPLAY_GRADIENT`. No icon assets changed, and YouTube Music is unchanged.
- **Test:** `FlowTileCoverTest` reads the WebP header and checks that the still is 144×144 and under 8KB.
- **Perf:** unmeasured. #38's benchmark wasn't committed, and desktop Skia doesn't run on the dev Mac. The Flow tile decodes one cached 144px still with no video decoder and no network request.
- **CI:** Desktop Linux and Windows, Backend and CodeRabbit passed. Android failed only on the known `GeniusTest` and `LocaleStringsTest` ×15. CodeRabbit left no actionable comments.
