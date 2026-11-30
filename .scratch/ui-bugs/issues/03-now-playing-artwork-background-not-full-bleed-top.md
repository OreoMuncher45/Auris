# 03 — Now Playing artwork background stops at the top safe-area inset (gap at top)

Status: wontfix
Type: task
Source: user report (2026-11-17), with a reference screenshot
Platform: mobile

## Report

On the Now Playing screen, the full-bleed artwork background is constrained by the top safe-area inset (status bar / notch). This leaves a pale band between the top of the screen and the top of the image (circled in red in the report screenshot).

The image should ignore the safe area and extend all the way to the top edge. Only the foreground content (grabber, header, controls) should respect the insets.

## Expected (per reference screenshot)

- Artwork background draws edge-to-edge, including behind the status bar / notch area.
- Foreground layout keeps its current safe-area padding.
- The bottom fade/blur into the controls area is unchanged.

## Secondary observations (same screenshots)

- In the buggy screenshot the artwork also looks more zoomed/shifted than in the reference: the cover's title text is cropped off the left edge. This may be a side effect of the same constraint (aspect-fill into a shorter frame), so recheck it after the fix.
- The star / "…" buttons are barely visible against the light artwork in the buggy screenshot (translucent fill with no contrast). Related to ticket 02 (foreground contrast).

## Notes

- Likely fix: apply the background container with an ignore-safe-area / `edgesToEdge` / `WindowInsets(0)` equivalent for whichever UI layer renders the player, and keep the insets on the content layer only.
- Verify on devices with a notch/cutout and in landscape if supported.

## Comments

- 2026-11-17: dropped by the maintainer ("ignore 03. drop it"). Never merged or pushed; the local branch fix/ui-03-now-playing-full-bleed is kept but unused. Not in v3.2 or v4.
