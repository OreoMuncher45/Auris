# 05 — Upstream perf ports: Home artwork loops, main player, lag fixes

Status: done locally (4 commits on perf/v4-05-upstream-perf); waiting on the user's OK to push
Type: task
Branch: `perf/v4-05-upstream-perf`

Upstream: `9017fdad` Home artwork loops costing scroll and player · `e732ae6f` main player perf · `2d0a26c6` lag fixes · `3047fbed` performance glass mode (evaluate only).
Measure each against v2 first. Only port what beats v2 in measurements. The perf branches (main-thread-offload, recomposition-lists, glass-pipeline, live-blur-optional, resource-usage, startup-baseline-profile) are already merged into v2, so v2 HEAD is the baseline. Some upstream fixes may already be covered there. Visible changes need a mock-up.

## Comments

### 2026-11-17 — implementation agent

**Status:** done locally, waiting on the user's OK to push. 4 commits on `perf/v4-05-upstream-perf` (base `origin/feature/automix-core-v2` @ acd8562d), head `79ee69f9`. LOCAL ONLY: nothing pushed, no PR, no CodeRabbit. User decisions: **B approved and built; A (pause the Flow tile during Home scroll) declined, not built.**

**Build/tests:** `./gradlew :app:assembleProdDebug -Pbitchord.target=linux` passes (SDK from an untracked local.properties). `:app:testProdDebugUnitTest`: 1404 tests, 15 failed, all LocaleStringsTest (known; GeniusTest didn't fail here). `:shared:jvmTest` 189/189, `:sharedUi:jvmTest` 126/126.

**How it was measured:** API 35 arm64 emulator (AVD `perf35`, 1080x2400). No network, so Home has no feed. The **Radio** Flow card plays the same bundled clip through the same `CanvasArtworkPlayer` and stood in for the Home tile. A local m4a was played from Local Music, the player opened fully over the page, gfxinfo reset, then 10 s held. 3 runs each. CPU ticks = 1/100 s from `/proc/<pid>/stat` over the window. Janky % isn't meaningful at about 70 frames per 10 s (idle once-a-second updates), so frames and CPU are the measures.

**Per-commit evaluation**

| Upstream | Problem it fixes | v2 status | Action |
|---|---|---|---|
| 9017fdad (Home loops) | Loops redraw nonstop under scroll and under the player | Top Picks / mood grid / mesh banner don't exist in v2. **Same problem** for the page clips (Home Flow tile, Radio card, Detail header) under a fully-up player | **Ported:** ade294ba. A (scroll pause) **declined by user** |
| e732ae6f (main player) | Main-thread release, live frost, still handoff, first-frame readback, backdrop grey dip | Release/orphan/live frost already in v2, and v2 is better (copies off the main thread). Still handoff isn't needed (v2 keeps the live surface). Gaps: readback opt-out, grey dip | **Ported:** c429f3c0 (readback opt-in), e6ad5d2a (B, approved). Badge move / flat backdrop / dim are restyles, skipped |
| 2d0a26c6 (lag fixes) | Covered test read per frame | Already in v2 | skip |
| 3047fbed (glass mode) | Lens too heavy | Already in v2 (`GlassStyle.FROSTED` + intensity); v2 is better | skip |

**Found in passing:** with the player up, the hidden page's infinite transitions (now-playing bars, skeleton shimmer) still requested a frame on every vsync, so the window ran at 60 fps under a static player. Fixed in 79ee69f9.

**Note:** BANNER.png and LOGO.png in this worktree were modified outside this agent. They're kept out of every commit and left untouched.

#### Draft PR body

> **perf(v4-05): upstream perf ports: canvas clips, hidden-page loops, backdrop skip**
>
> Ports from BitChord `9017fdad` / `e732ae6f`, adapted to v2. `2d0a26c6` and `3047fbed` are already covered by v2, so v2's versions are kept.
>
> **Ported / adapted**
> - c429f3c0 `perf(canvas)`: frame capture is opt-in (`onFrameCaptured` nullable). Clips nobody reads frames from do no GPU readback and start no copy thread. From e732ae6f's `frameCapturePx = 0`.
> - ade294ba `perf(canvas)`: page clips (Home Flow tile, Radio card, Detail header) pause while Now Playing fully covers the page, via a new `LocalPageHidden`. From 9017fdad. Pause, not release, so the clip is already there when the player comes down.
> - e6ad5d2a `fix(player)`: the lyrics/queue/landscape backdrop crossfades straight to the new cover's blur on a skip instead of dipping to the grey fallback. From e732ae6f. Visible; mock-up approved.
>
> **Found in passing**
> - 79ee69f9 `perf(ui)`: now-playing bars and skeleton shimmer hold still while the page is hidden behind the player.
>
> **Skipped:** deferred release / surface orphan / live menu frost (already in v2); still-capture handoff (v2 keeps the live surface; upstream's adds a full-size copy per transition); Top Picks single-player, mood grid, sign-in mesh (not in v2); Home scroll pause (declined); explicit-badge move and backdrop restyle (not perf); 2d0a26c6, 3047fbed (already in v2).
>
> **Performance** (API 35 arm64 emulator, player fully up, 10 s per run, 3 runs; CPU in 1/100 s ticks)
> | Change | Scene | Before | After | Status |
> |---|---|---|---|---|
> | ade294ba pause page clips | player over Radio (Flow clip) | 609/602/599 frames; app CPU 242/289/297 | 21/69/70 frames; app CPU 139/98/61 | **measured** |
> | 79ee69f9 hidden-page loops | player over Library (playing row) | 613/613/615 frames; app CPU 199/208/176; SF 47/45/40 | 71/70/70 frames; app CPU 86/70/72; SF 11/9/9 | **measured** |
> | both together | player over Radio | 609/602/599 frames; app CPU 242/289/297 | 71/71/70 frames; app CPU 70/72/74 | **measured** |
> | c429f3c0 opt-in capture | each fade-in of a non-capturing clip | 1 PixelCopy (≤16 KiB) + 1 HandlerThread per clip | 0 / 0 | unmeasured (counted from code) |
> | e6ad5d2a backdrop crossfade | skip to an uncached cover | grey dip, 1 image | 2 tiny images for 320 ms, no per-frame allocation | unmeasured (perf-neutral by construction) |
>
> Tests: app unit tests 1404 run, only the known LocaleStringsTest failures (15); shared 189/189; sharedUi 126/126. `:app:assembleProdDebug` builds.
