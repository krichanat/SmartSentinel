// Smart Sentinel ↔ Google Home, cloud-to-cloud (no Google Home hub needed).
//
//   Google Home ──HTTPS──▶ this Worker ──▶ Durable Object "Hub" ◀──WebSocket (wss)── the hub
//
// - /oauth/authorize, /oauth/token: account linking. Google opens the authorize page once; the owner
//   types LINK_CODE, Google gets an access token (1 h) and a refresh token.
// - /smarthome: Google's SYNC / QUERY / EXECUTE / DISCONNECT intents.
// - /hub: the hub keeps a WebSocket open here (Authorization: Bearer HUB_KEY). It sends
//   {"state":{...}} when something changes, and answers {"id":n,"cmd":{...}} with {"id":n,"state":{...}}.
//
// - /api/...: remote access for the Android app, without port forwarding. The Worker forwards an allowed
//   API request over the hub's socket as {"id":n,"http":{"m","p","a","b"}}; the hub checks the app's token
//   itself and answers {"id":n,"http":{"s":status,"t":type,"b":json | "b64":bytes}}. Pairing, the Wi-Fi
//   setup pages and the camera stream are never forwarded.
//
// Everything runs in one Durable Object, so the socket, tokens and last state live in one place.

export default {
  async fetch(request, env) {
    const stub = env.HUB.get(env.HUB.idFromName("main"));
    return stub.fetch(request);
  },
};

const AGENT_USER = "sentinel-owner";
const ACCESS_TTL = 3600; // seconds
const CODE_TTL = 600_000; // ms
const CMD_TIMEOUT = 8000; // ms
const HUB_SILENT_MS = 90_000; // no ping for this long = offline
const RELAY_TIMEOUT = 15_000; // ms; a week of history is ~70 KB from the hub
const RELAY_MAX_BODY = 2048;  // bytes the app may POST
// API calls the app may make from outside the home. Everything else (pairing, setup, stream) stays on the LAN.
const RELAY = {
  GET: ["/api/info", "/api/state", "/api/events", "/api/history", "/api/camera/snapshot", "/api/camera/control", "/api/oled", "/api/iqair", "/api/openaq"],
  POST: ["/api/output", "/api/thresholds", "/api/ghome", "/api/display"],
};
const RELAY_BAN_FAILS = 10;        // wrong tokens from one address ...
const RELAY_BAN_WINDOW = 600_000;  // ... within 10 minutes ...
const RELAY_BAN_MS = 900_000;      // ... block that address for 15 minutes

