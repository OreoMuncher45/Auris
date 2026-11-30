# 05 — Mini player thumbnail is square; should be rounded to match the pill

Status: resolved
Type: task
Source: user report (2026-11-17)
Platform: mobile

## Report

The mini player on the home screen is pill-shaped, but the artwork thumbnail inside it is a hard-cornered square, which clashes with the pill's rounded ends.

## Expected

- The thumbnail is rounded to match the pill: a circle, or a corner radius concentric with the pill's end cap (outer radius minus inset padding), so the curves line up.
- Placeholder / loading / no-artwork states use the same shape.

## Notes

- Decide during triage: full circle vs. concentric rounded square. Concentric is usually the cleanest match for a pill end cap.
- Check that the clip also applies to any shimmer/placeholder and to the artwork crossfade on track change.

## Comments

- 2026-11-17: Fixed in PR #40 (branch `fix/ui-05-mini-player-thumb`, based on `feature/automix-core-v2`). Chose C2-a: the cover is a circle centred on the pill's left end cap. The compact glass bar has a 32dp circle with a 4dp ring; the full-size glass bar and classic mini player have a 48dp circle (up from 40dp) with a 6dp ring. Bar heights are unchanged (40dp / 60dp). One shared `MiniArt` (MiniPlayer.kt) now feeds MiniPlayer, GlassNowPlaying and PlayerPanel's stand-in row. The shared `CircleShape` clip also covers the placeholder, the loading state and the crossfade, and the player's close animation lands on the circle. A separate perf commit removes per-recomposition shape allocations and the duplicated geometry. Measured on an emulator: geometry as designed, frame timing within noise. No icon changes.
- 2026-11-17: PR #40 merged into `feature/automix-core-v2` (merge commit 8557bafb). After CodeRabbit review it also centres the cover on the cap when the pill is stretched (GlassNavBar's folded 45dp row gets an even 6.5dp ring; larger fonts stay centred), and mirrors the inset for right-to-left layouts. Measured on the emulator: cover centre on the cap's centre in every case, with frame timing within noise.
