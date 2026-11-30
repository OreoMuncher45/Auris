# 02 — Bit-perfect: reconcile upstream's stack with v2's

Status: implemented-local (not pushed; see Comments 2026-11-17)
Type: task
Branch: `feat/v4-02-bit-perfect`

Upstream: `84c92597` Android 14 bit-perfect mixer · `b5c469be` AAudio exclusive for built-in DACs · `06628ed1` direct USB driver on libusb · `0e675057` drop probe-only USB · `ea2df7e4` return DAC volume on close · `76a4d51e` DAC hardware volume + HUD · `89b73234` volume keys drive DAC · `75152fd3`/`d1789542`/`ce59834f`/`36f10936`/`fd87f8a8`/`815f10f4`/`d4c4fa06` settings/HUD polish · `99885a22` low-spec DAC fix · `ee9129d4` sink fix · `436f9121` ALAC via ffmpeg.
v2 already has `playback/audio/BitPerfectMixer.kt`, `AAudioEvaluation.kt` and `DirectAudioProbe.kt`. Phase 1 (read-only): a gap analysis of upstream vs v2 per capability, plus the battery/CPU cost of each path (libusb isochronous threads, exclusive-mode wake behaviour). Show it to the user before porting. The volume HUD and the settings rows are UI, so they need a mock-up first.

## Comments

### 2026-11-17 — implementation (local only, not pushed)

Status: implemented-local — branch `feat/v4-02-bit-perfect`, 12 commits on `origin/feature/automix-core-v2` (base `acd8562d`; v2 has since gained `bff85212`, which merges cleanly). Not pushed, no PR, CodeRabbit untouched, per the "keep v4 local" instruction. Phase 1 gap table and mock-ups approved ("Approve all").

Build: `:app:assembleDebug` (dev + prod) green. Unit tests: 1426 run, 15 failed, all `LocaleStringsTest` (the known pre-existing 15 locales; this branch adds 15 English-only strings to the same checks). GeniusTest did not run in prodDebug.

Measurement: no device attached, so every battery/CPU figure on device is **unmeasured**. Host-measured: converter CPU; APK native-lib sizes. Wakeup figures for the USB fixes are derived from the code (URB timing), not traced.

#### Draft PR body

**Title:** Bit-perfect: reconcile upstream BitChord's stack with v2's (Android 14 integer mixer, AAudio exclusive, low-spec conversion, DAC volume HUD, USB perf)

**Base:** `feature/automix-core-v2`

##### Summary
v2 already had a working direct-USB driver (decent-player usbdevfs), DAC Feature Unit volume, key routing and ALAC via FFmpeg. So this keeps v2's engine where it was better and brings over upstream's pieces v2 lacked, behind one session seam in `PrecisionAudioSink`.

