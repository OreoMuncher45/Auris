# Android Auto / Automotive shows no song or playlist artwork

Status: ready-for-agent
Found: 2026-11-27, during the #96 Android Auto check on an Android Automotive OS emulator (API 34), build c74914921

## What happens

Every row in the car media screen shows the generic music-note placeholder instead of the thumbnail: browse tabs, playlists, search results, queue and Now Playing.

## Why

`PlaybackService` sets `MediaMetadata.artworkUri` to the YouTube `https://` thumbnail (`PlaybackService.kt`, the `setArtworkUri(... youTubeThumbnailFallback ...)` calls). Car media hosts (Android Auto and AAOS) do not fetch web URIs for browse/queue artwork. Google's guidance is to serve artwork through the app's own `ContentProvider` as `content://` (or `android.resource://`) URIs. Auris has no such provider, so this is pre-existing, not a #96 regression. Not yet confirmed on a real Android Auto head unit.

## Fix outline

- Add an artwork `ContentProvider` (exported read-only for the car host, or with URI permission grants) that maps `content://<authority>/art/<encoded-url>?size=N` to the image.
- Fetch through the app's existing image loader/disk cache, so nothing is downloaded twice, at the size the car asks for (`NOTIFICATION_ART_PX` or a car-specific size).
- Rewrite artwork URIs to the provider form only for media items handed to the session/browser; the app UI keeps `https`.
- Local files keep their existing `content://media/.../albumart` URIs.

## Perf

- No decode on the main thread. `openFile` streams the cached file and fetches on miss with a timeout.
- Reuse the existing cache; don't add a second one.
- Measure browse-list time to first paint on the emulator before and after.

## Acceptance

- Thumbnails show in browse lists, search, queue and Now Playing on the AAOS emulator.
- Thumbnails also show on a real Android Auto head unit, checked by testers.
- Unit test: the provider resolves a mapped URI and rejects anything not on the allow-list (no open proxy).

## How to test on the emulator

1. Create the AVD `system-images;android-34-ext9;android-automotive;arm64-v8a` with device `automotive_1024p_landscape`, and install the APK.
2. Run `adb root`, then `adb shell pm disable --user 10 com.music.bitchord/.MainActivity`. The car media app hides sources that have a launcher activity, and a reinstall re-enables it.
3. On the home screen, tap the media card, then the grid icon, then Auris.
