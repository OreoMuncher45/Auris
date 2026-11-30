# 01 — Lossless badge sits too close to the seek bar; taps hit the seek bar

Status: resolved
Type: task
Source: Discord tester report (2026-11-11)
Platform: mobile (Android, presumably)

## Report

On the Now Playing screen, the quality badge (e.g. "Lossless", which opens the stream-info popover: Source / Bitrate / Codec / Resolution / Channels) sits directly under the seek bar. When you try to tap it, ~90% of the time you hit the seek bar instead and scrub the track.

Reporter's markup: the badge should move down (toward the transport controls) to leave a gap between it and the seek bar.

## Expected

- Visible spacing between the seek bar and the quality badge.
- The badge's touch target doesn't overlap the seek bar's touch target, so tapping the badge never seeks.

## Notes

- Check both the visual margin and the hit areas. The seek bar's touch area may be taller than its drawn track.
- Low severity (cosmetic + mis-tap), but it scrubs playback by accident.

## Comments

**2026-11-17 — fixed on `fix/ui-01-lossless-badge-spacing` (549ca82e, based on `origin/feature/automix-core-v2`; not pushed).**
Root cause: both spacing and hit areas. The report's build predates the Nov 14 change (`touchPadding = 16.dp` + `padding(top = 2.dp)`) that pulled the times out of the seek box. On the current base the boxes no longer overlap, but the badge's tap target was only its glyph row (~75×17dp), 2dp under a full-width 28dp seek touch box. Taps landing slightly high scrubbed immediately (the seek fires on finger-down), and the badge sat only ~12dp below the bar.
Change (`PlayerControls.kt`, `NowPlayingScreen.kt`, `NowPlayingDeck.kt`): the slot under the bar is `heightIn(min = 28.dp)`. The badge's clickable fills it, with 16dp of horizontal padding inside the clickable, so the target is ~107×28dp and still starts below the seek box. The word sits ~6dp lower (~18dp clear of the bar). The times are unchanged. The portrait deck gives the 11dp back from the transport gap (floor 6dp). Landscape grows by 11dp. Layout-only, no new composables, layers or per-frame work. Perf: unmeasured (desktop can't build on macOS, no device in the loop). Tests: `ScrubberGeometryTest` (pure geometry); full sharedUi jvmTest 80/80 pass.

**2026-11-17 — resolved.** Merged as PR #35 into `feature/automix-core-v2` (merge commit 94377a0d). CodeRabbit had no comments. The Android check failed only on the known pre-existing failures (the GeniusTest live network test and LocaleStringsTest for the 15 locales).
