# CodeRabbit on 3.2 stable: what was fixed and what is deferred to 3.3

Source: CodeRabbit reviews of #77 (part A), #78 (part B) and #79 (part C), the folder-split review slices of #76 (3.2 stable → main), 2026-11-19. Raw findings (TSV: severity, file, lines, category, title) and the full review text are in `cr-3.2-raw/`.

Rule for 3.2: fix only real bugs that are small, local and low risk. No UI changes without a mock-up. No changes to audio timing, transitions or DAC control that would need a by-ear or hardware re-test. The fixes landed in PR #80 (`fix/v3.2-review-findings`, 27 commits), which is merged into #76.

## Not changed on purpose
- **Vendored JamesDSP** (`app/src/main/cpp/jamesdsp/**`): 265 findings, kept as upstream ships it. Much of it is the EEL2 compiler, the numeric libraries and `_WIN32` code that is never built. Optionally report the genuine ones upstream.
- **Vendored decent-usb-audio-driver**: 36 findings on upstream code. Worth a 3.3 pass with DAC testing: reset of interface 1 regardless of the selected one; URBs freed while still kernel-owned; nominal pacing for feedback-endpoint sinks; integer-PCM alt-setting check; full-speed interval exponent; residual merge pointer/length; scratch-buffer allocation check.
- **Desktop**: deferred to the desktop work, per the user. Real ones: `desktop-windows.yml` skips tests on push (`inputs.run_tests != false` on a push); `verifyNativeLibraries` breaks the documented no-toolchain dev fallback; `DesktopSourceRegistry.resolveLive` sends HTTP(S) episode rows into the race.
- **Split false positives**: "does not compile" or "declare X" findings where the other half lives in another part. #76 compiles.

## Deferred to 3.3 — Auris's own code

### Needs a UI decision or mock-up (user to decide)
- C: AutomixTransitionEditor — release commits more lane movement than drawn (`movedTo(lastX).coerceAtMost(startedAtCue)`); a pan or arriving-lane drag saves the window as an override; the arriving waveform isn't drawn at the planned rate; the waveform moves with the start edge after a manual lane move.
- C: AutomixPanelSheet — a track change inside the debounce loses the edit (or writes it under the wrong id).
- C: NowPlayingScreen `dragQueueIn` — the queue drag hold isn't released when the handler is cancelled (try/finally around onHold).
- C: ThinSlider — jitter while holding turns into a scrub (no touch slop; the timeout restarts on every event).
- B: OnboardingFlow — changing provider in onboarding never relaunches (the scope is cancelled with the wizard).
- B: MainActivity — Replay from Settings → Data doesn't show (rootPageKey order); a tab tap leaves Quick Picks / Continue Listening up; the Classipod branch never renders Equalizer/Replay/Discord/Listen Together/Account.
- B: PlayerPanel — taps reach the page during the open/close animation.
- B: SettingsCustomization — the colour sheet can't scroll on short windows.
- B: SflxAlerts — the install alert says nothing when `network` is empty (which means unrestricted).

### Extension host (sflx)
- **High priority**: SflxVerify grant exchange runs on the main thread for the paste-box, deep-link and WebView link-catching paths. `NetworkOnMainThreadException` is likely swallowed, so those paths probably always fail; only the JS bridge works. Move to Dispatchers.IO and post finishWith to main. Needs a verification re-test.
- Redirects bypass the manifest network allowlist (OkHttp follows them after the interceptors run).
- Signed requests accept any absolute HTTPS endpoint (allowlist bypass for signed-session extensions).
- Segment URLs inside a segmented answer aren't scheme-checked (they go into the HLS playlist).
- `QuickJsExecutor.storage` is never assigned: FileModuleStorage is dead code and extension storage doesn't persist, contrary to the doc. Wire it in or fix the doc.
- The host key reaches user-added and extension sandboxes (`__spine_app`, `context.app`).
- SflxSignedSession races: same-scope records without a shared lock; clear not re-checked under the lock; a late refresh can overwrite a newer session; a grant is acknowledged when saving fails; no retry after bootstrap issues a session.
- SflxVerify: `onNewIntent` ignores a second extension's launch; the page hook drops the callback state; the JS bridge is exposed to every frame.
- SflxHost: the signed-session client is cached by id across gateway changes; remembered rows survive an unload; grant routing reads the challenge twice.
- SflxStore: settings saves aren't atomic; an update deletes the old version before the rename; staging collides with an `<id>.installing` extension; an interrupted install shows a duplicate.
- SflxShim: the Atmos label comes from the request flag or E-AC-3; explicit `success:false` after capture is ignored (looks deliberate).
- SflxPackage: skipped zip entries are still decompressed (CPU only).
- SourceFormats / ModuleManager: `X-Auris-Host` follows a cross-origin redirect.
- Downloader / ModuleSource: proper directory containment for `file:` (3.2 refuses non-network stream URLs at SflxHost.playable).

