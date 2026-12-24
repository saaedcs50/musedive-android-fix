import { DurableObject } from "cloudflare:workers";

const json = (body, status = 200) => Response.json(body, { status });

export default {
  async fetch(req, env) {
    const path = new URL(req.url).pathname;
    const key = { "/mcp": env.MCP_KEY, "/status": env.MCP_KEY, "/phone": env.PHONE_KEY, "/phone-status": env.PHONE_KEY, "/context-push": env.PHONE_KEY, "/context-delete": env.PHONE_KEY }[path];
    if (key === undefined) return new Response("not found", { status: 404 });
    if (!key || req.headers.get("Authorization") !== `Bearer ${key}`) return new Response("unauthorized", { status: 401 });
    return env.PHONE.get(env.PHONE.idFromName("main")).fetch(req);
  },
};

export class Phone extends DurableObject {
  pending = new Map();
  last = null;
  repliedAt = 0;

  async fetch(req) {
    const path = new URL(req.url).pathname;
    if (path === "/phone") {
      if (req.headers.get("Upgrade") !== "websocket") return new Response("websocket only", { status: 426 });
      for (const old of this.ctx.getWebSockets()) old.close(4000, "replaced");
      const [client, server] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(server);
      return new Response(null, { status: 101, webSocket: client });
    }
    if (path === "/status" || path === "/phone-status") {
      return json({ phone: !!this.socket(), tools: Object.keys((await this.ctx.storage.get("tools")) || {}).length, last: this.last, context_pending: this.contextPending() });
    }
    if (path === "/context-delete") {
      if (req.method !== "POST") return new Response(null, { status: 405 });
      return json(this.contextDelete());
    }
    if (path === "/context-push") {
      if (req.method !== "POST") return new Response(null, { status: 405 });
      let body;
      try { body = await req.json(); } catch { return json({ error: "bad json" }, 400); }
      return json(this.contextPush(Array.isArray(body.events) ? body.events : []));
    }
    if (req.method !== "POST") return new Response(null, { status: 405 });
    let msg;
    try { msg = await req.json(); } catch { return json({ error: "bad json" }, 400); }
    if (msg.id === undefined) return new Response(null, { status: 202 });
    const reply = (result) => json({ jsonrpc: "2.0", id: msg.id, result });
    if (msg.method === "initialize") {
      return reply({ protocolVersion: msg.params?.protocolVersion || "2025-03-26", capabilities: { tools: {} }, serverInfo: { name: "musedive", version: "1.0" } });
    }
    if (msg.method === "ping") return reply({});
    if (msg.method === "tools/list") return reply({ tools: await this.tools() });
    if (msg.method === "tools/call") return reply(await this.call(msg.params?.name, msg.params?.arguments || {}));
    return json({ jsonrpc: "2.0", id: msg.id, error: { code: -32601, message: "method not found" } });
  }

  socket() { return this.ctx.getWebSockets().find((s) => s.readyState === 1); }

  // ---- Context Collector store: hourly batches from the phone, pulled by Muse. ----
  contextTable() {
    this.ctx.storage.sql.exec(
      `CREATE TABLE IF NOT EXISTS context_events(
        seq INTEGER PRIMARY KEY AUTOINCREMENT,
        id TEXT UNIQUE NOT NULL,
        ts INTEGER NOT NULL,
        type TEXT NOT NULL,
        pkg TEXT, title TEXT, body TEXT, extra TEXT,
        pulled INTEGER NOT NULL DEFAULT 0,
        received_at INTEGER NOT NULL,
        leased_until INTEGER NOT NULL DEFAULT 0
      )`
    );
    // Migrate pre-test15 tables.
    const cols = [...this.ctx.storage.sql.exec("PRAGMA table_info(context_events)")].map((r) => r.name);
    if (!cols.includes("leased_until")) {
      this.ctx.storage.sql.exec("ALTER TABLE context_events ADD COLUMN leased_until INTEGER NOT NULL DEFAULT 0");
    }
  }

