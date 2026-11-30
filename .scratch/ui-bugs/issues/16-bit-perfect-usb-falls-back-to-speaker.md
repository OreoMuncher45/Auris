# 16 — Bit-perfect: audio switches to the phone speaker after granting USB access (GitHub #49)

Status: done
Release: v3.3 beta 1
Type: bug
Source: GitHub issue #49 (Samsung USB-C earphones)
Platform: mobile (Android)

## Likely cause (from investigation)
`UsbAudioDevice.openDevice` force-claims the USB interfaces, so Android drops its own USB audio output; when the direct path then fails, playback goes to the speaker. BitChord's DAP_EXCLUSIVE AAudio mode never claims the device.

## Expected
Granting USB access never sends audio to the speaker. If the bit-perfect path can't run on the device, playback stays on the USB earphones through Android's normal output, and the user is told bit-perfect isn't active.
