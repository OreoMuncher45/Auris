# CodeRabbit triage — BitChord v1.10 stack (#106–#109 threads), 2026-11-23

Status: ready-for-agent

Threads were raised on pre-rebase commits; verdicts are against the fork tips as of 2026-11-23. Thread IDs are `PRRT_kwDOU1hC4s66` + the suffix shown. A defect owned by a lower layer is fixed in that layer; the listed thread copies live on the upper PRs (#106–#109) and must each be replied to (citing the fix commit) and resolved.

Already handled (replied + resolved): jK88 jLdh jL7c jK4M jL7d jK4N jK4R (already fixed), jK9D jK4o jK9H jK4q jK4d jK4h jK4k (vendored), jK9A jL7Z (not applicable).

## #96 fix/bitchord-v1.10-fixes
| Defect | Threads (PR) | File:line | Sev | Fix |
|---|---|---|---|---|
| Folder continuation inserted into played history | jLdf (107) | PlaybackService.kt `followAutoBrowsePages` ~714 | M | `last` is never compared with `currentMediaItemIndex`. Stop the continuation when `last < currentMediaItemIndex`. |
| Card Play/Shuffle loses to a stale `collectSongs` | jL7E (108) | MainActivity.kt:7186 + `withBrowseSongs` ~2611 | M | Take the `playRequestGeneration` token at tap time and check it before `setShuffleForNextQueue` and before play. |

## #98 feat/bitchord-v1.10-automix — engine/playback (CrossfadeController, LoopMix, policy/planner, sink, renderer)
| Defect | Threads (PR) | File:line | Sev | Fix |
|---|---|---|---|---|
| Late handoff checks the next entry, not the current one | jK80 (106), jL7O (108), jK4I (109) | CrossfadeController.kt:2047 / 845 | H | On `ranOutBeforeHandoff` the outgoing player is already on B, so it compares against C and bails. Pass a "late" flag so `reconcileQueue` compares current entries. |
| `reconcileQueue` returns true for an edit at/before the incoming track | jK83 (106), jLdZ (107), jL7R (108), jK4L (109) | CrossfadeController.kt:2067 | H | The `firstDifference <= currentMediaItemIndex` branch returns `true`; a removed history row comes back. Return `false`. |
| Speed change while loop decks build | jK86 (106) | CrossfadeController.kt:2979 | M | Bail when speed ≠ 1× at build-complete and in `driveLoopArming`. |
| Repeat One not honoured before loop takeover | jLda (107) | CrossfadeController.kt ~3044 | M | Add `out.repeatMode == REPEAT_MODE_ONE` to pre-takeover bail checks. |
| Next entry changes while loop armed | jLdc (107) | CrossfadeController.kt:3052 | M | Recheck next entry before takeover; `loopBail(settle=false)`. |
| Loop handoff not gated on alignment / pending shift | jL7U (108) | CrossfadeController.kt:3102 | M | Design call: require `pendingShift == 0` and an aligned reading, else `loopBail(settle=true)`. |
| Bit-perfect switched on after takeover | jK8r (106) | PrecisionAudioSink.kt:781 | L | Bail in `driveLoopMix`, or reply that a mix under way finishes. |
| Sink position shifts applied when queued, not when heard | jK8s (106), jLdY (107), jL7H (108), jK4D (109) | PrecisionAudioSink.kt:1008 (+856, 1166) | M | Queue (boundary, delta) pairs; apply once delegate position passes the boundary. |
| Position reading relabelled across arms | jK87 (106) | LoopMixPort.kt:117 | L | Capture `generation` before reading the delegate clock; pass to `publishPosition`. |
| `render()` returns Unit when renderer closed | jL7X (108) | LoopMixRenderer.kt:89 | L | Return Boolean; sink treats false as stop/silence. |
| Measured tail falls back to constant grid | jL7m (108) | LoopMix.kt:278 | M | Gate on `side.downbeats.isNotEmpty()`. |
| Outgoing loop uses overall confidence, not tail grid's | jK4v (109) | LoopMix.kt:192 | M | `out.tailBeats?.confidence ?: out.beatConfidence`. |
| Open lyric line's tail escapes vocal mask | jLdu (107) | LoopMix.kt:484 | M | Extend to next line with `certainUntil = start + 2 s`. |
| Tier decision uses tail tempo/confidence for incoming | jL7p (108), jK4w (109) | TransitionPolicy.kt:507 | M | Use `nextAnalysis.headBeats` bpm/confidence when present. |
| Desktop can't render planned rates | jL7o (108) | TransitionPlanner.kt:1195 | L | Pass renderer rate range into the planner (desktop clamps 1.0–1.1×). |

## #98 feat/bitchord-v1.10-automix — analysis/cache/licensing (TrackAnalyzer, AudioCache, NOTICE)
| Defect | Threads (PR) | File:line | Sev | Fix |
|---|---|---|---|---|
| A second `clear()` completes early | jK8t (106) | AudioCache.kt:332 | L | Chain clears through one wipe Job. |
| `remove()` lets a replacement round overwrite a live writer | jK4H (109) | AudioCache.kt:2914 | M | Cancel and join the job under `analysisAdmission` in `remove()`. |
| Partial analysis entry counted against wrong rendition | jL7M (108) | AudioCache.kt:2778 | M | Record which upstream filled the key; clear when it changes. |
| Substitute bytes stored under canonical analysis key | jK8x (106) | AudioCache.kt:2841 | M | Design call: suffixed key vs provenance tag, or reply defending it. |
| Model-window abort not latched | jK9B (106), jLdq (107), jL7l (108) | TrackAnalyzer.kt:1260/1262/1528 | M | Latch abort like Pass 1; return `WholeTrack(null)` or release head claim. |
| In-memory analysis results unbounded | jLdl (107) | TrackAnalyzer.kt:189 | M | Restore bounded LRU + `MemoryPressure` hook dropped by #98. |
| Signalsmith MIT notice not in APK | jK4t (109) | NOTICE:131 | L | Ship licence text as an asset; add an `unzip` check in the workflow. |

## #99 feat/bitchord-v1.10-features
| Defect | Threads (PR) | File:line | Sev | Fix |
|---|---|---|---|---|
| `enqueueAll` reports a duplicate as admitted after failed start | jK8p (106), jL6_ (108) | Downloads.kt:554/583 | M | Dedupe input; on failure return `already − accepted`. |
| In-flight sync recreates a deleted collection | jLdW (107) | Downloads.kt:849 | L | Skip the write when the record is missing and this isn't the first fill. |
| Sleep timer doesn't pause a Cast receiver | jL7b (108) | PlaybackService.kt:7905 | M | Pause through `castPlayback` when active. |

## #106 feat/bitchord-v1.10-automix-ui  (wait for conflict cascade)
| Defect | Threads (PR) | File:line | Sev | Fix |
|---|---|---|---|---|
| DSP-only result saved for good while models missing | jK8- (106), jLdo (107), jL7i (108), jK4X (109) | TrackAnalyzer.kt:520/385/1278 | H | Tag results made without models, don't persist them, drop them + `triedRenditions` when state turns `Ready`. |
| `path()` re-downloads models after Delete | jK89 (106) | AutomixModels.kt:189 | M | `if (!explicit && !smartFadeEnabled) return` in `request()`. |

## #107 feat/bitchord-v1.10-queue  (wait for conflict cascade)
| Queue edits applied by index against a stale snapshot | jLdi (107), jK4U (109) | QueueScreenEdits.kt:14 | H | Always read the live queue; resolve rows by `queueEntryId`. |

## #108 feat/bitchord-v1.10-search-library  (wait for conflict cascade)
| Library search results survive sign-out | jMcd (108) | MainViewModel.kt ~3625 | M | Bump `newestRequestId`, clear Library results in `signOut`, recheck before publishing. |