### Audio path (needs hardware or by-ear testing)
- PrecisionAudioSink: DSP isn't restored when bit-perfect turns off (`dspChain.reset()` zeroes sample rates until the next configure; try `flush()`); ended is reported before USB drains; USB adoption drops one pending block on failure; split-path partial-buffer edge.
- ExclusiveUsbOutput: gain is applied at enqueue (up to ~3 s lag on software gain); the DAC level isn't restored at teardown; the offset is left when SET_CUR fails.
- UacFeatureVolume: an unreadable channel is written to max (**loudness risk**: delete the maxRaw write, test on hardware); accepted without a changed readback; partial stereo write counted as success; microphone FU fallback; L/R balance lost; mute cleared on attach; probe restore not verified.
- UsbDacMonitor: permission and device are chosen with `firstOrNull` (two USB audio devices).
- DeviceCodecs: AC-3 counted as E-AC-3 hardware; Spatializer counted as a decoder (last fallback).
- CrossfadeController: stale plan after the next track is removed; the preview never ends under bit-perfect or party; the preview position is restored after a user seek.
- TrackAnalyzer: a tail result can overwrite the whole result (window between check and commit). AudioDecoder: SampleBuffer isn't pre-sized (peak 2–3× PCM).
- TransitionFilterProcessor: clamp the EQ centre below Nyquist (hardening).
- C: BeatTracker halving loses the downbeat phase; TransitionPlanner: a small tempo gap is treated as the same grid (no stretch; drifts about a beat over 8 bars at 120 vs 124); runway repair vs placement use different beat lengths (float floor gives a plain fade for ~2% of tempos); explicit box span checked after rounding; filter ride can outlast a short incoming track; one bounded offset for both incoming times (display only).

### Sources and playback selection
- AddonSource: a search-row URL ends the tier walk early; the row stream loses its mix metadata. AddonModels: plain AC-3/E-AC-3 counted as Atmos.
- QualityUpgrade: an Atmos upgrade skips the serving addon (deliberate rule; revisit).
- PlaybackStreamResolver / StreamChoice: a disabled pin can be returned; purge bound to the wrong pin; playhead race during the drop.
- SpotifyHomeSource: the match cache isn't tied to source settings. SpotifySearch: fallback only when every tab is empty; one offset for All. SpotifyImporter: YouTube gets only the first query.
- PartySync: the ticker keeps its long background delay after foregrounding.
- Downloads: index writes before the load completes can write `{}` over collections (cold-start window).
- MediaTagger: large fragmented `.m4a` downloads get no `sidx`, so they can't be seeked (~90 MB hi-res FLAC in fMP4). Needs a streaming sidx step.
- Http (C): offline mode doesn't check redirect targets (WebDAV only).
- CanvasArtworkPlayer: a cancelled PixelCopy recycles a bitmap that may still be written.
- AppRelaunch: `AlarmManager.set` is inexact (consider a ProcessPhoenix-style restart).

### Minors and trivials
About 380 Minor/Trivial findings across A/B/C are in `cr-3.2-raw/` and aren't triaged individually. Notable ones: translation fixes (he "bars", de `%%`, ja audio terms), a few RTL layout issues, and accessibility contrast on small hint text.