export class Hub {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    this.pending = new Map(); // command id -> resolve
    this.nextId = 1;
    // The hub sends "ping" every 30 s; Cloudflare answers without waking this object.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  async fetch(request) {
    const url = new URL(request.url);
    try {
      switch (url.pathname) {
        case "/hub": return this.hubConnect(request);
        case "/oauth/authorize": return this.authorize(request, url);
        case "/oauth/token": return this.token(request);
        case "/smarthome": return this.smarthome(request);
        case "/": return text("Smart Sentinel ↔ Google Home");
        default:
          if (url.pathname.startsWith("/api/")) return this.relay(request, url);
          return text("Not found", 404);
      }
    } catch (e) {
      console.error(e);
      return text("Server error", 500);
    }
  }

  // ---------- hub socket ----------

  hubConnect(request) {
    if (request.headers.get("Upgrade") !== "websocket") return text("Expected WebSocket", 426);
    if (!safeEqual(bearer(request), this.env.HUB_KEY)) return text("Unauthorized", 401);
    for (const old of this.ctx.getWebSockets("hub")) old.close(1000, "replaced");
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server, ["hub"]);
    return new Response(null, { status: 101, webSocket: client });
  }

  hubSocket() {
    const ws = this.ctx.getWebSockets("hub")[0];
    if (!ws) return null;
    // Last automatic ping answer, or the connect time if none yet.
    const last = this.ctx.getWebSocketAutoResponseTimestamp(ws)?.getTime() ?? ws.deserializeAttachment()?.at ?? 0;
    return Date.now() - last < HUB_SILENT_MS ? ws : null;
  }

  hubState() {
    const ws = this.hubSocket();
    return ws ? ws.deserializeAttachment()?.state ?? null : null;
  }

  async webSocketMessage(ws, message) {
    let m;
    try { m = JSON.parse(message); } catch { return; }
    if (m.state) ws.serializeAttachment({ state: m.state, at: Date.now() });
    if (m.id && this.pending.has(m.id)) {
      this.pending.get(m.id)(m);
      this.pending.delete(m.id);
    }
    if (m.state) await this.reportState(m.state);
  }

  async webSocketClose(ws, code) {
    try { ws.close(code, "closed"); } catch {}
    await this.reportState(null);
  }
  async webSocketError(ws) {
    try { ws.close(1011, "error"); } catch {}
    await this.reportState(null);
  }

  // ---------- Report State (HomeGraph) ----------
  // Pushes changed device states to Google, so Google Home shows live values and routines can
  // react to them. Switches and lights go out at once; sensor readings at most once a minute.
  async reportState(s) {
    if (!this.env.HG_KEY || !(await this.linked())) return;
    if (!(await this.ctx.storage.get("syncedV2"))) {
      // Ask Google for a fresh SYNC once, so it learns the devices now report their state.
      const t = await this.googleToken();
      const r = t && await fetch("https://homegraph.googleapis.com/v1/devices:requestSync", {
        method: "POST", headers: { Authorization: "Bearer " + t, "content-type": "application/json" },
        body: JSON.stringify({ agentUserId: AGENT_USER, async: true }),
      });
      if (r?.ok) await this.ctx.storage.put("syncedV2", true);
      else if (r) console.error("requestSync", r.status, await r.text());
    }
    this.reported ??= {};
    const now = Date.now();
    const sensorsDue = now - (this.sensorsAt ?? 0) >= 60_000;
    const states = {};
    for (const d of syncDevices(s ?? this.lastSyncState())) {
      const { status, errorCode, ...st } = queryDevice(d.id, s);
      const key = JSON.stringify(st);
      if (this.reported[d.id] === key) continue;
      if (d.type === "action.devices.types.SENSOR" && !sensorsDue && st.online) continue;
      states[d.id] = st;
    }
    if (!Object.keys(states).length) return;
    const token = await this.googleToken();
    if (!token) return;
    const r = await fetch("https://homegraph.googleapis.com/v1/devices:reportStateAndNotification", {
      method: "POST",
      headers: { Authorization: "Bearer " + token, "content-type": "application/json" },
      body: JSON.stringify({ requestId: crypto.randomUUID(), agentUserId: AGENT_USER, payload: { devices: { states } } }),
    });
    if (r.ok) {
      for (const [id, st] of Object.entries(states)) this.reported[id] = JSON.stringify(st);
      if (Object.keys(states).some((id) => id === "climate" || id === "outdoor")) this.sensorsAt = now;
    } else {
      console.error("reportState", r.status, await r.text());
      if (r.status === 404) await this.ctx.storage.delete("linked"); // Google no longer knows this user
    }
  }

  async linked() {
    if (await this.ctx.storage.get("linked")) return true;
    const any = (await this.ctx.storage.list({ prefix: "rt:", limit: 1 })).size > 0;  // linked before the flag existed
    if (any) await this.ctx.storage.put("linked", true);
    return any;
  }

  lastSyncState() {
    return this.ctx.getWebSockets("hub")[0]?.deserializeAttachment()?.state ?? null;
  }

  // OAuth access token for the HomeGraph service account (signed JWT, cached ~1 h).
  async googleToken() {
    if (this.gTok && this.gTok.exp > Date.now() + 60_000) return this.gTok.token;
    const now = Math.floor(Date.now() / 1000);
    const claims = { iss: this.env.HG_EMAIL, scope: "https://www.googleapis.com/auth/homegraph", aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600 };
    const enc = (o) => b64url(new TextEncoder().encode(JSON.stringify(o)));
    const unsigned = enc({ alg: "RS256", typ: "JWT" }) + "." + enc(claims);
    const pem = this.env.HG_KEY.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
    const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
    const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
    const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
    const r = await fetch("https://oauth2.googleapis.com/token", {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: unsigned + "." + b64url(sig) }),
    });
    if (!r.ok) { console.error("google token", r.status, await r.text()); return null; }
    const j = await r.json();
    this.gTok = { token: j.access_token, exp: Date.now() + j.expires_in * 1000 };
    return this.gTok.token;
  }

  // Sends one command and waits for the hub's answer (with its new state).
  command(cmd) {
    return this.ask({ cmd }, CMD_TIMEOUT);
  }

  // Sends a message with a fresh id over the hub's socket; resolves with the answer, or null.
  ask(msg, timeoutMs) {
    const ws = this.hubSocket();
    if (!ws) return Promise.resolve(null);
    const id = this.nextId++;
    return new Promise((resolve) => {
      const timer = setTimeout(() => { this.pending.delete(id); resolve(null); }, timeoutMs);
      this.pending.set(id, (m) => { clearTimeout(timer); resolve(m); });
      ws.send(JSON.stringify({ id, ...msg }));
    });
  }

  // ---------- remote access for the app ----------
  // The hub decides whether the token is valid (and keeps its own lockout); the Worker only limits
  // what may be called, how big a request is, and blocks an address that keeps sending wrong tokens.
  async relay(request, url) {
    if (!RELAY[request.method]?.includes(url.pathname)) return json({ error: "not_remote" }, 403);
    const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
    const banKey = "ban:" + ip;
    const ban = await this.ctx.storage.get(banKey);
    if (ban && Date.now() < ban.until) return json({ error: "locked" }, 429);
    const token = bearer(request);
    if (token.length < 16) return json({ error: "unauthorized" }, 401);
    const body = request.method === "POST" ? await request.text() : "";
    if (body.length > RELAY_MAX_BODY) return json({ error: "too_large" }, 413);
    if (!this.hubSocket()) return json({ error: "hub_offline" }, 503);

    const m = await this.ask({ http: { m: request.method, p: url.pathname + url.search, a: token, b: body } }, RELAY_TIMEOUT);
    const r = m?.http;
    if (!r) return json({ error: "hub_timeout" }, 504);

    if (r.s === 401) {
      const now = Date.now();
      const b = ban && now - ban.since < RELAY_BAN_WINDOW ? ban : { since: now, fails: 0, until: 0 };
      b.fails++;
      if (b.fails >= RELAY_BAN_FAILS) b.until = now + RELAY_BAN_MS;
      await this.ctx.storage.put(banKey, b);
    } else if (ban && r.s < 400) {
      await this.ctx.storage.delete(banKey);
    }

    const headers = { "content-type": r.t || "application/json", "cache-control": "no-store" };
    if (r.b64 !== undefined) {
      const bin = atob(r.b64);
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      return new Response(bytes, { status: r.s, headers });
    }
    return new Response(typeof r.b === "string" ? r.b : JSON.stringify(r.b ?? {}), { status: r.s, headers });
  }

  // ---------- OAuth (account linking) ----------

  async authorize(request, url) {
    const q = request.method === "POST" ? Object.fromEntries(await request.formData()) : Object.fromEntries(url.searchParams);
    const { client_id, redirect_uri = "", state = "", response_type } = q;
    const googleRedirect = /^https:\/\/oauth-redirect(-sandbox)?\.googleusercontent\.com\/r\/[\w-]+$/.test(redirect_uri);
    if (!safeEqual(client_id, this.env.CLIENT_ID) || response_type !== "code" || !googleRedirect)
      return text("Bad request", 400);

    let error = "";
    if (request.method === "POST") {
      const lock = (await this.ctx.storage.get("lock")) ?? { fails: 0, until: 0 };
      if (Date.now() < lock.until) {
        error = "Too many tries. Wait 15 minutes. / ลองผิดหลายครั้งเกินไป รอ 15 นาที";
      } else if (safeEqual((q.link_code ?? "").trim(), this.env.LINK_CODE)) {
        await this.ctx.storage.delete("lock");
        const code = randomToken();
        await this.ctx.storage.put("code:" + (await sha256(code)), { exp: Date.now() + CODE_TTL, redirect_uri });
        const to = new URL(redirect_uri);
        to.searchParams.set("code", code);
        to.searchParams.set("state", state);
        return Response.redirect(to.toString(), 302);
      } else {
        lock.fails++;
        if (lock.fails >= 10) { lock.fails = 0; lock.until = Date.now() + 15 * 60_000; }
        await this.ctx.storage.put("lock", lock);
        error = "Wrong code. / รหัสไม่ถูกต้อง";
      }
    }
    return html(linkPage({ client_id, redirect_uri, state, response_type, error }));
  }

  async token(request) {
    if (request.method !== "POST") return text("Method not allowed", 405);
    const f = Object.fromEntries(await request.formData());
    let { client_id, client_secret } = f;
    const basic = request.headers.get("Authorization");
    if (basic?.startsWith("Basic ")) {
      // RFC 6749 2.3.1: both parts are form-encoded, and only the first ":" separates them.
      try {
        const raw = atob(basic.slice(6)), i = raw.indexOf(":");
        if (i >= 0) [client_id, client_secret] = [decodeURIComponent(raw.slice(0, i)), decodeURIComponent(raw.slice(i + 1))];
      } catch { return json({ error: "invalid_client" }, 401); }
    }
    if (!safeEqual(client_id, this.env.CLIENT_ID) || !safeEqual(client_secret, this.env.CLIENT_SECRET))
      return json({ error: "invalid_client" }, 401);

    if (f.grant_type === "authorization_code") {
      const key = "code:" + (await sha256(f.code ?? ""));
      const saved = await this.ctx.storage.get(key);
      await this.ctx.storage.delete(key); // single use
      if (!saved || saved.exp < Date.now() || saved.redirect_uri !== f.redirect_uri) return json({ error: "invalid_grant" }, 400);
      const refresh = randomToken();
      await this.ctx.storage.put("rt:" + (await sha256(refresh)), { at: Date.now() });
      await this.ctx.storage.put("linked", true);
      return json({ token_type: "Bearer", access_token: await this.newAccess(), refresh_token: refresh, expires_in: ACCESS_TTL });
    }
    if (f.grant_type === "refresh_token") {
      if (!(await this.ctx.storage.get("rt:" + (await sha256(f.refresh_token ?? ""))))) return json({ error: "invalid_grant" }, 400);
      return json({ token_type: "Bearer", access_token: await this.newAccess(), expires_in: ACCESS_TTL });
    }
    return json({ error: "unsupported_grant_type" }, 400);
  }

  async newAccess() {
    const t = randomToken();
    await this.ctx.storage.put("at:" + (await sha256(t)), { exp: Date.now() + ACCESS_TTL * 1000 });
    // Drop expired access tokens now and then.
    if (Math.random() < 0.1) {
      const all = await this.ctx.storage.list({ prefix: "at:" });
      const old = [...all].filter(([, v]) => v.exp < Date.now()).map(([k]) => k);
      if (old.length) await this.ctx.storage.delete(old);
    }
    return t;
  }

  async validAccess(request) {
    const t = bearer(request);
    if (!t) return false;
    const saved = await this.ctx.storage.get("at:" + (await sha256(t)));
    return !!saved && saved.exp > Date.now();
  }

  // ---------- Google smart home intents ----------

  async smarthome(request) {
    if (request.method !== "POST") return text("Method not allowed", 405);
    if (!(await this.validAccess(request))) return json({ error: "invalid_token" }, 401);
    const body = await request.json();
    const input = body.inputs?.[0] ?? {};
    const requestId = body.requestId;
    switch (input.intent) {
      case "action.devices.SYNC":
        return json({ requestId, payload: { agentUserId: AGENT_USER, devices: syncDevices(this.hubState()) } });
      case "action.devices.QUERY": {
        const s = this.hubState();
        const devices = {};
        for (const { id } of input.payload.devices) devices[id] = queryDevice(id, s);
        return json({ requestId, payload: { devices } });
      }
      case "action.devices.EXECUTE":
        return json({ requestId, payload: { commands: await this.execute(input.payload.commands) } });
      case "action.devices.DISCONNECT": {
        // Unlinked in Google Home: forget every token.
        const keys = [...(await this.ctx.storage.list({ prefix: "rt:" })).keys(), ...(await this.ctx.storage.list({ prefix: "at:" })).keys()];
        if (keys.length) await this.ctx.storage.delete(keys);
        await this.ctx.storage.delete("linked");
        this.reported = {};
        return json({});
      }
      default:
        return json({ requestId, payload: { errorCode: "notSupported" } });
    }
  }

  async execute(commands) {
    const results = [];
    for (const { devices, execution } of commands) {
      for (const { id } of devices) {
        let reply = null;
        for (const ex of execution) {
          const cmd = toHubCommand(id, ex);
          if (!cmd) { results.push({ ids: [id], status: "ERROR", errorCode: "functionNotSupported" }); reply = undefined; break; }
          reply = await this.command(cmd);
          if (!reply) break;
        }
        if (reply === undefined) continue;
        if (!reply) results.push({ ids: [id], status: "OFFLINE", errorCode: "deviceOffline" });
        else if (reply.error) results.push({ ids: [id], status: "ERROR", errorCode: reply.error === "camera_offline" ? "deviceOffline" : "hardError" });
        else {
          const { status, online, ...states } = queryDevice(id, reply.state);
          results.push({ ids: [id], status: "SUCCESS", states: { online: true, ...states } });
        }
      }
    }
    return results;
  }
}

