# 15 — Settings briefly flashes the Discord/Reddit card (GitHub #61)

Status: done
Release: v3.3 beta 1
Type: bug
Source: GitHub issue #61
Platform: mobile (Android)

## Report
Opening Settings shows a glitch: the Discord/Reddit card flashes before the page settles.

## Likely cause (from investigation)
`rememberSettingsScroll` creates `ScrollState(0)` and restores the position with a deferred `scrollTo`, so the first frame shows the top of the list, where `CommunityCard` sits. (v4-06 later moves the card; don't port that here.)

## Expected
Settings opens straight at its restored position with no flash. Layout stays as it is; moving the card would need a mock-up first.
