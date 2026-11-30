# 04 — Swiping to change track on Now Playing has no transition animation

Status: resolved
Type: task
Source: user report (2026-11-17)
Platform: mobile

## Report

On Now Playing, swiping on the artwork to go to the next (or previous) track changes the song, but nothing animates. The artwork, title and background just swap in place, so there's no visual confirmation that the switch happened.

## Expected

- The swipe gives direct feedback: the artwork follows the finger during the drag.
- When the swipe commits, the current artwork slides out in the swipe direction and the next/previous track's artwork slides in (or a similar clear transition, e.g. slide + crossfade).
- Title/artist and the artwork-derived background crossfade to the new track rather than snapping.
- If the swipe doesn't pass the threshold, the artwork springs back and the track doesn't change.
- Direction matches the action: swipe left → next, swipe right → previous.

## Notes

- Check whether the swipe currently has any drag tracking at all, or just fires on gesture end.
- The transition should handle the new track's artwork not being loaded yet (placeholder or keep the old art until ready, no blank flash).
- Ideally the same transition plays when the track changes via the skip buttons / auto-advance, so it stays consistent. Decide during triage.
- Respect reduced-motion settings (fall back to a crossfade).

## Comments

- 2026-11-17: Fixed on branch `fix/ui-04-swipe-track-animation`, based on `origin/feature/automix-core-v2`, in three commits (not pushed):
  - `176d0305` feat: the art follows the finger and leaves in the swipe direction, and the next cover slides in from the other side once it has decoded (it waits up to 300ms, otherwise the placeholder comes in). Below the threshold the art springs back. A flick also counts as a swipe. Skip buttons and auto-advance use the same transition; other changes take their direction from the queue position. In full-bleed the frame stays put and the picture shifts and fades inside it; animated covers fade only. Reduce animation gives a short fade out and in, with nothing moving sideways. Title and background already crossfaded and are unchanged. The skip hint under the art pointed the wrong way while dragging and now matches the swipe; the icons are unchanged.
  - `7de867fe` perf: the drag no longer starts a coroutine and spring on every pointer move (4455 → 144 bytes per move, JVM test).
  - `acb8cc44` perf: the full-bleed banner's fade-out is built once per size instead of on every draw (2320 → 0 bytes per draw, JVM test).
  - Not verified on a device: frame timing is unmeasured, and the Android build wasn't compiled locally (no SDK here). Testers should check: swipe on card and full-bleed, skip buttons, auto-advance, previous that restarts the song, a Spotify Canvas track, and Reduce animation. Landscape animated covers slide but don't take the fade.
- 2026-11-17: Merged via PR #39 (https://github.com/OreoMuncher45/Auris/pull/39) into `feature/automix-core-v2`, merge commit `dc8eeba8`. Four CodeRabbit fixes landed before the merge: the banner stays see-through while it is past its zoom, the drag is released if the gesture is cancelled, a drag held still is no longer read as a flick, and landscape animates with a panel open. CI: Desktop Linux/Windows, Backend and CodeRabbit pass. Android fails only on the known pre-existing Genius and locale tests.