// ---------- device model ----------

const INFO = { manufacturer: "Smart Sentinel", model: "Sentinel Hub", hwVersion: "ESP32-S3" };

function syncDevices(s) {
  const sw = s?.fw ?? "1.0.0";
  const info = { ...INFO, swVersion: sw };
  const devices = [
    {
      id: "climate",
      type: "action.devices.types.SENSOR",
      traits: ["action.devices.traits.TemperatureControl", "action.devices.traits.HumiditySetting"],
      name: { name: "Desk climate", nicknames: ["อุณหภูมิห้อง", "Sentinel"] },
      willReportState: true,
      attributes: {
        queryOnlyTemperatureControl: true,
        temperatureUnitForUX: "C",
        temperatureRange: { minThresholdCelsius: -20, maxThresholdCelsius: 60 },
        queryOnlyHumiditySetting: true,
      },
      deviceInfo: info,
    },
    {
      id: "outdoor",
      type: "action.devices.types.SENSOR",
      traits: ["action.devices.traits.SensorState", "action.devices.traits.TemperatureControl", "action.devices.traits.HumiditySetting"],
      name: { name: "Outdoor air", nicknames: ["อากาศนอกบ้าน", "ฝุ่น PM2.5"] },
      willReportState: true,
      attributes: {
        sensorStatesSupported: [
          { name: "PM2.5", numericCapabilities: { rawValueUnit: "MICROGRAMS_PER_CUBIC_METER" } },
          { name: "AirQuality", descriptiveCapabilities: { availableStates: ["good", "moderate", "unhealthy for sensitive groups", "unhealthy"] } },
        ],
        queryOnlyTemperatureControl: true,
        temperatureUnitForUX: "C",
        temperatureRange: { minThresholdCelsius: -20, maxThresholdCelsius: 60 },
        queryOnlyHumiditySetting: true,
      },
      deviceInfo: info,
    },
    {
      id: "screen",
      type: "action.devices.types.SWITCH",
      traits: ["action.devices.traits.OnOff"],
      name: { name: "Sentinel screen", nicknames: ["จอ Sentinel"] },
      willReportState: true,
      deviceInfo: info,
    },
    {
      id: "led",
      type: "action.devices.types.LIGHT",
      traits: ["action.devices.traits.OnOff", "action.devices.traits.ColorSetting"],
      name: { name: "Sentinel light", nicknames: ["ไฟ Sentinel"] },
      willReportState: true,
      attributes: { colorModel: "rgb" },
      deviceInfo: info,
    },
  ];
  for (const o of s?.outs ?? []) {
    if (o.id === "led") continue;
    devices.push({
      id: o.id,
      type: "action.devices.types.SWITCH",
      traits: ["action.devices.traits.OnOff"],
      name: { name: o.name },
      willReportState: true,
      deviceInfo: info,
    });
  }
  return devices;
}

