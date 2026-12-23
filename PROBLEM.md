# Problem brief: pairing MuseDive without a second device

This repository is a fork of [notef-neighbor/musedive-android](https://github.com/notef-neighbor/musedive-android)
at upstream v0.1.2, plus local changes on top:

- BLE pairing discovery fix: advertise `MuseGadget-XXXXXX` with Link manufacturer
  data (company `0xFFFF`, flag `0x02`), temporary Bluetooth adapter rename/restore.
- Removed `flagRequestAccessibilityButton` (hid the Accessibility Use switch on
  Nubia/RedMagic).
- Optional Shizuku one-tap setup (fixed action list, no arbitrary commands).
- Borrowed-phone relay: a second Android phone advertises/forwards BLE for
  five minutes so the owner phone can pair with the Muse app on itself.

## The blocker

Owner phone: Galaxy Note20 5G (SM-N981U), Android 13. No computer, no Mac.
A brother's phone is available only occasionally.

During the first real pairing trial (2026-12-22), the relay phone advertised
correctly, but the Muse app on the owner phone (Community devices enabled)
showed **"Couldn't get Bluetooth gadgets ready"** and listed no devices.
The same error appeared on the brother's phone with the latest Muse app
(21.0.0.21.138) signed into the same account. Already tried: Nearby devices
and Location permissions, Location → Bluetooth scanning on, Bluetooth toggle,
force-close, cache clear, latest app version on both phones.

So version and single-device causes look ruled out; remaining suspects are
account, network, or Muse server-side gadget readiness (possibly geographic).

## Questions for review

1. Is there any way to complete first pairing with only one phone and no
   computer — e.g. through Shizuku/shell UID, wireless debugging/ADB to the
   same phone, a web flow, or the Muse Pair QR protocol run somewhere else?
2. What does "Couldn't get Bluetooth gadgets ready" actually mean in the Muse
   Android app, and what triggers it? Account entitlement, region, server
   config fetch, or local Bluetooth stack?
3. Any flaw in the relay/BLE advertisement code in this fork that would stop
   discovery once the Muse scanner works?

## Update 2026-12-23: bridge works, side button built, last mile missing

The MCP bridge from Claude's patch is deployed and verified end to end:
Cloudflare Worker `musedive-bridge` (Durable Object) relays MCP tool calls
over WebSocket to MuseDive on the owner's Note20. Muse reads the screen,
taps, types and opens apps through it (12 tools). A side button was then
built into the app (`bridge/SideButton.kt`): avatar edge tab, no blur/dim,
icon-only menu, composer/voice/call panels expanding in place, call
minimizing to the tab with a live badge, size/opacity sliders.

### The remaining problem (owner's actual goal)
Pressing message / voice / call on the side button must complete WITHOUT
opening the Muse app and without leaving the app currently on screen.
Today the composer/voice/call UI exists, but sending opens the Muse app
to finish, because there is no official channel for an external app to post
into a Muse conversation or start its voice call.

### Question for Claude
Design the last mile: a private channel through the existing Worker so a
message/voice note/call from the side button reaches the Muse agent and
the reply appears as an overlay on the current app. Consider: inbox queue
in the Durable Object, how the agent gets woken to read/reply (polling,
hooks, cron), reply delivery back over the existing phone WebSocket as a
new command (e.g. `overlay.reply`), voice recording upload + transcription
+ TTS reply, and a turn-based voice "call" loop. Keep both keys' auth
model, owner Stop switch, and blocked-apps policy intact. Concrete code
(patch) preferred over advice.