  // 7-day retention is enforced on every push/pull/delete/status AND by a daily
  // Durable Object alarm, so it holds even if no new batches ever arrive.
  contextCleanup() {
    this.contextTable();
    this.ctx.storage.sql.exec(
      "DELETE FROM context_events WHERE ts < ?", Date.now() - 7 * 24 * 60 * 60 * 1000);
  }

  async ensureAlarm() {
    const current = await this.ctx.storage.getAlarm();
    if (!current) await this.ctx.storage.setAlarm(Date.now() + 24 * 60 * 60 * 1000);
  }

  async alarm() {
    this.contextCleanup();
    await this.ctx.storage.setAlarm(Date.now() + 24 * 60 * 60 * 1000);
  }

  contextDelete() {
    this.contextTable();
    const before = this.ctx.storage.sql.exec("SELECT COUNT(*) AS n FROM context_events").one().n;
    this.ctx.storage.sql.exec("DELETE FROM context_events");
    return { ok: true, deleted: before, pending: 0 };
  }

  contextPush(events) {
    this.contextCleanup();
    this.ensureAlarm();
    const sql = this.ctx.storage.sql;
    const now = Date.now();
    let stored = 0;
    for (const e of events.slice(0, 500)) {
      if (!e || typeof e.id !== "string" || typeof e.ts !== "number" || typeof e.type !== "string") continue;
      const before = sql.exec("SELECT COUNT(*) AS n FROM context_events WHERE id = ?", e.id).one().n;
      sql.exec(
        "INSERT OR IGNORE INTO context_events(id, ts, type, pkg, title, body, extra, received_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        e.id, e.ts, e.type,
        typeof e.pkg === "string" ? e.pkg : null,
        typeof e.title === "string" ? e.title.slice(0, 500) : null,
        typeof e.body === "string" ? e.body.slice(0, 4000) : null,
        e.extra === undefined ? null : JSON.stringify(e.extra).slice(0, 8000),
        now,
      );
      if (!before) stored++;
    }
    return { ok: true, stored, pending: this.contextPending() };
  }

  contextPending() {
    this.contextCleanup();
    return this.ctx.storage.sql.exec("SELECT COUNT(*) AS n FROM context_events WHERE pulled = 0").one().n;
  }

  // Pull leases events for 10 minutes instead of marking them pulled: only an explicit
  // context_ack confirms receipt. Unacked events are re-served after the lease expires.
  contextPull(args) {
    this.contextCleanup();
    this.ensureAlarm();
    const sql = this.ctx.storage.sql;
    const now = Date.now();
    const since = Number.isFinite(args.since) ? Math.max(0, Math.floor(args.since)) : 0;
    const limit = Math.min(500, Math.max(1, Math.floor(args.limit) || 200));
    const rows = [...sql.exec(
      "SELECT seq, id, ts, type, pkg, title, body, extra FROM context_events WHERE pulled = 0 AND leased_until <= ? AND seq > ? ORDER BY seq ASC LIMIT ?",
      now, since, limit,
    )];
    const events = rows.map((r) => ({
      seq: r.seq, id: r.id, ts: r.ts, type: r.type, pkg: r.pkg, title: r.title, body: r.body,
      extra: r.extra ? JSON.parse(r.extra) : null,
    }));
    const watermark = rows.length ? rows[rows.length - 1].seq : since;
    if (rows.length) {
      sql.exec("UPDATE context_events SET leased_until = ? WHERE pulled = 0 AND seq <= ? AND seq > ?",
        now + 10 * 60 * 1000, watermark, since);
    }
    return { events, watermark, pending: this.contextPending(), ack_required: rows.length > 0 };
  }

  contextAck(args) {
    this.contextCleanup();
    const watermark = Number.isFinite(args.watermark) ? Math.max(0, Math.floor(args.watermark)) : 0;
    this.ctx.storage.sql.exec(
      "UPDATE context_events SET pulled = 1, leased_until = 0 WHERE pulled = 0 AND seq <= ?", watermark);
    return { ok: true, watermark, pending: this.contextPending() };
  }