// Thai PCD PM2.5 bands, mapped to Google's air-quality words.
function airQuality(pm) {
  if (pm <= 25) return "good";
  if (pm <= 37.5) return "moderate";
  if (pm <= 75) return "unhealthy for sensitive groups";
  return "unhealthy";
}

function queryDevice(id, s) {
  if (!s) return { online: false, status: "OFFLINE", errorCode: "deviceOffline" };
  const ok = { online: true, status: "SUCCESS" };
  const out = (oid) => s.outs?.find((o) => o.id === oid);
  switch (id) {
    case "climate":
      return {
        ...ok,
        ...(s.t != null && { temperatureAmbientCelsius: round1(s.t), temperatureSetpointCelsius: round1(s.t) }),
        ...(s.h != null && { humidityAmbientPercent: Math.round(s.h) }),
      };
    case "outdoor":
      return {
        ...ok,
        ...(s.pm != null && {
          currentSensorStateData: [
            { name: "PM2.5", rawValue: round1(s.pm) },
            { name: "AirQuality", currentSensorState: airQuality(s.pm) },
          ],
        }),
        ...(s.ot != null && { temperatureAmbientCelsius: round1(s.ot), temperatureSetpointCelsius: round1(s.ot) }),
        ...(s.oh != null && { humidityAmbientPercent: Math.round(s.oh) }),
      };
    case "screen":
      return { ...ok, on: !!s.screen };
    case "led": {
      const o = out("led");
      return o ? { ...ok, on: !!o.on, color: { spectrumRgb: o.rgb ?? 0xffffff } } : { online: false, status: "ERROR", errorCode: "deviceNotFound" };
    }
    default: {
      const o = out(id);
      return o ? { ...ok, on: !!o.on } : { online: false, status: "ERROR", errorCode: "deviceNotFound" };
    }
  }
}