## Added from the incremental reviews (final 3.2 code: Deezer sandbox, borrowed cache)
- **High priority**: SflxShim placeholder output path is `safeId + '.flac'` whatever the tier, so two tiers within the 5-minute memo share one file. Put the tier in the path; re-test Deezer.
- SflxFiles: strip Authorization/Cookie on cross-host redirect hops (hardening; only the extension's own headers are forwarded today). The folder cap has no reservation between makeRoom and the write (soft cap overshoot).
- SflxHost: a stale load during a reinstall can keep the old pool, allowedHosts and fileCall (add a generation check).
- SflxShim: compare resolved paths (via the native resolver) before materialising a download.
- AudioCache: select and stamp a borrowed copy under one cache lock; the offline fallback can serve an Atmos `#alt2` with Atmos off; retire loan marks on clear/eviction.
- PlaybackService `canCrossfade`: no bit-perfect guard on the version swap (one line; test with exclusive USB).
- ModuleStorage: write failures are swallowed, and `"sflx:" + id` can exceed MAX_ID_CHARS for 60–64-char ids.
- SpotifyToken: key the cached client token by client id; an anonymous harvest while signed in carries the user's cookie (harmless).
- TrackAnalyzer: the "skip queued work while the decoder is held" fix was reverted (it leaked the retry claim and could record an empty analysis); redo it properly with claim release if wanted.

## Part A re-review (tooling and docs)
- native/analyzer/resampler.cpp: near-integer rates are rounded into the polyphase fast path; check that a rounded rate fits in `long` before casting.
- scripts/perf: measure.sh should reset the package match per session and validate playback across the whole interval; threads.sh should measure process CPU independently of surviving threads.
- tools/check_constructor_widths.py: counts array parameters wrongly (each should be one argument word).
- gradle/class-checks.gradle.kts: allow the Windows `py` launcher (desktop work).
- README: CodeRabbit asks to qualify the "JamesDSP used with permission" line. That's a maintainer statement, so it's the user's call.

## From the review of #80 (the fixes themselves)
- SpotifyToken: serialise the signed-in harvest with disconnect (the setting check plus the cookie clear), so a harvest can't write the old sp_dc back into the WebView jar after a disconnect.
- TrackMatcher `score`/`best`: make the main path album-aware for no-vocal markers. A target on an "Instrumental Edition" album can currently match the vocal row with the same title and runtime.

## From the review of #80 after the v2 merge
- **Privacy, priority**: the long-lived Spotify `sp_dc` cookie and the ListenBrainz token live in `bitchord_settings.xml`, which IS backed up (allowBackup=true). Move them into an excluded/auth store. (3.2 now excludes `bitchord_spotify_tokens.xml` and `signed_sessions/`.)
- SpotifyToken: do not hold harvestMutex for the session warm-up after the bearer arrives; reject `isAnonymous == false` in the visitor harvest; add a version generation counter (disk-hit vs forget race); keep the 12 h expiry on a restored session.
- SpotifyGraphQL: forgetClientVersion should compare against the version the refused request sent.
- AddonSource.formatOf / ModuleSource.codecOf: a container MIME type (audio/mp4) should defer to a lossless quality label. This changes ranking, so test on a device.
- SflxVerify: key grant dedupe on grant+state (two extensions with concurrent challenges).
- MainViewModel: a refresh should retire the initial home load's generation; refreshSpotifyHome may set `_homeRaw` without `withoutBlockedArtists()` (verify).
- MainActivity: give `versionAlignmentInProgress` its own owner token.
- tool/fill_missing_locale_strings.py: skip keys the language-level file already translates when regional dirs appear.
- HomeFeedCache: no invalidate path; a header-only/fully-blocked Spotify page leaves an older Spotify snapshot on disk for the next launch (keepHomeCache skips empty pages).
- MainViewModel: call releaseWhenReady() after a late supplement publishes, so a fully blocked core page does not keep the cached home up.
- MainViewModel: add a view-model test (fake YtMusicRepository) for Recents vs Spotify home in both response orders.
