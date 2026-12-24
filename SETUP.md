# Single-phone setup: MuseDive without a second device

Run MuseDive on one Android phone — no Mac, no second phone, no Bluetooth
pairing. Instead of registering the phone as a Muse gadget over BLE, the app
connects to Muse as a **custom MCP connector** through a Cloudflare Worker
you own:

```
Muse  ←  Cloudflare Worker  ←  internet  ←  MuseDive on your phone
```

The phone opens an outbound WebSocket to the Worker, so no port forwarding,
static IP or second device is needed. Muse's screen/control commands are
relayed through the Worker and executed by MuseDive's existing accessibility
service. 12 tools (read screen, screenshot, tap, type,
swipe, keys, open apps, device health).

> Why not Bluetooth? Gadget pairing needs the phone to advertise
> `MuseGadget-XXXXXX` over BLE and Muse to discover it. A phone cannot
> discover its own advertisement, so pairing always needs a second party.
> This route skips pairing entirely.

## What you need

- An Android phone (Android 8.0+, 11+ for screenshots, 13+ recommended)
- Your own Muse, with custom connectors available
- A free Cloudflare account (create one at dash.cloudflare.com if needed)
- This repository

## Step 1 — Generate two keys

You need two different long random secrets:

- `PHONE_KEY` — authenticates your phone to the Worker
- `MCP_KEY` — authenticates Muse to the Worker

Generate each one with any password generator (48+ random characters).
**These keys are the keys to your phone.** Anyone who has the Worker URL and
a key can control the phone. Never publish them, never reuse one for both.

## Step 2 — Deploy the Worker

The Worker code is in [`bridge-worker/`](bridge-worker/), with a Durable Object named `Phone`. Creating a Durable
Object class needs `wrangler deploy`; pasting the code into the dashboard editor does not work.

**Option A — GitHub Actions (works from a phone browser):**

1. Fork this repo, open **Actions** in your fork and enable workflows.
2. In the Cloudflare dashboard open **Workers & Pages** once and choose your `workers.dev` subdomain.
3. Copy your **Account ID**, and create an API token from the **Edit Cloudflare Workers** template.
4. In the fork, **Settings → Secrets and variables → Actions**, add `CLOUDFLARE_API_TOKEN`,
   `CLOUDFLARE_ACCOUNT_ID`, `MCP_KEY` and `PHONE_KEY`.
5. Run the **deploy-worker** workflow. Your Worker URL is
   `https://musedive-bridge.<your-subdomain>.workers.dev`.

**Option B — Wrangler CLI (on a computer):**

```sh
cd bridge-worker
npx wrangler deploy
npx wrangler secret put MCP_KEY     # paste the MCP key
npx wrangler secret put PHONE_KEY   # paste the phone key
```

From a computer you can check the Worker; before the phone connects it returns
`{"phone":false,"tools":0,"last":null}`:

```sh
curl -H "Authorization: Bearer <MCP_KEY>" https://<your-worker>/status
```

## Step 3 — Build and install the app

**Option A — GitHub Actions:** in your fork, **Actions** → **build-apk** → **Run workflow** → download the
`musedive-apk` artifact.

**Option B — locally:** JDK 17+, Android SDK platform android-36, NDK 27.2.12479018, then:

```sh
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Install the APK on your phone (allow "Install unknown apps" when asked).
On Android 13+, sideloaded apps need **Settings → Apps → MuseDive → ⋮ →
Allow restricted settings** before the accessibility service can be enabled.

### Updating without losing settings

Android installs an update only if it is signed with the same key as the installed app. **Do not uninstall to
force an update:** that erases the Worker URL, phone key and blocked apps.

To make GitHub Actions builds update in place, add these repository **Secrets** (Settings → Secrets and
variables → Actions) once, from the keystore of the build you installed — never commit the keystore itself:

- `MUSEDIVE_KEYSTORE_BASE64` — `base64 -w0 your.keystore`
- `MUSEDIVE_KEYSTORE_PASSWORD`
- `MUSEDIVE_KEY_ALIAS`
- `MUSEDIVE_KEY_PASSWORD`

Without them CI still builds, but with a throwaway debug key that will not update an existing install.

## Step 4 — Set up the app (skip pairing)

1. Open MuseDive, read the disclosure, tap **Agree**.
2. Enable the **MuseDive accessibility service** in Settings.
3. Set MuseDive's battery usage to **Unrestricted**.
4. **Skip** the pairing step, continue to the last setup page and tap **Home**.
5. **Before any control test**, open **Details** → blocked apps and tick your
   sensitive apps: banking apps and wallets (add personal WhatsApp only if you want
   Muse kept out of it; the Context Collector reads its notifications either way
   when Notification Access is granted).
6. Tap the **Bridge** button inside the app,
   enter your Worker URL and `PHONE_KEY`, tap **Save and connect**, then
   **Refresh status** until it shows `connected`.

## Step 5 — Connect Muse

Add a custom connector in Muse pointing at your Worker:

- URL: `https://<your-worker>/mcp`
- Authentication: bearer token = your `MCP_KEY`