function toHubCommand(id, { command, params }) {
  if (command === "action.devices.commands.OnOff") {
    if (id === "screen") return { screen: !!params.on };
    if (id === "climate" || id === "outdoor") return null;
    return { out: { id, on: !!params.on } };
  }
  if (command === "action.devices.commands.ColorAbsolute" && id === "led" && params.color?.spectrumRGB != null)
    return { out: { id, on: true, color: "#" + params.color.spectrumRGB.toString(16).padStart(6, "0") } };
  return null;
}

// ---------- helpers ----------

const b64url = (bytes) => btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const round1 = (v) => Math.round(v * 10) / 10;
const text = (t, status = 200) => new Response(t, { status, headers: { "content-type": "text/plain; charset=utf-8" } });
const json = (o, status = 200) => new Response(JSON.stringify(o), { status, headers: { "content-type": "application/json", "cache-control": "no-store" } });
const html = (h) => new Response(h, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "x-frame-options": "DENY" } });

function bearer(request) {
  const a = request.headers.get("Authorization") ?? "";
  return a.startsWith("Bearer ") ? a.slice(7) : "";
}

function randomToken() {
  const b = new Uint8Array(32);
  crypto.getRandomValues(b);
  return [...b].map((x) => x.toString(16).padStart(2, "0")).join("");
}

