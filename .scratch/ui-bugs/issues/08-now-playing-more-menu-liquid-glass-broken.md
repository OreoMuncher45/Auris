# 08 — Now Playing "More" menu glass shows a stale backdrop instead of the live Spotify Canvas

Status: needs-info
Parked: 2026-11-17 by the maintainer. Needs clarification. Resume after tickets 01–07 are done.
Type: task
Source: user report (2026-11-17)
Platform: mobile (Android)

## Report

On Now Playing, opening the "…" (More) menu shows a tall action list (Revert to original, Convert to video, Remove from Liked Music, Dislike, Add to playlist, Add to folder, Download, Start radio, Play next, Add to queue, Open album, Open artist, Sleep timer, Lyrics offset, Sing, Your Replay, Spatial audio, Listen together, Automix analysis, Share, Save cover art).

Reporter: the menu "does not properly use the Liquid Glass effect; it just pauses in the middle."

Visible in the screenshot:

- **Glass looks like a flat dark tint.** The panel is mostly a uniform dark overlay. There is little/no blur, refraction or edge highlight compared to other glass surfaces in the app (nav bar, mini player pill, search button). The artwork behind shows through almost unchanged, just darkened.
- **The panel fills nearly the whole screen height and runs under the status bar.** The first item ("Revert to original") is clipped behind the status bar / system pill at the top, and the last item ("Save cover art") is cut off at the bottom.
- **The panel is offset/narrow.** It sits inset from both sides, not anchored to the "…" button. It overlaps the track title ("Lut… Le Gaya") and the star button underneath.

## Context: Spotify Canvas was playing

Reporter confirmed the background was a **Spotify Canvas** (looping video), not static artwork. This likely explains the flat glass:

- Video is usually rendered in a `SurfaceView` / `TextureView` / ExoPlayer surface. Backdrop-capture blur (RenderEffect on a captured layer, `Modifier.blur` on siblings, haze-style sampling) usually can't sample a `SurfaceView`'s content: it's composited outside the view hierarchy. The glass then has nothing to refract and degrades to its tint layer, which matches the screenshot.
- "Pauses in the middle" may be the Canvas video freezing while the menu is open (the backdrop capture stalling the video, or the player pausing the canvas when an overlay shows), or the open animation janking because the per-frame capture is too expensive over video.

Repro: Spotify catalogue → play a track that has a Canvas → Now Playing → "…".
Compare: same track with Canvas disabled / static artwork. Does the glass render correctly there?

Possible directions (decide in triage):
- Render the canvas into a `TextureView` (or a graphics layer) so the glass can sample it.
- ~~Sample a periodically grabbed frame / the artwork~~ / ~~static frosted fallback~~: ruled out, the reporter wants the glass to track the live video.

## Clarified by reporter (2026-11-17)

"Pauses in the middle" means the **glass's backdrop is frozen**. The glass menu shows a different image than the Canvas video actually playing behind it: a still frame (likely captured mid-video when the menu opened, or the static artwork) rather than the live video. Compare the area inside the panel with the canvas outside its edges in the screenshot.

Requirement: the glass must reflect what is currently playing behind it. While the menu is open, its blur/refraction should update every frame with the live Canvas video.

## Expected

- **Primary:** the glass backdrop is live. It samples the Canvas video every frame and moves with it, not a snapshot taken at open time.
- Menu uses the same Liquid Glass material as the other glass surfaces (blur + refraction + specular edge), not a flat tint.
- The open/close morph from the "…" button runs to completion.
- The menu respects safe areas (no items under the status bar or gesture bar) and scrolls internally when the list is taller than the available space, with the last item fully reachable.
- Anchored to the "…" button (or presented as a sheet), not floating at an arbitrary position over the title.

## Notes

- The glass shader may be falling back to a plain tint because of the panel's size (e.g. a texture/size cap, or the fallback path when the backdrop capture fails). Check the logs for a fallback.
- The list is long (21 items). Consider grouping / a scrollable sheet as part of the fix.

## Comments

- 2026-11-17: parked by the maintainer pending clarification. Branch `fix/ui-08-glass-live-canvas` was reset to `origin/feature/automix-core-v2` (43f608d0) with no commits. The option-A mock-up (live 0.30× layer under the menu only) is in the thread's scratchpad, not yet approved.

### 2026-11-17 — fix on `fix/ui-08-glass-live-canvas` (base `origin/feature/automix-core-v2`, not pushed)

**Root cause**
- Frozen glass: commit 99539334 swapped the menu's live `LayerBackdrop` for `SnapshotBackdrop`, which took a single 0.25× still of the player when the menu opened. The Canvas (a `TextureView`, so it can be sampled) kept playing around the menu while the glass kept blurring that one frame.
- Layout: `GlassActionMenu` ignored window insets. When it opened upwards, its top was clamped to 12dp (under the status bar) and its height ran from there to the screen bottom. It covered the title and the ⋯ button and ran under the gesture bar, so the last row was cut off. The height also came back through `onSizeChanged` → state, so every open drew a wrong first frame and recomposed.

**What changed**
- `29311d74` perf(menu): placement measured and placed in one `Modifier.layout` pass (no state feedback, no `BoxWithConstraints`). The height is capped to the room on the chosen side, so the menu never crosses back over its button.
- `ac47be78` fix(menu): the band is the window's `safeDrawing` area (status bar, cutout, gesture bar) in the host's coordinates. Insets are read at placement, not in composition. Rows scroll inside, so the last row is reachable.
- `ef253c7c` fix(player): live `LayerBackdrop` of the player, attached only while the menu is open. The glass samples it by reference at 0.30× over the menu's rectangle only, with no copy of the video. `SnapshotBackdrop` is removed.
- Tests: `GlassActionMenuPlacementTest` (11 tests, passing).

**Perf**: unmeasured, since no device was available. Estimated extra cost while the menu is open over a Canvas: about 0.13 Mpx offscreen × ~4 passes per video frame (roughly 0.1–0.3 ms GPU). Nothing extra while it's closed. Still to verify on a device: whether a Canvas frame re-records the whole player's display list (99539334's claim). If it does, give the Canvas `AndroidView` its own `graphicsLayer`. To measure: `dumpsys gfxinfo <pkg> framestats` before and after with the menu open for 10 s, plus a Perfetto trace of RenderThread `DrawFrame` and main-thread `Record`.
- 2026-11-17: merged as PR #41 into `feature/automix-core-v2` (merge commit bff85212). It also includes the review fix `119821b4`: the menu is now kept inside the safe band on all four sides, including side cutouts and landscape navigation bars. On-device check and perf measurement are left to testers.
