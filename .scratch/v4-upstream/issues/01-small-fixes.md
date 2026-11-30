# 01 — Small upstream fixes: queue, InnerTube, lyrics, locale, backup, telemetry

Status: in-review (local only, not pushed — awaiting OK to push and open PR)
Type: task
Branch: `feat/v4-01-upstream-small-fixes`

Upstream commits (bitchord remote):
- Clean on v2: `a454303f` radio no self-repeats · `1267e06b` AutoPlay top-up on tail shrink · `ff4f2d69` playlist continuation in commandExecutorCommand · `94b52419` onboarding_complete out of backup import
- Need adapting: `e517e767` continuation token from first renderer only · `c1589399` reseed album/playlist shuffle · `18264737` reorder crash at playlist end · `d994df7a` zh-Hans → gl=SG · `59d2fbe0` video/audio swap = one history entry · `42d1abe0` refresh only Recents after a play (perf) · `d9b6137b` lyric source reorder/syllable toggle reloads lyrics · `32688d33` 24-bit FLAC on hi-res Bluetooth codecs · `978d6175` reject stale NerdStats · `683f0fc2` + `ec8d8725` telemetry bitrate truthfulness
One commit per upstream fix. Skip any fix v2 already has (or does better), and note it in the PR.

## Comments

### 2026-11-17: implementation (local only)
Branch `feat/v4-01-upstream-small-fixes` (base `origin/feature/automix-core-v2`), head `ab8fb348`. **Not pushed, no PR, CodeRabbit untouched.** The user changed the instructions mid-task: keep v4 work local until they explicitly approve pushing.

Verification: `./gradlew :app:assembleProdDebug -Pbitchord.target=linux` passes (JDK 17, SDK at the Homebrew commandlinetools path). `:app:testProdDebugUnitTest`: 1407 tests, 15 failures, all of them the known LocaleStringsTest locales. `:shared:jvmTest` passes. `:desktopApp:test` can't run on macOS: it needs Linux native libs. Its two cherry-picked continuation cases are mirrored in shared's `ContinuationTokenTest` and pass there.

Upstream commits carry their original human authors. The two Claude-authored upstream commits were re-authored to the local user, with Co-Authored-By and Claude-Session lines stripped. Commit messages have no AI attribution.

Open question for ticket 02: should a >16-bit A2DP link force float output when Output precision is 16-bit (upstream 32688d33)? It's skipped here, see below.

#### Draft PR body

## Port upstream BitChord small fixes (v4 ticket 01)

Ports the small upstream fixes from `bitchord/main` onto `feature/automix-core-v2`. There's one commit per fix, and cherry-picks carry `-x` provenance. No visible UI change.

### Ported (clean cherry-pick)
- `a454303f` **Radio no longer repeats its own tracks.** The station goes in before the old tail is dropped, and an AutoPlay batch is checked against the queue as it is when the batch lands.
- `ff4f2d69` **Playlist continuation token wrapped in `commandExecutorCommand`.** Test in DesktopParityTest.
- `e517e767` **Continuation token read only from the first renderer's endpoint.** Test in DesktopParityTest, mirrored in shared `ContinuationTokenTest`.

### Adapted
- `1267e06b` **AutoPlay tops up when a queue edit shrinks its tail, not only when it empties.** The rule lives in `autoplayQueueNeedsRefresh` and has a unit test. The baseline count is also taken on each track change, where it's already being computed, so playing through AutoPlay tracks isn't read as a shrink.
- `18264737` **Reorder no longer crashes when a row is dragged past the last song.** Only the crash guard is ported. Upstream's move of the reorder list from the sheet onto the playlist page is a visible UI change and is out of scope.
- `59d2fbe0` **A mid-track video/audio swap counts as one listen.** v2 had the same bug: it marked the outgoing id, so the swap was booked as a new track (second history entry, second scrobble). Changes beyond upstream:
  - A swap that lands while the history session is still opening renames the session as it lands, instead of losing the play.
  - The service reloads lyrics for the swapped version, since the transition no longer does it.
- `d9b6137b` **Reordering lyric sources or toggling syllable sync reloads the playing track's lyrics.** Uses a data-class key with a unit test. The settings are watched inside the effect rather than read in BitChordApp's body.
- `978d6175` **No stale NerdStats.** v2 builds every snapshot on Main from the live item, so upstream's generation token isn't needed. The real stale source in v2 was `player.audioFormat`, which still describes the outgoing track, or a read-ahead item. It's now used only when `audioFormatFor` names the playing item; otherwise the snapshot is built from the source's claim alone. A crossfade handoff records which item its format is for.
- `683f0fc2` + `ec8d8725` **Bitrate truthfulness.** `NerdStats.resolverBitrateKbps`: YouTube's picked bitrate is no longer shown for a stream another source declared. Has a unit test. The rest isn't needed on v2:
  - v2 doesn't clear the incoming track's claim on a track change.
  - v2 already reads the measured bitrate first and reports declared figures as DERIVED, so `kbpsInferred` would change nothing on screen.

### Skipped
- `94b52419` (onboarding_complete in backup). v2 stores onboarding completion in its own `bitchord_onboarding` prefs file, which backup import never touches. Its fallback reads `last_version_code`, which is already device-local.
- `c1589399` (reseed album/playlist shuffle). v2 has no seeded `QueueWindow`. `QueueShuffle` and `QueueTimeline` use unseeded `shuffled()`, so every shuffle is already fresh.
- `d994df7a` (zh-Hans → gl=SG). v2 always sends `gl=US` and never sends `gl=CN`.
- `42d1abe0` (refresh only Recents after a play). Already in v2 (`refreshHomeRecents`).
- `32688d33` (24-bit FLAC over hi-res Bluetooth). v2 already removed the root cause, the advertised-encodings gate. Float opens on Bluetooth whenever float precision or bit-perfect is chosen, and the sink probe decides. Upstream also forces float over an explicit 16-bit precision choice when the codec reports more than 16 bits. That conflicts with v2's precision-setting semantics, so it's deferred to the bit-perfect ticket (02) for a decision.

### Performance
- **perf(app), its own commit:** the lyric settings are watched inside the lyrics effect (`combine` with the duration flow) instead of being collected in BitChordApp's body. A settings change no longer recomposes the app root. Unmeasured.
- NerdStats publish now does 2 map lookups instead of up to 4. Unmeasured.
- AutoPlay tail-shrink: one O(queue) count per playlist-change event, using a plain loop with no allocation. The track-change count reuses the one that was already made. No new wakeups or timers.
- Radio batch dedupe: one O(n·m) check per AutoPlay batch, which runs on a network event, not per frame.
- No new per-frame work, recomposition, wakelocks or polling. No device measurement was taken (gfxinfo or wakeups), so everything here is unmeasured.

### Tests
- `:app:assembleProdDebug` passes.
- App unit tests: 1407, with only the 15 known LocaleStringsTest failures.
- `:shared:jvmTest` passes.
- New tests: `AutoplayFallbackTest` (tail shrink), `LyricsLookupKeyTest`, `NerdStatsResolverBitrateTest`, `ContinuationTokenTest`.