async function sha256(s) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((x) => x.toString(16).padStart(2, "0")).join("");
}

// Constant-time string compare (both sides hashed so lengths match).
function safeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || !b) return false;
  const enc = new TextEncoder();
  const x = enc.encode(a), y = enc.encode(b);
  // Compare over the secret's length whatever was sent, so the time says nothing about lengths.
  const xp = new Uint8Array(y.length);
  xp.set(x.subarray(0, y.length));
  return crypto.subtle.timingSafeEqual(xp, y) && x.length === y.length;
}

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);

function linkPage({ client_id, redirect_uri, state, response_type, error }) {
  const hidden = { client_id, redirect_uri, state, response_type };
  return `<!doctype html>
<html lang="th"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Smart Sentinel</title>
<style>
  :root { color-scheme: light dark; font-family: system-ui, sans-serif; }
  body { margin: 0; min-height: 100vh; display: grid; place-items: center; background: Canvas; color: CanvasText; }
  main { width: min(360px, 90vw); }
  h1 { font-size: 1.5rem; font-weight: 500; margin: 0 0 .5rem; }
  p { opacity: .8; line-height: 1.5; margin: 0 0 1.5rem; }
  input { box-sizing: border-box; width: 100%; font-size: 1.25rem; padding: 1rem; border-radius: 4px; border: 1px solid GrayText; letter-spacing: .1em; }
  button { margin-top: 1.5rem; width: 100%; height: 48px; border: 0; border-radius: 24px; font-size: 1rem; font-weight: 500; background: #3f5f90; color: #fff; }
  .err { color: #ba1a1a; margin-top: .75rem; }
</style></head>
<body><main>
  <h1>Smart Sentinel</h1>
  <p>ใส่รหัสเชื่อมบัญชีเพื่อให้ Google Home ใช้ตัวหลักได้<br>Enter the link code to let Google Home use the hub.</p>
  <form method="post">
    ${Object.entries(hidden).map(([k, v]) => `<input type="hidden" name="${k}" value="${esc(v ?? "")}">`).join("")}
    <input name="link_code" autocomplete="one-time-code" autocapitalize="characters" required autofocus aria-label="Link code / รหัสเชื่อมบัญชี" placeholder="Link code">
    ${error ? `<div class="err">${esc(error)}</div>` : ""}
    <button type="submit">เชื่อมบัญชี / Link</button>
  </form>
</main></body></html>`;
}