  async tools() {
    const defs = (await this.ctx.storage.get("tools")) || {};
    const phoneTools = Object.entries(defs).map(([name, d]) => ({
      name: name.replaceAll(".", "_"),
      description: d.description,
      inputSchema: { type: "object", properties: { ...d.required, ...d.optional }, required: Object.keys(d.required) },
    }));
    phoneTools.push({
      name: "context_pull",
      description: "Pull collected owner-context events (notifications, app usage, foreground app, device state) uploaded hourly by MuseDive's Context Collector, only while the owner opted in. Pass since=<last watermark> (0 first time); returns events, the new watermark, and pending count. Events are leased for 10 minutes, not marked pulled: call context_ack with the watermark after receiving them, or they will be served again. Works while the phone is offline.",
      inputSchema: {
        type: "object",
        properties: {
          since: { type: "number", description: "Watermark seq from the previous pull; 0 for everything pending." },
          limit: { type: "number", description: "Max events to return (default 200, max 500)." },
        },
        required: [],
      },
    });
    phoneTools.push({
      name: "context_ack",
      description: "Confirm receipt of context_pull events up to watermark; only then are they marked pulled and never served again.",
      inputSchema: { type: "object", properties: { watermark: { type: "number" } }, required: ["watermark"] },
    });
    phoneTools.push({
      name: "context_delete",
      description: "Delete ALL context events stored on the Worker. Irreversible.",
      inputSchema: { type: "object", properties: {}, required: [] },
    });
    return phoneTools;
  }

  async call(tool, args) {
    const fail = (text) => ({ isError: true, content: [{ type: "text", text }] });
    if (tool === "context_pull" || tool === "context_ack" || tool === "context_delete") {
      const result = tool === "context_pull" ? this.contextPull(args || {})
        : tool === "context_ack" ? this.contextAck(args || {})
        : this.contextDelete();
      return { isError: false, content: [{ type: "text", text: JSON.stringify(result) }] };
    }
    const defs = (await this.ctx.storage.get("tools")) || {};
    const command = Object.keys(defs).find((n) => n.replaceAll(".", "_") === tool);
    if (!command) return fail("unknown tool");
    const ws = this.socket();
    if (!ws) return fail("phone offline: check the accessibility service and internet");
    const id = crypto.randomUUID();
    const started = Date.now();
    // Time since the previous answer left: the model's turn plus Muse <-> Worker travel.
    const gap_ms = this.repliedAt ? started - this.repliedAt : null;
    const result = await new Promise((resolve) => {
      const timer = setTimeout(() => resolve({ ok: false, error: "phone timeout; check the screen before retrying" }), defs[command].timeout_ms + 5000);
      this.pending.set(id, (r) => { clearTimeout(timer); resolve(r); });
      ws.send(JSON.stringify({ id, command, params: args }));
    });
    this.pending.delete(id);
    this.last = { command, ok: result.ok === true, error: result.error ?? null, at: new Date().toISOString() };
    this.repliedAt = Date.now();
    const total_ms = this.repliedAt - started;
    const { phone_ms = null } = result;
    result.timing = { gap_ms, phone_ms, relay_ms: phone_ms === null ? null : total_ms - phone_ms };
    delete result.phone_ms;
    const content = [];
    const p = result.payload;
    if (p?.data_base64) {
      content.push({ type: "image", data: p.data_base64, mimeType: "image/jpeg" });
      delete p.data_base64;
    }
    content.unshift({ type: "text", text: JSON.stringify(result) });
    return { isError: result.ok !== true, content };
  }

  async webSocketMessage(ws, data) {
    const msg = JSON.parse(data);
    if (msg.tools) await this.ctx.storage.put("tools", msg.tools);
    else this.pending.get(msg.id)?.({ ...msg.result, phone_ms: msg.phone_ms });
  }
}
