import { DurableObject } from "cloudflare:workers";

const json = (body, status = 200) => Response.json(body, { status });

export default {
  async fetch(req, env) {
    const path = new URL(req.url).pathname;
    const key = { "/mcp": env.MCP_KEY, "/status": env.MCP_KEY, "/phone": env.PHONE_KEY, "/phone-status": env.PHONE_KEY }[path];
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
      return json({ phone: !!this.socket(), tools: Object.keys((await this.ctx.storage.get("tools")) || {}).length, last: this.last });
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

  async tools() {
    const defs = (await this.ctx.storage.get("tools")) || {};
    return Object.entries(defs).map(([name, d]) => ({
      name: name.replaceAll(".", "_"),
      description: d.description,
      inputSchema: { type: "object", properties: { ...d.required, ...d.optional }, required: Object.keys(d.required) },
    }));
  }

  async call(tool, args) {
    const fail = (text) => ({ isError: true, content: [{ type: "text", text }] });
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
