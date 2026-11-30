# CodeRabbit findings on #115 (full review at 6fda7d30), by owning PR

Source: the review summary and its 4 overflow comments on OreoMuncher45/Auris#115; no inline threads. Each finding is attributed by `git blame` of the flagged lines at 6fda7d30 to the lowest PR in the stack that contains that commit. These findings are what keep #115's risk at 🟡 Moderate.

| PR | Branch | Total | Major |
|---|---|---|---|
| #96 | `fix/bitchord-v1.10-fixes` | 11 | 3 |
| #98 | `feat/bitchord-v1.10-automix` | 78 | 21 |
| #99 | `feat/bitchord-v1.10-features` | 5 | 1 |
| #100 | `feat/bitchord-v1.10-player-buttons` | 4 | 0 |
| #106 | `feat/bitchord-v1.10-automix-ui` | 2 | 1 |
| #107 | `feat/bitchord-v1.10-queue` | 14 | 2 |
| #108 | `feat/bitchord-v1.10-search-library` | 2 | 0 |
| #109 | `feat/bitchord-v1.10-lyrics-look` | 2 | 0 |
| #110 | `feat/bitchord-v1.10-your-mixes` | 2 | 1 |
| test/v3.4 | `already on test/v3.4` | 1 | 1 |
| #115 | `feat/bitchord-v1.10-automix-ambient` | 3 | 0 |

## #96 — `fix/bitchord-v1.10-fixes` (11)

- **Major** `app/src/main/java/com/music/bitchord/playback/PlaybackService.kt:473-473`: Reject folder results after a listener generation change.
- **Major** `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/YtMusicRepository.kt:1140-1140`: `parsePlaylistShelf` drops an appended continuation page when it holds a non-track item.
- **Major** `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/innertube/Innertube.kt:468-472`: Keep the adopted listener identity matched to the scope a pending fetch installs.
- **Minor** `app/src/main/java/com/music/bitchord/data/lyrics/EmbeddedLyrics.kt:101-101`: Recognize word timing when the line starts at zero.
- **Minor** `app/src/main/java/com/music/bitchord/playback/PlaybackService.kt:651-651`: Make the installation wait end only when the new queue is installed.
- **Minor** `app/src/main/java/com/music/bitchord/playback/PlaybackService.kt:729-729`: Do not insert a continuation behind the playhead.
- **Minor** `app/src/main/java/com/music/bitchord/ui/MainViewModel.kt:983-983`: Check the opening that remains on the stack.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/LyricClock.kt:137-137`: Settle an unfinished seek glide when playback pauses.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerState.kt:235-235`: Do not use a hidden Coil result as the next cover placeholder.
- **Minor** `sharedUi/src/jvmTest/kotlin/com/music/bitchord/LyricClockTest.kt:206-208`: Check the first frame that receives the lower sample.
- **Minor** `sharedUi/src/jvmTest/kotlin/com/music/bitchord/LyricClockTest.kt:225-229`: Assert that the near seek is still gliding after the lower sample.

## #98 — `feat/bitchord-v1.10-automix` (78)