##### Ported / adapted / skipped
| Upstream | What happened |
|---|---|
| `84c92597` bit-perfect mixer | **Adapted.** New `MixerSession`: own AudioTrack at the track's integer precision. v2's `BitPerfectMixer` still requests, verifies and withdraws. Upstream's `BitPerfectPcm` taken verbatim. |
| `b5c469be` AAudio exclusive | **Ported.** `exclusive_output.cpp` verbatim (LGPL-3.0 header kept), Oboe 1.11.0 pinned, new `AAudioExclusiveSession`, opt-in "Built-in DAC" path. |
| `06628ed1` libusb direct driver | **Skipped.** v2's usbdevfs driver kept, so no duplicate driver, no static LGPL libusb and about 100 KB/ABI saved. Its busy-poll and allocations fixed instead (perf commits). |
| `0e675057` drop probe-only USB | **Adapted.** Probe stubs deleted. The negotiator and status no longer claim DIRECT_USB before the session opens. |
| `ea2df7e4` DAC volume on close | **Adapted** to v2's offset model. Teardown writes the DAC's base level back, which also stops reopens from stacking cuts. |
| `76a4d51e` DAC volume + HUD | **Adapted.** v2's level model kept. HUD rebuilt draw-only. DAC volume slider row added. |
| `89b73234` volume keys in dialogs | **Not needed.** v2's player and settings live in the activity window. |
| `75152fd3` `d1789542` `ce59834f` `36f10936` `fd87f8a8` `815f10f4` `d4c4fa06` polish | **Adapted** into the settings rows and HUD per the approved mock-up. The frosted alert, Atmos "ready" gating and output-name shine are not ported (out of this ticket's UI scope). |
| `99885a22` low-spec DAC | **Adapted.** `DacFormatConverter` verbatim. New `DacFit` in the sink, so it works on all three paths. Opt-in, never reported bit-perfect. |
| `ee9129d4` sink fix | **Not ported.** It patches upstream's own `BitPerfectAudioSink`, which v2 doesn't use. |
| `436f9121` ALAC via ffmpeg | **Kept v2.** v2 already routes ALAC (and more) to FFmpeg. |
| `32688d33` (from ticket 01) | **Not ported** (forced float on hi-res BT). Checked: v2 sends 24-bit intact over BT whenever Output precision is 32-bit float, and 16-bit only when the user picks 16-bit. No truncation found that disrespects the setting. |

##### Commits
1. `perf(usb)`: sleep in poll() for URB completions instead of spinning
2. `perf(usb)`: reuse PCM buffers on the direct-USB write path
3. `perf(usb)`: park the direct-USB writer during a pause
4. `refactor(audio)`: drop the probe-only USB code and its false "Direct USB" label
5. `fix(usb)`: return the DAC to its own level when the exclusive session ends
6. `feat(audio)`: bring over upstream's lossless PCM helpers and DAC format converter
7. `refactor(audio)`: drive the exclusive output through an ExclusiveSession
8. `feat(audio)`: Android 14 bit-perfect mixer at the track's integer precision
9. `feat(audio)`: AAudio exclusive bit-perfect output for built-in DACs
10. `feat(audio)`: opt-in conversion for lower-spec DACs on every exclusive path
11. `feat(settings)`: bit-perfect status, path, DAC volume and conversion rows
12. `feat(ui)`: show the volume HUD when the volume keys move the app's own level

##### Performance
| Item | Before | After | How known |
|---|---|---|---|
| Direct-USB writer wakeups, steady playback | up to ~8000/s (`usleep(125)` + `REAPURBNDELAY` while the 80-URB ring is full) | ~1000/s (one per URB completion, 1 ms each, via `poll()` POLLOUT) | derived from code; **unmeasured on device** |
| Direct-USB writer wakeups, paused | ~50/s (20 ms wait + pump) | ~1/s after a 200 ms drain | derived; **unmeasured** |
| Direct-USB allocations per Media3 buffer | 1 array + 1 `QueuedPcm` (Kotlin), malloc/free merge buffer (native), possible JNI array copy | 0 at steady state (pooled ≤48 chunks, persistent merge buffer, `GetPrimitiveArrayCritical`) | code; **unmeasured** |
| Route-change cost | USB descriptor walk on every route change | none | code |
| Android 14 mixer path | — | +0 threads; quarter-second AudioTrack buffer | **unmeasured** |
| AAudio exclusive path | — | +1 RT callback thread while playing. MMAP burst servicing (~ms), no offload, so higher screen-off draw while it plays. Pause stops callbacks. | **unmeasured** (no DAP) |
| APK native size | — | `libbitchord_exclusive.so`: 589 KB arm64 / 349 KB armv7 / 564 KB x86_64 (stripped), ~160–200 KB compressed per ABI | measured (build output) |
| Low-spec converter CPU (stereo 24→16-bit) | — | host JVM, one desktop core: 44.1→48 kHz 1.5%, 96→48 kHz 2.6%, 192→48 kHz 5.7%. Expect several× on a phone little core. Only while converting. | measured on host |
| Volume HUD | no HUD | 1 fixed node; animations read only in graphicsLayer/draw; 0 per-frame allocation; nothing composed until a key press; no frames requested while hidden | code; recomposition count/gfxinfo **unmeasured** (no device) |
| Settings fade | — | alpha read only in graphicsLayer (draw-only) | code |

##### Notes for review
- Oboe is fetched at CMake configure time (pinned SHA-256), as upstream does.
- Pipeline dialog: the existing exclusive row now names AAudio when that path is live (text only).
- HUD deviates from the mock-up in one way: a solid translucent capsule instead of backdrop blur, to keep the width animation draw-only.
- 15 new English strings; translations follow the usual locale pass.
- Device testing by testers per the usual process: a USB DAC (direct and Android 14 mixer), a DAP with a wired output (Built-in DAC), and a 48 kHz-only dongle with Convert on.

**2026-11-17: user accepted the HUD deviations** (solid translucent fill instead of blur; 15 volume steps instead of 16). Translations for the 15 new strings are left out at the user's request.
