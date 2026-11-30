# Leftover CodeRabbit items in merged #98/#99 code (still real on test/v3.4)

Status: ready-for-agent
Found: 2026-11-29 by the #100 owner while auditing #100's old review bodies
(see https://github.com/OreoMuncher45/Auris/pull/100#issuecomment-7254456845).
These need one follow-up PR based on origin/test/v3.4, not #100 changes.

1. CrossfadeController.kt:2391-2396 / :2686: mix view sized by the planned fade, not effectiveFadeSpan.
2. PlaybackService.kt:1553 + CrossfadeController.kt:987: paused AutoMix marker goes stale when only the next track is removed while paused.
3. AutomixAnalysisSource.kt:36-40 (TrackAnalyzer.kt:1093): a plain video-id cache entry is treated as the YouTube copy.
4. AnalysisStore.kt:330: vocal mask rounded across the 0.25 threshold.
5. AudioDecoder.kt:60/:288: pre-allocates up to 2^25 samples per channel for long regions.
6. TransitionPlanner.kt:110: live regex misses "Live & Acoustic".
7. LoopMixTest.kt:341: negative case changes more than the vocal mask (test nit).
8. QueueShuffleTierTest: bypasses the real header path (test only).
9. PlayerState.kt:246-248: last-cover holder set in remember, not in a SideEffect.
10. PlayerState.kt:196-205/249-256: if cover B fails its first load, held-over cover A flashes.
11. DownloadedPlaylistSync.kt:249/:369: Liked Music opt-out enqueue race; `setKeepLiked` writes under `likedSwitchLock` but `admit` checks `stillWanted` and enqueues without it (CodeRabbit, #100 comment 7254553971, original r4656678606).
Check (not a defect): MediaBrowserCompat A→B→A session-switch integration test for Auto search delivery: no stale rows reach the browser (#100 comment 7254553971).

12. LocalMediaRepository.kt:310 `trackArtworkUrl`: per-track /albumart has no album-art fallback, covers can go blank on Android 12; carry ALBUM_ID, fall back to content://media/external/audio/albumart/<id>.
13. PlaybackService.kt:~10084 / EmbeddedLyrics.kt:94: untimed embedded lyrics drive the notification lyric line; require isSynced.
14. SourceResolver.kt:~462 `findYouTubeMatch`: analysis substitute search can pick another artist's same-title, same-length upload; filter by sharesArtist.
15. AutoMixVisualState.kt:96-104 + AutoMixVisualFeed.kt:61-65: reveal extrapolated from progress 0, can start before the feed and be cut when the window shrinks; gate on progress > 0.
16. AudioDecoder.kt:321-344 `decodeRaw`: opens extractor and codec before its first abort check; check before each.
17. AutomixModels.kt `isPresent`: size-only check accepts a damaged right-size file; cached SHA-256 keyed by (path, length, mtime), hashed once per change.
18. PlaybackService.kt:~2470 `startStationFromSession`: compares mediaId, not the queue occurrence; compare queueKey().
19. AppSettings `readAll()`/`reload()`: offline mode not restored on backup import, import can start the AutoMix model download offline; read KEY_OFFLINE_MODE into offlineModeFlow in readAll().
(12–19 found by the #106–#110 owner in old review bodies.)

20. TransitionPlanner ~1671-1696 (isUnmixablePair path): fallback fade can still play into silence when the skip cap moves the cue earlier.
21. TransitionPlanner ~634-637 / ~1461: incoming track stretched even when its beat grid is untrusted; only tempo reachability checked.
22. TransitionPlanner:440 (unmatched branch): handoff can come before the incoming cue (scheduledHandoffTime = incomingDropTime, can be 0.0).
23. MainActivity ~2093: play-request generation not rechecked after beginRadioQueue() suspends.
24. AutomixMigration.kt:81-97: deleting legacy automix-profiles breaks a code rollback (decline unless keeping is trivial).
25. AutomixModels install(): initial Ready published outside synchronized(lock); racing delete() leaves Ready over Missing.
26. CrossfadeController:778-779: marker ticker doesn't restart on a paused item change.
27. CrossfadeController:2465/2512 / TrackAnalysisState:124: old-window waveform published after a same-pair replan (job matched by mediaId only).
28. AutoBrowseContexts:116: INDEX_UNSET picks a later Android Auto row.
29. AddonClient:159: parameter boundaries not encoded in the cache key.
30. JamInvite:23: code validated before uppercasing (ß → SS); validate the normalised value.
31. LyricClock:136-137: a stall then a pause under 1,000 ms leaves lyrics behind.
32. AnalysisStore:174: prune() outside save's runCatching (low impact).
33. AutomixMigrationTest:89/97/134: build fixtures under analysisHome, not the retired name (test only).
34. QueueShuffleTierTest:32-35: production header-play path (test only; likely same as item 8).
35. FloatDspChainTest:306: also assert peakOf(mixed) > 0.5f (test only).
(20–35 from the #107–#110 body audits. PlaybackService addCached tier/entry-id item is fixed on #107 in 28f11fe3a; not duplicated here.)

In progress: branch fix/bitchord-v1.10-review-leftovers (base origin/test/v3.4), owned by the #100 thread.