- **Major** `app/src/main/cpp/jni/loopmix_jni.cpp:136-136`: Validate the native render span before writing.
- **Major** `app/src/main/java/com/music/bitchord/playback/AudioCache.kt:2877-2877`: Tracks above the 16 MiB analysis cap lose their outro evidence.
- **Major** `app/src/main/java/com/music/bitchord/playback/CrossfadeController.kt:2067-2067`: Reject a handoff when queue reconciliation leaves an earlier edit unapplied.
- **Major** `app/src/main/java/com/music/bitchord/playback/CrossfadeController.kt:2828-2829`: Include lyric evidence in the loop-plan cache key.
- **Major** `app/src/main/java/com/music/bitchord/playback/CrossfadeController.kt:845-845`: Use the current item for a late handoff after the outgoing player advances.
- **Major** `app/src/main/java/com/music/bitchord/playback/audio/PrecisionAudioSink.kt:1008-1008`: Apply alignment offsets when playback reaches the shifted audio.
- **Major** `app/src/main/java/com/music/bitchord/playback/audio/PrecisionAudioSink.kt:777-781`: Stop loop processing before accepting bit-perfect PCM.
- **Major** `app/src/main/java/com/music/bitchord/playback/loopmix/LoopMixPort.kt:117-117`: Tag a position with the arm it was sampled under.
- **Major** `app/src/main/java/com/music/bitchord/playback/smart/TrackAnalyzer.kt:1260-1260`: Do not save model windows from a canceled pass.
- **Major** `app/src/main/java/com/music/bitchord/playback/smart/TrackAnalyzer.kt:1739-1739`: Bind loop reads to the analysis used to plan the loop.
- **Major** `native/loopmix/loop_mix_renderer.cpp:152-154`: Keep paired buffer growth safe after allocation failure.
- **Major** `native/third_party/signalsmith-linear/linear.h:1045-1045`: Do not return expressions that borrow copies of vector arguments.
- **Major** `native/third_party/signalsmith-linear/platform/linear-accelerate.h:450-450`: Keep division by an integer scalar compilable.
- **Major** `native/third_party/signalsmith-linear/platform/linear-cmsisdsp.h:637-641`: Read both input planes before overwriting a split operand.
- **Major** `native/third_party/signalsmith-linear/platform/linear-cmsisdsp.h:666-666`: Do not narrow a floating-point reciprocal to an integer constant.
- **Major** `native/third_party/signalsmith-linear/platform/linear-xsimd.h:509-509`: Index the temporary buffer relative to the current chunk.
- **Major** `native/third_party/signalsmith-linear/platform/linear-xsimd.h:748-749`: Compare the full alignment offsets of the two split buffers.
- **Major** `native/third_party/signalsmith-linear/stft.h:226-226`: Bound clearing to the output ring capacity.
- **Major** `native/third_party/signalsmith-linear/stft.h:280-281`: Validate the FFT length against both sides of the synthesis window.
- **Major** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/LoopMix.kt:278-278`: Do not fall back to a synthetic grid after the measured bar lines.
- **Major** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPlanner.kt:1259-1261`: Use the incoming head tempo as well as its confidence.
- **Minor** `app/src/main/java/com/music/bitchord/BitChordApplication.kt:266-266`: Gate the first Automix model request on the restored offline mode.
- **Minor** `app/src/main/java/com/music/bitchord/playback/AudioCache.kt:2596-2596`: Do not consume an alignment attempt when the first request is refused.
- **Minor** `app/src/main/java/com/music/bitchord/playback/AudioCache.kt:3598-3598`: Install the cancellation watcher before calling `writer.cache()`.
- **Minor** `app/src/main/java/com/music/bitchord/playback/CrossfadeController.kt:3000-3000`: A speed change during loop arming leaves the loop on mismatched tempos.
- **Minor** `app/src/main/java/com/music/bitchord/playback/CrossfadeController.kt:899-899`: Restart the ticker when the mix popup opens while paused.
- **Minor** `app/src/main/java/com/music/bitchord/playback/loopmix/LoopMixSession.kt:243-243`: Gate the handover on a measured incoming offset, or keep the outgoing deck audible until the incoming sink is audible.
- **Minor** `app/src/main/java/com/music/bitchord/playback/smart/TrackAnalyzer.kt:1767-1767`: Keep the waveform available after restoring source-backed analysis.
- **Minor** `app/src/main/java/com/music/bitchord/playback/smart/TrackAnalyzer.kt:1770-1770`: Draw the waveform from the measured rendition.
- **Minor** `native/loopmix/loop_mix_renderer.h:43-43`: Clear the delay state when bypassing the filter.
- **Minor** `native/third_party/signalsmith-linear/approx.h:117-118`: Initialize `state` and `add` before shifting them.
- **Minor** `native/third_party/signalsmith-linear/fft.h:1062-1062`: Use complex storage for the non-split real FFT.
- **Minor** `native/third_party/signalsmith-linear/linear.h:550-555`: Keep the current scratch reservation until the replacement is ready.
- **Minor** `native/third_party/signalsmith-linear/linear.h:602-603`: Check remaining scratch capacity before adding to `start`.
- **Minor** `native/third_party/signalsmith-linear/linear.h:716-716`: Fix the callback-taking reservation overloads.
- **Minor** `native/third_party/signalsmith-linear/linear.h:91-91`: Use the current sample for proxy arithmetic.
- **Minor** `native/third_party/signalsmith-linear/linear.h:96-96`: Implement assignment between split-pointer proxies.
- **Minor** `native/third_party/signalsmith-linear/platform/approx-cmsisdsp.h:11-11`: Convert `unitPolar()` input to degrees and map cosine to the real component.
- **Minor** `native/third_party/signalsmith-linear/platform/approx-cmsisdsp.h:18-18`: Call the cosine kernel from `cos()`.
- **Minor** `native/third_party/signalsmith-linear/platform/approx-cmsisdsp.h:22-22`: Keep the angle when CMSIS reports success.
- **Minor** `native/third_party/signalsmith-linear/platform/approx-cmsisdsp.h:26-26`: Pass the imaginary component first in `arg()`.
- **Minor** `native/third_party/signalsmith-linear/platform/approx-cmsisdsp.h:6-7`: Make the CMSIS `Approx<float, 1>` specialization compile.
- **Minor** `native/third_party/signalsmith-linear/platform/basic-fill-warnings.h:35-35`: Synchronize the warning counters.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-accelerate.h:101-102`: Handle failed Accelerate setup creation before continuing.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-accelerate.h:132-132`: Initialize the float setup handles before they can be moved.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-accelerate.h:220-222`: Make the double-precision FFT wrappers move-only.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-accelerate.h:233-237`: Own the double complex FFT setup during construction.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-accelerate.h:92-92`: Do not retain a released setup if buffer growth throws.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-cmsisdsp.h:1-1`: Add an include guard to `fft-cmsisdsp.h` and stop `approx.h` from pulling in the specializations before the primary templates exist.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-cmsisdsp.h:94-94`: Initialize CMSIS state even when the scalar fallback is selected.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-ipp.h:16-18`: Do not publish a failed IPP setup in release builds.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-ipp.h:266-266`: Remove the aliased `ippsMul_32fc` and `ippsMul_64fc` calls from the interleaved twiddle path.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-ipp.h:330-331`: Clear the IPP state on `resize(0)`.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-ipp.h:47-47`: Reset `initBuffer` after freeing it, or give each init call its own buffer.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-pffft-double.h:27-27`: Release the FFT resources without calling `resize(0)`.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-pffft-double.h:48-59`: Install FFT buffers only after initialization succeeds.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-pffft.h:27-27`: Use cleanup-only destruction in the float wrappers.
- **Minor** `native/third_party/signalsmith-linear/platform/fft-pffft.h:48-59`: Check the float scratch allocations before committing the FFT state.
- **Minor** `native/third_party/signalsmith-linear/platform/linear-accelerate.h:100-100`: Treat a copy to the same buffer as a no-op.
- **Minor** `native/third_party/signalsmith-linear/platform/linear-cmsisdsp.h:443-443`: Preserve the scalar result for negative square-root inputs.
- **Minor** `native/third_party/signalsmith-linear/platform/linear-xsimd.h:104-104`: Calculate alignment padding before advancing a short buffer pointer.
- **Minor** `native/third_party/signalsmith-linear/platform/linear-xsimd.h:790-790`: Skip copies to the same buffer.
- **Minor** `native/third_party/signalsmith-linear/stft.h:222-222`: Count single-sample output advances.
- **Minor** `native/third_party/signalsmith-linear/stft.h:420-422`: Keep the public spectrum unpacked after synthesis.
- **Minor** `native/third_party/signalsmith-linear/stft.h:50-50`: Choose a positive default hop for short blocks.
- **Minor** `native/third_party/signalsmith-linear/stft.h:548-549`: Synthesis-only normalization drops the window indices that a nonzero offset shift removes.
- **Minor** `native/third_party/signalsmith-stretch/signalsmith-stretch.h:202-202`: Apply the seek correction at the playback cursor.
- **Minor** `native/third_party/signalsmith-stretch/signalsmith-stretch.h:444-446`: Flush from the next unread output sample.
- **Minor** `native/third_party/signalsmith-stretch/signalsmith-stretch.h:456-456`: Reset the split scheduler after flushing.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/LoopMix.kt:442-443`: Count partial vocal frames at the search boundaries.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPlanner.kt:1043-1044`: Enforce the four-beat minimum on the final WSOLA overlap.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPlanner.kt:1510-1511`: Keep handoff timing consistent when the clamp shortens a plan.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPlanner.kt:1514-1516`: Limit the end of the incoming overlap to 30 seconds.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPlanner.kt:1637-1644`: Recompute the vocal overlap from the capped incoming cue.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPlanner.kt:575-583`: Fall back when the fixed phrase cannot be snapped to the grid.
- **Minor** `shared/src/commonMain/kotlin/com/music/bitchord/playback/smart/TransitionPolicy.kt:263-263`: Do not count a nonfinite outgoing mask sample as singing.
- **Minor** `shared/src/commonTest/kotlin/com/music/bitchord/playback/smart/AdvancedAutomixPlannerTest.kt:212-212`: Fail the overlap-cap test if the planner refuses the fixture.
- **Trivial** `native/third_party/signalsmith-linear/fft.h:302-302`: Remove the second scratch allocation from the generic `Pow2FFT`.

