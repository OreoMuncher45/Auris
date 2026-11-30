# 03 — Playback sources: HLS live, uploaded songs, Cast fixes

Status: implemented locally, awaiting push approval
Type: task
Branch: `feat/v4-03-playback-sources`

Upstream: `81369066` live streams from the HLS playlist · `92cf4837` playback of the user's own uploaded songs (new UploadedTracks.kt) · `8636423e` Chromecast crash · `508f6f33`..`e370ec2d` (#1085 series) cast downloaded tracks via remote URL · `1b2d52da` reject external local files from cast.
No UI. Watch the battery cost of HLS polling.

## Comments

### 2026-11-17 — implementation (local only)

Status: implemented locally on `feat/v4-03-playback-sources` (base `origin/feature/automix-core-v2`), head `436d5616`. Not pushed, no PR, as instructed. `:app:assembleDebug` passes (prod + dev). Shared jvmTest 198/198. App `testProdDebugUnitTest` 1404 run, 15 failing, all LocaleStringsTest (known pre-existing). No UI change.

Build notes: JDK 21 and `-Pbitchord.target=linux`. With other agents building at once, the shared daemon was killed and Kotlin hit OOM compiling both flavours together. `--no-daemon --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process -Dorg.gradle.jvmargs=-Xmx7g` builds fine.

#### Draft PR body

**Title:** Port upstream playback sources: HLS live, uploaded songs, Cast fixes

Ports the BitChord playback-source fixes into automix-core-v2. No UI change.

**Upstream commits**
- `92cf4837` Fix playback of the user's own uploaded songs: **ported** (`cherry-pick -x`, clean), including `UploadedTracks.kt` and `UploadedTracksTest`. Upstream's Claude co-author/session trailers were dropped from the message.
- `81369066` Play live streams from their HLS playlist: **ported** (`cherry-pick -x`). The `InnerTubeXResolver.extractVideo` hunk was dropped because v2 has no music-video picture feature to guard. The StreamResolver part applied as-is.
- `8636423e` fix: chromecast crash: **adapted**. The actual crash is in v2 too: `PendingResult.await()` resolved to the SDK's blocking member, not the suspending extension, so LOAD and the queue edits blocked on the main thread and the Cast SDK threw. It is now `awaitResult()`, and `onSessionBegan`, load and reconcile failures become a failed cast instead of a dead process. **Not ported:** `CastLog`, a file logger that writes every cast event to disk and mirrors it, with device names and ids, to public Documents. It costs disk writes on every receiver status, has privacy cost, and v2 already has CrashLog. Also not ported: the Banner.png change.
- `508f6f33`..`e370ec2d` (#1085, 7 commits) cast downloaded tracks via their remote URL: **adapted**, squashed into one commit. Rather than hand-building `bitchord://watch?v=<mediaId>`, it reuses v2's `Song.toStreamMediaItem()` (as `swapPointFor` already does), so source-backed downloads resolve through their source.
- `1b2d52da` (#1116) reject external local files from cast: **adapted**. The gate is `mediaId in Downloads.saved` in front of the #1085 path. It is one map read.

**Auris-side fix found in passing**
- `fix(cache): keep live HLS playlists and segments out of the disk cache`. In v2, HLS playlist and segment reads go through `AudioCache.playbackFactory`, a CacheDataSource keyed by URL. A live media playlist is re-fetched from the same URL every target duration, so the cache would answer every refresh with the first copy. The live stream would stall, and Media3 would keep refreshing at its unchanged-playlist cadence (half the target duration) for nothing. Segments, which are never replayed, would be written to disk. Live playlists and segments now go straight upstream, as `file://` and `content://` already did. Covered by `LiveStreamUrlsTest`.

**Performance**
- HLS refresh cadence: nothing in Auris polls. Media3's `DefaultHlsPlaylistTracker` refreshes the media playlist once per target duration while it changes (RFC 8216 §6.3.4). With the cache fix it does change, so the cadence is what the playlist's target duration requires. Without the fix it would have fallen back to half the target duration while stuck. No new wakelocks or wake-mode changes. Live segments no longer cause disk writes. Unmeasured on device.
- Live-delivery check: string comparisons on each segment open (a few seconds apart). It runs only for https googlevideo hosts and the bitchord URI's `v` lookup. Unmeasured; negligible by construction.
- Upload detection (`isPrivateUpload`, added to every parsed track row) was measured with a throwaway JVM benchmark (min of 15 × 200 runs, 500 realistic rows with 12-item menus): about 1.8–3.0 ms per 500 rows, roughly 13% of `collectSongsDeep` on the same payload. A single-walk rewrite measured the same (1.9–2.3 ms), because the second walk stops at the first `musicVideoType` in the overlay, so no perf commit.
- Cast: the crash fix removes main-thread blocking on LOAD/queue edits. The download fallback adds one resolve per downloaded queue item cast, the same cost as an online item. Unmeasured.

**Known edge (not fixed)**: the first open of a live track's virtual URI writes the small master playlist under the video id once before the resolver knows it is live. `replayAsManifest` discards it before reopening, and it is a few KB at most.

**Testing**: `:app:assembleDebug` passes. Shared jvmTest 198/198 (incl. UploadedTracksTest 5, LiveStreamUrlsTest 4). App unit tests pass apart from the known LocaleStringsTest failures. Device testing is left to testers.
