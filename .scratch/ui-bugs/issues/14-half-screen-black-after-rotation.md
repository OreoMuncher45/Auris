# 14 — Half the screen turns black after rotating (GitHub #57)

Status: done
Release: v3.3 beta 1
Type: bug
Source: GitHub issue #57
Platform: mobile (Android)

## Report
After rotating the phone, half the screen is black.

## Likely cause (from investigation)
`PlayerPanel.kt` keeps `full = remember { arrayOf(IntSize.Zero) }` as a plain array that `windowSized` reads, so after rotation it still uses the portrait size. Came in with f0bb404e. Fix: hold it in `mutableStateOf`, or measure from constraints.

## Expected
Rotating in either direction lays the player and the app out at the new size, with no black area. No visual change otherwise, so no mock-up needed unless the fix changes the look.
