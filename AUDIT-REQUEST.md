# Audit request for Claude (2026-12-23)

Please review the whole bridge addition and the latest single-icon fix
before the owner installs the new APK. He is worried an update could wipe
the working setup (Worker URL, phone key, blocked apps, accessibility
state) and force a full redo.

## What changed in the latest commit

"Single launcher icon: open Bridge from inside the app" — 3 files:

- `app/src/main/AndroidManifest.xml`: `BridgeActivity` lost its
  MAIN/LAUNCHER intent-filter and is now `exported=false`. Reason: with two
  launcher activities, Samsung's launcher stored both home shortcuts against
  the package, so both icons opened `MainActivity`; the Bridge screen was
  only reachable from the app drawer search.
- `app/src/main/kotlin/gg/neighbor/musedive/ui/MainActivity.kt`: a "Bridge"
  button at bottom-end opens `BridgeActivity` from inside the app.
- `SETUP.md`: wording updated to match.

## Facts already verified locally

- Package `gg.neighbor.musedive`, versionCode 102, versionName 0.1.2 —
  unchanged across test4/test7/test8 APKs.
- The built APK now has exactly one launchable activity:
  `gg.neighbor.musedive.ui.MainActivity`.
- Bridge settings live in SharedPreferences file `bridge`
  (`Bridge.kt`, `BridgeActivity.kt`, `BridgeReceiver.kt`), untouched by
  this change. An in-place update keeps app data.
- Signing: test7 and test8 share debug cert SHA-256
  `027805255f791f8ccda74144f23f126a9e7cf55b3ae8f4c489c92b6bef878faa`.
  **test4 was signed with a different debug cert**
  (`c798f0959ca25030e9159d640818f27e42a31e0265ecc5ff1f44b086419afda0`),
  apparently from an earlier build environment. If the phone still runs a
  test4-lineage build, Android will refuse the in-place update with a
  signature mismatch — install fails, nothing is wiped, but the owner must
  NOT uninstall to force it (that would erase the bridge settings).
- Bridge is live right now: Worker `/status` = phone connected, 12 tools;
  `device_health` = accessibility enabled, not paused.

## Questions

1. Review `bridge/` (Bridge.kt, BridgeActivity.kt, BridgeReceiver.kt) and
   `bridge-worker/src/index.js` end to end: auth on both keys, owner Stop
   switch, blocked-apps enforcement, reconnect behaviour. Any flaw?
2. Does the single-icon change have any side effect on the accessibility
   service lifecycle or the bridge start/stop path
   (`PilotAccessibilityService`)?
3. Safest update path given the two signing certs: how can the owner tell
   which lineage is installed before attempting the update, and if it is
   the old cert, how to migrate without losing bridge settings?
4. Anything in `SETUP.md` that would break for a first-time user following
   it literally (dashboard Worker creation, Durable Object binding and
   migration, secrets, connector setup)?
