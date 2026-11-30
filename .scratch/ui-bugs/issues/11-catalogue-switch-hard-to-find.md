# 11 — The Spotify / YouTube Music catalogue switch is hard to find

Status: ready-for-agent
Release: v4 (not the v3.2 draft)
Type: task
Source: maintainer (2026-11-17)
Platform: mobile (Android)

## Report

The maintainer looked through Settings for a way to switch between the Spotify and YouTube Music catalogues and couldn't find one. It exists, but it's buried:

- It's the row **Settings → Playback → "Catalogue"** (`SettingsPlayback.kt`, `home_provider` strings). It sits between "Automix performance" and "Skip silence".
- It uses `Icons.Rounded.Tune`, the same icon as the Automix performance row above it, so it reads as another automix tuning row.
- The title "Catalogue" doesn't mention Spotify or YouTube Music. Only the value on the right does.
- "Playback" is not where people look for "where my home page and search come from".
- Tapping it opens `HomeProviderSheet`, and the app then restarts (`AppRelaunch`).

Added in a9ae40e1 ("a content-source selector"). Only in automix V2 builds.

## Expected

The catalogue choice is easy to find. Directions for the mock-up (pick and justify, or combine):

- Move it to the top of Settings, or into its own clearly named group, with a title that says what it is (e.g. "Music catalogue: Spotify / YouTube Music").
- Make it reachable from where the catalogue shows, e.g. the home screen (a header chip or menu) or the search screen.
- Keep the existing restart confirmation and `HomeProviderSheet` behaviour.

## Constraints

- **Mock-up first**: show current vs proposed (Settings and any new entry point) with `html_preview`/`html_render`, and wait for approval.
- **Icons:** don't change existing icon assets. The row currently shares `Tune` with Automix performance. If the mock-up proposes giving the catalogue row a different icon, or reusing the existing provider marks (`ProviderMark` in onboarding), call that out explicitly so the maintainer can approve it.
- **Performance:** no extra work on home's first frame (ticket 10 is about home load time). Any home entry point reads the existing `AppSettings.homeProvider` flow only.
- Settings search keywords keep working ("provider", "spotify", "youtube", "search", "library").
- New strings: English only. Translations are left out for v4.

## Comments

### 2026-11-17: implemented (Option A + account-sheet entry, approved mock-up)

- New **Music catalogue** card at the top of the Settings index, titled "Spotify or YouTube Music" with the subtitle "Where Home and Search come from". The current catalogue shows on the right, the old `home_provider_subtitle` is the card's footer, and the row uses the stock `Icons.Rounded.Album` glyph (no asset changes). The row under Playback is removed.
- **Account sheet** (top-bar account photo): a "Music catalogue" row above Settings, showing the current value.
- Both entry points open the unchanged `HomeProviderSheet` and restart, through the new shared `HomeProviderPicker`.
- Search keywords kept: provider, spotify, youtube, search, library. Added: catalogue, catalog, source. New strings are English only (three keys).
- Performance: Home is untouched, so its first frame does no extra work. Settings and the account sheet each add one in-memory StateFlow read. Unmeasured.
- Tests: `SettingsSearchTest` (keywords) and `MusicCatalogueCardInteractionTest` (Robolectric, runs on CI).
- PR: https://github.com/OreoMuncher45/Auris/pull/45 (base `feature/automix-core-v2`), commits 6d49d317, 4c918f13, 0a45e79c.
- Review follow-up (approved by maintainer): the current catalogue now sits under the card's title instead of on the right, so the title isn't cut short at large font sizes (16a45cf4).
- Follow-up: the card's title may wrap to 3 lines (new optional `SettingsRow.titleMaxLines`, default 1), so neither service name is cut off at 320dp and 2× font (1a02d13a).
- Merged into feature/automix-core-v2 as 32c37b175e60f6619afcfff581dab4f50e375fc5 (2026-11-17).