## #99 — `feat/bitchord-v1.10-features` (5)

- **Major** `app/src/main/java/com/music/bitchord/data/settings/AppSettings.kt:2264-2264`: Premium audio can share one cache entry with anonymous audio.
- **Minor** `app/src/main/java/com/music/bitchord/data/settings/AppSettings.kt:2948-2951`: Cancel in-flight downloads when a collection is deleted.
- **Minor** `app/src/main/java/com/music/bitchord/download/DownloadedPlaylistSync.kt:249-251`: Preserve a disable that lands during the first Liked Music fill.
- **Minor** `app/src/main/java/com/music/bitchord/playback/PlaybackService.kt:7921-7921`: Apply the sleep fade on the audible output or mark it unavailable.
- **Minor** `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/innertube/StreamResolver.kt:303-303`: Guard the cache insertion against concurrent settings invalidation.

## #100 — `feat/bitchord-v1.10-player-buttons` (4)

- **Minor** `sharedUi/src/commonMain/composeResources/values-id/strings.xml:260-260`: Translate the new actions and feedback in all eight locales.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/BestPartPill.kt:185-185`: Scope the heard marker to the current playback occurrence.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/BestPartPill.kt:99-100`: Wait for the stream to stay ready before starting the lookup.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt:2539-2539`: A locked Listen Together listener cannot seek with Best Part, but the pill still dismisses itself on tap.

## #106 — `feat/bitchord-v1.10-automix-ui` (2)

- **Major** `app/src/main/java/com/music/bitchord/playback/smart/AutomixModels.kt:133-134`: Analyses made while a model is missing are never re-run after the model arrives.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/AutoMixArtworkPreferences.kt:61-61`: Do not treat a Canvas URL as a playing Canvas.

