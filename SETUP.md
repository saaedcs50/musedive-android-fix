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
service. Verified end to end: 12 tools (read screen, screenshot, tap, type,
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

The Worker code is in [`bridge-worker/`](bridge-worker/) (`src/index.js` +
`wrangler.jsonc`, with a Durable Object named `Phone`).

**Option A — Cloudflare dashboard (no tools to install):**

1. Sign in at dash.cloudflare.com → **Workers & Pages** → **Create** →
   **Worker**. Name it e.g. `musedive-bridge` and deploy the starter.
2. **Edit code**: replace the starter with the full contents of
   `bridge-worker/src/index.js`, then **Deploy**.
3. In the Worker's **Settings → Bindings**, add a **Durable Object**
   binding: variable name `PHONE`, class `Phone`. (If the dashboard asks
   for a migration when you first deploy code with the class, accept it.)
4. In **Settings → Variables and Secrets**, add two **secrets**:
   `MCP_KEY` and `PHONE_KEY` with the values from Step 1.
5. Note your Worker URL, e.g. `https://musedive-bridge.<your-subdomain>.workers.dev`.

**Option B — Wrangler CLI:**

```sh
cd bridge-worker
npx wrangler deploy
npx wrangler secret put MCP_KEY     # paste the MCP key
npx wrangler secret put PHONE_KEY   # paste the phone key
```

`wrangler.jsonc` already declares the Durable Object binding and migration.

**Option C — GitHub Actions:** fork this repo, add repository secrets
`CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`, `MCP_KEY`, `PHONE_KEY`,
then run the **deploy-worker** workflow manually.

Check it: open `https://<your-worker>/status` with header
`Authorization: Bearer <MCP_KEY>` — before the phone connects it returns
`{"phone":false,"tools":0,"last":null}`.

## Step 3 — Build and install the app

**Option A — GitHub Actions:** fork this repo → **Actions** → **build-apk**
→ **Run workflow** → download the `musedive-apk` artifact.

**Option B — locally:** JDK 17+, Android SDK platform android-36,
NDK 27.2.12479018, then:

```sh
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Install the APK on your phone (allow "Install unknown apps" when asked).
On Android 13+, sideloaded apps need **Settings → Apps → MuseDive → ⋮ →
Allow restricted settings** before the accessibility service can be enabled.

## Step 4 — Set up the app (skip pairing)

1. Open MuseDive, read the disclosure, tap **Agree**.
2. Enable the **MuseDive accessibility service** in Settings.
3. **Before any control test**, open the blocked-apps list and exclude your
   sensitive apps: personal WhatsApp, banking apps, wallets.
4. Set MuseDive's battery usage to **Unrestricted**.
5. Skip the pairing step entirely. Tap the **Bridge** button inside the app,
   enter your Worker URL and `PHONE_KEY`, tap **Save and connect**, then
   **Refresh status** until it shows `connected`.

## Step 5 — Connect Muse

Add a custom connector in Muse pointing at your Worker:

- URL: `https://<your-worker>/mcp`
- Authentication: bearer token = your `MCP_KEY`

Then verify: `/status` should now return `{"phone":true,"tools":12,...}`,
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

## Safety

- The owner **Stop** switch (notification / Bridge screen) cuts control
  instantly. Blocked apps are never opened.
- Screen content and screenshots go to your Muse on Meta's servers when a
  command requests them. There is no live stream: the screen is read only
  when a command runs (~2.6 KB for a text read; idle traffic is near zero).
- If a key leaks, rotate **both** Worker secrets and reconnect.
- This is a community fork, not an official Meta product. Updates are yours
  to apply.

## What is missing vs stock MuseDive

Cosmetic only: the avatar presence overlay, the phone appearing as a
registered gadget in Muse's device list, and the `device.guide` tool.
Control and conversation are both fully covered by the combo above.
