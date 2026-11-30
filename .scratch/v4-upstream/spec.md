# Auris v4 — BitChord upstream sync (sections 2 + 3)

Status: ready-for-agent
Source: upstream review, 2026-11-17 (`bitchord` remote = github.com/kushagrasinghx/BitChord, `bitchord/main` @ v1.9.1, 2026-11-06)

## Goal
Port the upstream BitChord fixes and features worth having into Auris. Each port has to be at least as fast, as light on battery, and as smooth as what we have now. Performance, battery, smooth animation and clean UI/UX are the bar. A port that works but costs frames, recompositions, allocations, wakeups or GPU time isn't done.

## Ground rules (every ticket)
- **LOCAL ONLY (user, 2026-11-17): do not push, open PRs, or run CodeRabbit until the user explicitly says to push.** Commit locally; keep a draft PR body in the ticket Comments.
- Base: `origin/feature/automix-core-v2` (NOT main). One branch + worktree per ticket. Never commit or push to v2 directly. PRs target `feature/automix-core-v2` on the fork remote `fork` (Vassista/Auris) → OreoMuncher45/Auris.
- Port upstream code by intent, not blindly. v2 has diverged heavily (and has its own bit-perfect / automix / perf work). Read the upstream commit, find where v2 does the same job, and adapt it. Where v2 already does something better, keep v2's version and say so.
- Use `git cherry-pick -x` where it applies cleanly, so provenance is recorded.
- Perf: measure before/after (frame timing via `dumpsys gfxinfo`/macrobenchmark where possible, recomposition counts, allocation, wakeups/wakelocks for battery). Otherwise label it "unmeasured". Fix perf problems found in passing, each as its own commit, and list them in a Performance section of the PR.
- UI: any visible change needs a current-vs-proposed mock-up (html_preview/html_render; animated for motion), approved by the user BEFORE any UI code is written. Animations run on the render thread (graphicsLayer / Animatable on deferred reads), with no per-frame allocation. Don't swap, redraw, resize or recolour existing icons.
- No Claude attribution, no personal data in PRs or commits. No releases, tags or publishing.
- Known pre-existing CI failures: GeniusTest (live network), LocaleStringsTest (15 locales).

## Release
These ship together as the **Auris v4.0 private draft** once every ticket is merged and after v3.2 is cut. Tag `v4.0` (two-segment, draft only), versionCode 170 (168 = v3.2 Mornye rebuild, 169 = v3.3-beta1). Cut via the "Android Draft APK" workflow; never publish.

## Not in scope
Section 1 (upstream AddonAuth attestation that locks out forks) is tracked separately. Upstream Liquid Glass restyle, TV, Wear, web, desktop.

## Combined branch (2026-11-18)

User asked to fold all tickets into one branch. `feat/v4` = tickets 01–08 cherry-picked in order onto `origin/feature/automix-core-v2` (rebased 2026-11-19 onto 1075b3a1; 47 commits; each ticket's commits kept intact so any can be reverted). The 03/04 `StreamResolver.probe()` conflict was resolved with 04's range logic plus 03's `sentHeaders`. The per-ticket branches remain as backup. Still LOCAL ONLY.