## #107 — `feat/bitchord-v1.10-queue` (14)

- **Major** `app/src/main/java/com/music/bitchord/playback/QueueScreenEdits.kt:14-14`: Validate queue identity before using the screen snapshot.
- **Major** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerQueue.kt:556-556`: Resolve queue entry IDs against the live timeline before editing.
- **Minor** `app/src/main/java/com/music/bitchord/ui/components/SongInfoDialog.kt:101-101`: Keep the Retry and Done actions inside the dialog's visible height.
- **Minor** `shared/src/jvmSharedMain/kotlin/com/music/bitchord/data/SongCredits.kt:97-97`: Do not select credits from another queue item.
- **Minor** `shared/src/jvmSharedMain/kotlin/com/music/bitchord/playback/QueueEdits.kt:77-78`: Preserve removed-row order when Undo uses the fallback position.
- **Minor** `sharedUi/src/commonMain/composeResources/values-de/strings.xml:270-270`: Translate the new German actions and feedback.
- **Minor** `sharedUi/src/commonMain/composeResources/values-es/strings.xml:270-270`: Translate the new Spanish actions and feedback.
- **Minor** `sharedUi/src/commonMain/composeResources/values-fr/strings.xml:270-270`: Translate the new French actions and feedback.
- **Minor** `sharedUi/src/commonMain/composeResources/values-he/strings.xml:270-270`: Translate the new Hebrew actions and feedback.
- **Minor** `sharedUi/src/commonMain/composeResources/values-hi/strings.xml:270-270`: Translate the new Hindi actions and feedback.
- **Minor** `sharedUi/src/commonMain/composeResources/values-vi/strings.xml:266-271`: Translate the new queue actions and feedback into Vietnamese.
- **Minor** `sharedUi/src/commonMain/composeResources/values-zh/strings.xml:266-271`: Translate the new queue actions and feedback into Chinese.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerQueue.kt:1043-1044`: Disable the drag handler while its row is swiping.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/QueueSwipeRow.kt:233-233`: Key `pointerInput` on `env` so the gesture handler sees the current reduced-motion setting.

## #108 — `feat/bitchord-v1.10-search-library` (2)

- **Minor** `app/src/main/java/com/music/bitchord/ui/screens/LocalMusicScreen.kt:1534-1534`: Separate releases before comparing disc and track numbers.
- **Minor** `desktopApp/src/main/kotlin/com/music/bitchord/desktop/DesktopPageHost.kt:370-371`: Reset an auth-gated filter when the account signs out.

## #109 — `feat/bitchord-v1.10-lyrics-look` (2)

- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt:2810-2810`: Match the current strip item, not just its index.
- **Trivial** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerLyrics.kt:2513-2515`: Use one word-synced rendering branch.

## #110 — `feat/bitchord-v1.10-your-mixes` (2)

- **Major** `app/src/main/java/com/music/bitchord/ui/MainViewModel.kt:2741-2741`: Bind Radio mix results to the credentials that produced them.
- **Minor** `app/src/main/java/com/music/bitchord/MainActivity.kt:2645-2646`: Drop a mix fetch that finishes after a later playback request.

## test/v3.4 — `already on test/v3.4` (1)

- **Major** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/PlayerControls.kt:295-295`: Restore a listener path to the Automix transition editor, or document its removal.

## #115 — `feat/bitchord-v1.10-automix-ambient` (3) — all fixed in #115 (c9a88941b, 91f687089, 745f9daf9)

- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/ArtworkMeshBackdrop.kt:374-380`: Draw an unrelated incoming blur above the stopped reveal blend.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/MeshGradient.kt:283-283`: Apply a cache hit found after composition.
- **Minor** `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/player/NowPlayingScreen.kt:2311-2311`: Pass the cover-reveal frames to the landscape sleeve.
