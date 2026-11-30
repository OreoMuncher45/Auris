# 02 — Now Playing controls/text render dark on a dark background (unreadable)

Status: resolved
Type: task
Source: maintainer (reproduced themselves)
Platform: mobile (Android)

## Report

On Now Playing (lyrics view shown), the background is a dark purple gradient, but most foreground elements are drawn near-black and are almost invisible:

- Track title / artist next to the artwork
- Favourite (star) and overflow (…) buttons
- Seek bar track, elapsed / remaining time, "Upgrading quality" badge
- Transport controls (prev / pause / next)
- Volume slider and speaker icons
- Bottom row icons (lyrics, output/cast, queue) and the output device name

The current lyric line (white) and the "Lyrics by …" credit render fine, so the problem is in how the player chrome picks its foreground colour, not the lyrics.

The artwork in the repro is a mostly light/white cover. Likely cause: the foreground colour is derived from the artwork's palette/luminance (light art → dark text), while the background actually drawn is a dark gradient. So the colours are chosen against the wrong surface.

Other players (Zenith, BitChord) handle this correctly. Their foreground stays legible regardless of the cover.

## Expected

- Foreground colour is chosen against the background actually rendered (after blur/darkening/gradient), not the raw artwork.
- Enforce a minimum contrast (e.g. WCAG ≥ 4.5:1 for text, ≥ 3:1 for icons/controls). Fall back to white or near-black when the palette colour fails.
- All chrome elements (header, seek, time, badge, transport, volume, bottom bar) use the same resolved foreground.

## Secondary observation (same screenshot)

The lyrics action buttons (globe / mic / translate) float over the lyric lines and overlap the text ("There's no place I'd…"). Possibly a separate ticket. Triage separately.

## Notes

- Repro: play a track with predominantly light/white artwork, open Now Playing → lyrics.
- Check the non-lyrics Now Playing view too. Ticket 01's screenshot shows tinted (pinkish) controls on a red background, so the palette path differs per cover.

## Comments

**2026-11-17, fix on branch `fix/ui-02-now-playing-contrast` (not pushed)**

Root cause: `NowPlayingScreen` picked the player ink from the raw sleeve's lower-half luminance (`rememberArtworkControlLuminance`, ≥ 0.55 → `#0B0B0C`). The chrome never sits on the raw sleeve. It sits on the mesh (+scrim/wash), on the full-cover blur in lyrics/queue/tablet (+34–64 % scrim), or on the legacy mesh blobs (purple fallback `#3A1C71`). A white cover therefore gave near-black chrome on a dark backdrop. The legacy-mesh setting most likely produced the purple in the screenshot.

What changed:
- `107ebdde`: ink is resolved against the drawn backdrop, sampled in 3 bands after its own scrims (`PlayerInkContrast.kt`). White or near-black, whichever needs less grading. It must clear 4.5:1 for primary and secondary text (α 0.75) and 3:1 for icons (α 0.60). If neither clears, the existing scrim is graded (max 0.65) in the same draw call. Lyrics and queue never get dark ink. Secondary alphas were raised to those floors. Tests: `PlayerInkContrastTest` (16).
- `a01d44e7`, `71b57f84` (perf, found in passing): ink fades recomposed the whole player. Now 1 screen recomposition per fade instead of 28, and 0 bystander recompositions instead of 1080 (`PlayerInkRecompositionTest`).
- `1a872a3f` (separable, the secondary observation): lyric lines fade out above the globe/mic/translate discs in portrait instead of running under them.
- Icons unchanged. On-device frame timing: unmeasured. Needs a phone check with a white cover, legacy mesh on and off, main and lyrics views.

**2026-11-17, update: fix moved onto `feature/automix-core-v2` (the testers' code). Supersedes the note above.**

Branch `fix/ui-02-now-playing-contrast`, based on `origin/feature/automix-core-v2` @ `43f608d0`. Not pushed, and nothing committed to v2 itself. The earlier main-based commits are kept locally as `backup/ui-02-on-main`.

Root cause on v2: `computeNowPlayingPalette` picks light vs dark ink from the raw sleeve's lower half (luminance ≥ 0.50 → accent deepened to L 0.18–0.34). The chrome actually sits on the mesh, the full-cover blur, the legacy blobs or a dimmed Canvas, so a white sleeve got near-black ink over a dark backdrop. Note: on v2 the lyric lines follow the ink too. The screenshot's white lyrics with dark chrome matches main, or v2 with a pinned lyrics colour.

Commits:
- `21708035` perf: ink changes no longer recompose the whole player (live ink change: 2 → 0 screen recompositions; track change: 2 → 1; `PlayerInkRecompositionTest`).
- `1d87cb08` fix: v2's tinted ink is kept (same hue and chroma). Its lightness is now judged against the surface actually drawn, which each backdrop publishes in bands. Primary and secondary text clear 4.5:1 and icons 3:1 at v2's alpha roles. If no lightness holds, the existing scrim is graded (≤ 0.65) in the same draw. The device name moves to the secondary (text) role. Tests: `PlayerInkContrastTest` (17).
- `d081a861` lyrics: lines fade out above the globe/mic/translate discs in portrait instead of running under them.
- No icon assets or vector drawables changed; only the ink tint does. On-device frame timing: unmeasured. Needs a phone check: white cover in the main view, lyrics, legacy mesh and Canvas.

**2026-11-17, resolved: merged as PR #36** into `feature/automix-core-v2` (merge commit `acd8562d`). The final branch was rebased onto v2 @ `b0c0e30d`. After the earlier commits it adds review follow-ups from CodeRabbit:
- the mesh fallback;
- the grade on the Spotify Canvas dim;
- the live blur owning the panel ink;
- per-pixel band extremes;
- the banner wash judged in draw order;
- portrait motion covers judged over the clip and the mesh below it.
The Android CI failures were only the known pre-existing set (GeniusTest + 15 LocaleStringsTest locales). Device testing is by the testers.
