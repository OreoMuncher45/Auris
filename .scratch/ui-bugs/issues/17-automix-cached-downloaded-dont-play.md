# 17 — Automix, cached and downloaded songs don't work (GitHub #60)

Status: done (PR #71 merged; downloads part unconfirmed — awaiting reporter log)
Release: v3.3 beta 1
Type: bug
Source: GitHub issue #60 (logs in the issue are truncated)
Platform: mobile (Android)

## Likely cause (from investigation, unconfirmed)
- The cache key changes when a source is substituted (`videoId#alt2`), so cached/downloaded copies aren't found. feat/v4's 891fbc88 and 3c941990 fix cached playback (local only; port the fix, don't push feat/v4).
- Automix is probably switched off while bit-perfect is on.

## Expected
Cached and downloaded songs play offline; Automix works or the app says why it's off.