Then verify: the Bridge screen shows `connected`, Muse lists 12 tools,
and asking Muse to read your screen should return the text on it.

## Step 6 — Talk to Muse from any screen (no button needed)

The bridge lets Muse act on your phone; it does not add a talk button.
For that, use Android's built-in route:

1. Set the **Muse app as your default assistant app**
   (Settings → Apps → Default apps → Digital assistant app).
2. Bind assistant invocation to a swipe gesture, e.g. with Samsung
   **One Hand Operation+**.

One swipe from any screen opens Muse with photo, files, voice call, voice
message and text — all landing in your real Muse conversation.

## Step 7 — Context Collector (maximum owner context)

MuseDive can also collect the owner's own usage context so Muse always knows what is
happening on the phone, without being asked each time. It collects, redacts, queues locally
(7 days max), and uploads an hourly batch to the Worker; Muse pulls it with the
`context_pull` MCP tool. Collection and summarisation only — it never sends or replies to
anyone, and WhatsApp Web is never opened.

What is collected (each source has its own switch; all default ON by the owner's order):

- **Notifications** — every notification, including personal WhatsApp, with app, title, text,
  sender/conversation when provided, and time. One-time codes, passwords and full
  card/account numbers are replaced with `[redacted]` **before** storage; banking/wallet
  notifications keep only the app and title.
- **App usage** — per-app foreground time, opens and sessions over the last 24h (UsageStats).
- **Foreground app/screen** — app + window title on meaningful changes via the accessibility
  service, throttled. Never node text, never password fields; blocked apps (banking,
  Vodafone Cash) contribute their package name only.
- **Device state** — battery/charging, network kind, now-playing media, and last known
  location as a place label (no continuous GPS).

Phone setup, in order:

1. Install the update **over** the existing app (same signing key; never uninstall).
2. Open MuseDive → **Bridge** → **مراقبة السياق (Context Collector)**.
3. Tap **صلاحية الإشعارات** and enable MuseDive under Notification Access.
4. Tap **صلاحية استخدام التطبيقات** and enable MuseDive under Usage Access.
5. Optionally grant **الموقع** (last known place only) and confirm the accessibility
   service is on.
6. The screen shows pending/uploaded counters, missing permissions, per-source switches,
   stop-all, clear-data, and upload-now. The global **Stop** switch also stops collection.

Worker side: the phone POSTs batches to `/context-push` (authenticated with `PHONE_KEY`);
events are stored in the `Phone` Durable Object's SQLite table, deduplicated by event id,
kept at most 7 days. Muse calls `context_pull` (authenticated with `MCP_KEY` through the
normal `/mcp` route) with `since=<last watermark>`; pulled events are marked and never
served again. **Redeploy the Worker** (Step 2) after updating this code — until then uploads
fail with HTTP 404 and events stay queued on the phone.

## Safety

- The owner **Stop** switch (notification / Bridge screen) cuts control
  instantly. Blocked apps are never opened.
- Screen content and screenshots go to your Muse on Meta's servers when a
  command requests them. There is no live stream: the screen is read only
  when a command runs. `phone_screen` is text-only unless the call sets
  `include_image=true`.
- While any app is blocked, the bridge also refuses to read or touch the
  notification shade and popups. Widgets and the recent-apps screen can
  still show a blocked app's content.
- If a key leaks, rotate **both** Worker secrets and reconnect.
- This is a community fork, not an official Meta product. Updates are yours
  to apply.

## What is missing vs stock MuseDive

Cosmetic only: the avatar presence overlay, and the phone appearing as a
registered gadget in Muse's device list.
Phone control and conversation are both fully covered by the combo above.
