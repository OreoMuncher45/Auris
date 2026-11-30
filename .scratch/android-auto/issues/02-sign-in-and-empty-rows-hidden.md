# Android Auto hides the sign-in and empty-state rows

Status: needs-triage
Found: 2026-11-27, during the #96 Android Auto check (AAOS emulator), reported by the #96 worker

## What happens

When signed out, Liked songs and Playlists each answer with a single "sign in" row, and Recent answers with a single "nothing here yet" row. The car media screen won't show a row that is neither playable nor browsable, so the driver sees only "Media isn't available for this list" with no hint why.

## Options

- Return the message as a browsable info folder, so the car shows it.
- Or return a Media3 `LibraryResult` error with a user-facing message, which the car host shows in place of the list.

## Notes

- This is a UI change, so it needs a mock-up first.
- Pre-existing, not a #96 regression.
