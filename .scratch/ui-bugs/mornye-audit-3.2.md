# Mornye extension audit: Auris 3.2 stable base

- **Base:** `origin/release/v3.2-stable-amazon` at `7bcb9d2a` (3.1 + UI 01–09 + Mornye fixes + PR #68).
- **Date:** 2026-11-19
- **Registry:** `mornyeapp/Mornye-Extension` `registry.json`. 14 entries, all JavaScript, all with matching SHA-256 digests, so Auris offers all 14.
- **Nothing fixed, nothing pushed.** The worktree is back to the base code.

## How it was run

Each package went through Auris's own code on the JVM:

- `SflxStore.install` and `SflxHost.search` / `SflxHost.streamUrl` / `SflxHost.fetchLyrics`.
- `QuickJsExecutor` running real QuickJS (the `quickjs-kt-jvm` build, standing in for `-android`).
- The real `SflxShim.preamble` and `SflxShim.ADAPTER`, the manifest network allowlist, and a real `SflxSignedSession` (session records in a throwaway directory).
- No account anywhere. The one exception is Jellyfin, which needs a server; it was pointed at the Jellyfin project's public demo server with its published demo login.

What the harness adds:

- **Missing-API detection:**
  - Every host namespace (`http file utils storage credentials session auth ffmpeg gobackend matching log crypto`) is wrapped in a Proxy that logs any read of a member the shim doesn't define.
  - After load, every free identifier the script uses is checked with `typeof`.
  - A static scan lists every host call each script makes.
- **Verify:** where the real session client would wait up to 180 s for the listener to verify, the harness treats 25 s of waiting as "not verified" and stops there. Nothing tried to get past a Verify gate, login or DRM.
- **Stream probe:** a 16-byte range GET with the headers the extension asked for. For HLS answers, the init and first segment were fetched instead.
- **Harness-only stand-in:** `android.util.Base64` (the stub android.jar returns null). This is not an Auris gap.

To re-run the harness, use the files in `.scratch/ui-bugs/mornye-audit-3.2-harness/`:

- Apply `build.gradle.kts.patch`.
- Copy `SflxLiveAudit.kt` to `app/src/test/java/com/music/bitchord/audit/` and `Base64.java` to `app/src/test/java/android/util/`.
- Run `SFLX_AUDIT_OUT=… SFLX_AUDIT_PKGS=<dir of .sflx files, with registry.json one level up> ./gradlew -Pbitchord.target=linux :app:testProdDebugUnitTest --tests '*SflxLiveAudit' --rerun`.

**Network caveat.** This test network is in a country where Deezer is not open (Deezer's own `/infos` says `open:false`). Plain `curl` from here gets:

- empty `data` from Deezer search;
- 403 from Bugs;
- "A user is required" from Tidal's public-token search.

Those three results say nothing about Auris. They need a re-check from a network in a supported region.

## Results

| Extension | Kind | Search (no account) | Stream (`getTrackStreamUrl` / `download`) | Missing / stubbed host APIs hit | Verdict |
|---|---|---|---|---|---|
| **YouTube Music** (`ytmusic-spotiflac` 2.4.7) | metadata + download | ✅ 8 tracks | ✅ googlevideo URL, Opus/WebM, needs `User-Agent, Referer, Origin`. Probe: HTTP 206 `audio/webm`, EBML header | none at runtime. `gobackend.getLocalTime` is a stub (home-feed greeting only; Auris never calls it) | **Works** |
| **JioSaavn** 1.0.10 | metadata + download | ✅ 10 tracks | ✅ saavncdn URL, AAC 320 `audio/mp4`. Probe: HTTP 206, `ftyp` | none | **Works** |
| **SoundCloud** 1.0.15 | metadata + download | ✅ 10 tracks. ⚠️ One run in three got 0: SoundCloud served its other homepage variant and the extension found no `client_id` (upstream, intermittent) | ❌ `No supported full SoundCloud stream is available` (fails at once). **Auris bug**, see fix A. With a test-only patch for A: ✅ 12-segment HLS playlist, init and segment HTTP 206 `audio/mp4` | `ffmpeg.convert` stub (post-download, never reached in capture) | **Broken by Auris (fix A)** |
| **Spotify Web** 1.10.6 | metadata only | ❌ 0 tracks: `Failed to get client token: HTTP 400`. **Auris bug**, see fix B. With B applied temporarily: ✅ 10 tracks | n/a (metadata only) | `response.arrayBuffer()` throws `Not implemented` (native-metadata enrichment; Auris doesn't call it). `gobackend.getLocalTime` stub (home feed) | **Broken by Auris (fix B)** |
| **Jellyfin** 1.1.1 | metadata + download + lyrics | ❌ 0 tracks, silently: every request is `Blocked: … not permitted by this extension's manifest`. **Auris bug**, see fix C. With `*` allowed temporarily: ✅ login, 2 tracks | With C: ✅ FLAC 16/44.1 `/Items/{id}/Download` URL plus `X-Emby-Token`. Probe 401, very likely because the public demo account can't download; a real server lets its own user download | `gobackend.getLocalTime` stub (greeting, try/caught) | **Broken by Auris (fix C, plus D on a phone)** |
| **Amazon Music** 2.3.19 | metadata + download | ✅ 2 tracks (the extension returned 10 items; the other 8 are albums/artists, filtered out as intended) | ⛔ stops at **Verify**: `signedFetch` → `VERIFY_REQUIRED` on every tier (flac, opus). Advice shown: "Amazon Music needs verification — Sources → Amazon Music → Verify" | none (`Intl` absent from QuickJS, but guarded; time zone falls back to UTC) | **Search OK, stream needs Verify** |
| **Tidal** 1.2.15 | metadata + download | ❌ `HTTP 401 … /v1/search/tracks`: "A user is required for this endpoint". curl gets the same with both public tokens, so it's upstream/regional, not Auris | ⛔ can't get a track id here. By code, download goes through the signed `api.zarz.moe` resolver, so it would stop at **Verify** | none. `gobackend.getAudioQuality / getLyricsLRC / checkISRCExists` and `file.exists` are stubs (post-download only) | **Not Auris; re-check from a supported region** |
| **Qobuz** 1.2.27 | metadata + download | ⛔ search itself is a signed call: `{"error":"VERIFY_REQUIRED"}`. ⚠️ Auris shows this as **0 results**, not the Verify advice (fix E) | ⛔ **Verify** (same signed session) | none. `gobackend.getAudioQuality / getLyricsLRC / checkISRCExists` stubs (post-download only) | **Needs Verify for everything** |
| **Beatport** 1.0.2 | metadata + download | ⛔ search is signed: `Verification required`. ⚠️ shown as 0 results (fix E) | ⛔ **Verify** | `file.getSize` stub (post-download, guarded) | **Needs Verify for everything** |
| **Deezer** 1.3.12 | metadata + download | ❌ 0 tracks: `api.deezer.com/search` returns empty `data` from this region (curl too). Not Auris | ⛔ Can't test live: no search hit, and the resolver is signed (`api.zarz.moe`), so it stops at **Verify**. ✅ **File-access gap confirmed from code**, see below | `file.transformPatternedBlocks` (stub, **the gap**), `file.delete`, `gobackend.getAudioQuality` (stub, post-download) | **Thread 19 gap confirmed. Needs Verify. Search not testable here** |
| **Apple Music** 1.4.17 | metadata + lyrics | ✅ 1 track (Apple returned 3 items, 1 of them a track). Anonymous developer token found in the web bundle | n/a. Lyrics: `null` with "No Media User Token configured", which needs the listener's own Apple token (account), so not tested | none | **Works (metadata). Lyrics need an account** |
| **Melon** 2.0.7 | metadata only | ✅ 1 track for a specific query | n/a | none | **Works** |
| **Genie** 2.0.7 | metadata only | ✅ 1 track for a specific query | n/a | none | **Works** |
| **Bugs** 2.0.7 | metadata only | ❌ `Bugs HTTP error 403` (curl gets 403 too: regional/bot block) | n/a | none | **Not Auris; re-check from Korea** |

**Missing host APIs, in total.**

- The runtime Proxy logged **no** reads of an undefined host member in any of the 14 extensions.
- The only undefined free global is `Intl` (Amazon, guarded).
- Every stubbed call an extension makes is listed in the table. Apart from Deezer's `file.transformPatternedBlocks`, all of them run after a download finishes, a step Auris skips because it captures the URL, or only in home-feed or enrichment code Auris never calls.

## Deezer (thread 19)

**Confirmed.** For an encrypted descriptor, `download()`:

1. calls `file.download(encryptedURL, …)`;
2. then decrypts with `file.transformPatternedBlocks({algorithm:'blowfish', mode:'cbc', transformEvery:3, …})`;
3. then calls `file.delete`.

Auris's capture stops at step 1, so without thread 19 the player would get Blowfish-striped bytes.

**Other Deezer gaps:**

- **Signed session:** the resolver is a signed `api.zarz.moe` call, so streaming needs **Verify** first. Thread 19 can't be checked end to end without a verified session.
- **`gobackend.getAudioQuality`** is a stub. It only measures the finished file (try/guarded), so the badge falls back to the descriptor's quality. Cosmetic.
- **Region:** Deezer's public search is empty where Deezer isn't open, so listeners there see no results whatever Auris does. Not fixable in Auris.

## Fixes (Auris side)

| # | Problem | Where | Fix | Size |
|---|---|---|---|---|
| **A** | SoundCloud stream always fails | `SflxShim.ADAPTER`, `getTrackStreamUrl`, "ownRow" branch (`options.preparedContext = { track: row, host_track: row }`) | Auris hands its *formatted* search row in as `preparedContext.track`. SoundCloud trusts `preparedContext.track` when the id matches, finds no `media.transcodings`, and gives up. Pass only `{ host_track: row }`, which is what Amazon, Qobuz and Deezer read. Checked: Deezer reads `track \|\| host_track`; JioSaavn falls back to its cache / `getSongService` (at most one extra small request); Tidal and Beatport read other keys. Verified with a test-only patch: stream resolves. | **Small**: 1 line plus an ADAPTER test. Re-run the harness for SoundCloud, JioSaavn and Amazon. |
| **B** | Spotify Web search fails (client token 400) | `QuickJsExecutor.fetchUrlSync`: POST/PUT body built with `"application/json; charset=utf-8".toMediaType()` | OkHttp sends the body's media type and overrides the extension's own `Content-Type: application/json`. Spotify's client-token endpoint answers 400 to `…; charset=utf-8` and 200 to `application/json`. Checked with curl both ways, then with a temporary patch: 10 results. Use the extension's `Content-Type` header when it gives one, and build the body from bytes (`toByteArray().toRequestBody(mediaType)`) so OkHttp doesn't add a charset. This changes every extension's POSTs, which is how the reference host behaves. | **Small**: ~5 lines plus a MockWebServer test. Re-run Amazon and YouTube Music after, since both POST. |
| **C** | Jellyfin can reach nothing | `QuickJsExecutor.mayReach` (and `SflxManifest.allowsHost`) | The manifest grants `"network": ["*"]`, but `"*"` is matched as a literal hostname. Treat a bare `*` as any host. It's an explicit grant, shown at install like any other. | **Tiny**: 1 line in each matcher plus a test. |
| **D** | Jellyfin on a home server (`http://…:8096`) | `AndroidManifest.xml` `usesCleartextTraffic="false"`; `SflxManifest.allowHttp` is parsed but never used | Even after C, a plain-http server is refused by Android on the phone. (Read from the code; the JVM doesn't enforce cleartext rules.) Options: allow cleartext app-wide, gated in `fetchUrlSync` so only extensions that declare `allowHttp` get http URLs; or a network-security-config. This is a security/policy decision for you. Without it, Jellyfin works only over https. | **Medium**: the config is small, but the decision and a device test are the cost. |
| **E** | A search the extension refuses shows "no results" | `SflxHost.ask` → `SflxRows.parse` | An answer like `{"error":"VERIFY_REQUIRED"}` with no tracks is parsed as a successful empty search, so the Verify advice (which `search()` applies only to exceptions) never shows. Qobuz and Beatport search before Verify, and Tidal, Bugs and Spotify failures, all look like "nothing found". (The session client does still open the Verify page itself when the app context is set.) Fix: when the answer has a non-empty `error` and zero rows, return `Result.failure(SflxException(error))`. | **Small**: ~5 lines plus a test. Check that the source ladder still treats it as a miss and moves on. |
| F | Minor shim gaps nobody hits in Auris today | `SflxShim` | `gobackend.getLocalTime` (return `{hour, minute, timezone, offsetMinutes}`) and `response.arrayBuffer()` (byte array of the body; needs a binary-safe bridge). Spotify, YouTube Music and Jellyfin only use them in home feed or enrichment. | getLocalTime: **tiny**. arrayBuffer: **medium** (needs a byte bridge). Optional for 3.2. |
| G | After a failed stream on an unverified extension, every error reads "needs verification" | `SflxHost.streamUrl` → `verificationAdvice` | Seen when an unverified Deezer or Tidal stream failed for a different reason ("No Deezer track match found"). It is accurate in practice, because those extensions need Verify anyway, but it hides the real error. Option: apply the advice only when the error says `VERIFY`/`needsVerification`. | **Small**. Low priority. |

## For 3.2

- **Work today with no account:** YouTube Music (search and stream), JioSaavn (search and stream), Apple Music, Melon and Genie (metadata).
- **Broken by Auris, small fixes (A, B, C):** SoundCloud stream, Spotify Web search, Jellyfin. All three were confirmed working with each fix applied temporarily.
- **Stop at Verify, as designed:** Amazon stream, Qobuz, Beatport, Deezer stream, and Tidal stream (by code). E makes Qobuz and Beatport say so instead of showing an empty search.
- **Can't judge from this network:** Deezer search, Tidal search, Bugs. They need a re-check from a supported region.
