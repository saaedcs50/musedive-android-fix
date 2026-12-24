import { DurableObject } from "cloudflare:workers";

const json = (body, status = 200) => Response.json(body, { status });

export default {
  async fetch(req, env) {
    const path = new URL(req.url).pathname;
    const key = { "/mcp": env.MCP_KEY, "/status": env.MCP_KEY, "/phone": env.PHONE_KEY, "/phone-status": env.PHONE_KEY, "/context-push": env.PHONE_KEY }[path];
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
        received_at INTEGER NOT NULL
      )`
    );
  }

  contextPush(events) {
    this.contextTable();
    const sql = this.ctx.storage.sql;
    const now = Date.now();
    // Raw context lives at most 7 days on the Worker too, pulled or not.
    sql.exec("DELETE FROM context_events WHERE ts < ?", now - 7 * 24 * 60 * 60 * 1000);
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
    this.contextTable();
    return this.ctx.storage.sql.exec("SELECT COUNT(*) AS n FROM context_events WHERE pulled = 0").one().n;
  }

  // Pull events after a watermark seq; pulled rows are marked, never re-served.
  contextPull(args) {
    this.contextTable();
    const sql = this.ctx.storage.sql;
    const since = Number.isFinite(args.since) ? Math.max(0, Math.floor(args.since)) : 0;
    const limit = Math.min(500, Math.max(1, Math.floor(args.limit) || 200));
    const rows = [...sql.exec(
      "SELECT seq, id, ts, type, pkg, title, body, extra FROM context_events WHERE pulled = 0 AND seq > ? ORDER BY seq ASC LIMIT ?",
      since, limit,
    )];
    const events = rows.map((r) => ({
      seq: r.seq, id: r.id, ts: r.ts, type: r.type, pkg: r.pkg, title: r.title, body: r.body,
      extra: r.extra ? JSON.parse(r.extra) : null,
    }));
    const watermark = rows.length ? rows[rows.length - 1].seq : since;
    if (rows.length) sql.exec("UPDATE context_events SET pulled = 1 WHERE seq <= ? AND pulled = 0", watermark);
    return { events, watermark, pending: this.contextPending() };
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
      description: "Pull collected owner-context events (notifications incl. WhatsApp, app usage, foreground app/screen, device state) uploaded hourly by MuseDive's Context Collector. Pass since=<last watermark> (0 first time); returns events, the new watermark, and pending count. Pulled events are marked and not served again. Works while the phone is offline.",
      inputSchema: {
        type: "object",
        properties: {
          since: { type: "number", description: "Watermark seq from the previous pull; 0 for everything pending." },
          limit: { type: "number", description: "Max events to return (default 200, max 500)." },
        },
        required: [],
      },
    });
    return phoneTools;
  }

  async call(tool, args) {
    const fail = (text) => ({ isError: true, content: [{ type: "text", text }] });
    if (tool === "context_pull") {
      const result = this.contextPull(args || {});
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
