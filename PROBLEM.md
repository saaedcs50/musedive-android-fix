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
