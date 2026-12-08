import { createHash, timingSafeEqual, webcrypto } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import http, { IncomingMessage, ServerResponse } from "node:http";
import type { Duplex } from "node:stream";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { WebSocket, WebSocketServer } from "ws";
import {
  DeviceRecord,
  HEADERS,
  PATHS,
  WsBeamClipboardMessage,
  WsBeamCompleteMessage,
  WsBeamPrepareMessage,
  WsBeamProgressMessage,
  WsDevicesMessage,
  WsHelloMessage,
  WsPingMessage,
  WsPongMessage,
} from "../../shared/protocol.js";
import { DeviceStore, VAULT_DEVICE_ID } from "./store.js";
import { handleVaultUpload, saveVaultClipboard } from "./vault.js";

interface HealthResponse {
  ok: true;
  service: "vela-server";
  onlineDevices: number;
}

interface DevicesResponse {
  devices: DeviceRecord[];
}

type WsRelayMessage =
  | WsBeamPrepareMessage
  | WsBeamProgressMessage
  | WsBeamCompleteMessage
  | WsBeamClipboardMessage;
type WsClientMessage = WsHelloMessage | WsPingMessage | WsRelayMessage;
type WsServerMessage = WsPongMessage | WsDevicesMessage | WsRelayMessage;

if (typeof globalThis.crypto === "undefined") {
  (globalThis as unknown as { crypto: typeof webcrypto }).crypto = webcrypto;
}

const BIND_HOST = process.env.BIND_HOST || "0.0.0.0";
const BIND_PORT = Number(process.env.BIND_PORT || 3101);
const VAULT_DIR = process.env.VAULT_DIR || "/DATA/Sync/Drop";
const DATA_DIR = process.env.DATA_DIR || process.cwd();
const HOMESERVER_LAN_IP = process.env.HOMESERVER_LAN_IP || "";
const HOMESERVER_TS_IP = process.env.HOMESERVER_TS_IP || "";

function loadToken(): string {
  const fromEnv = (process.env.VELA_TOKEN || process.env.FLUXBEAM_TOKEN)?.trim();
  if (fromEnv) return fromEnv;

  const candidates = [
    process.env.VELA_TOKEN_FILE,
    path.resolve(DATA_DIR, "dev.token"),
    path.resolve(DATA_DIR, "../shared/dev.token"),
  ].filter((p): p is string => Boolean(p));

  for (const file of candidates) {
    if (existsSync(file)) {
      const content = readFileSync(file, "utf8").trim();
      if (content) return content;
    }
  }

  console.error("FATAL: VELA_TOKEN not set and no dev.token found.");
  process.exit(1);
}

const AUTH_TOKEN_HASH = createHash("sha256").update(loadToken()).digest();

function isValidToken(candidate: string | null | undefined): boolean {
  if (!candidate) return false;
  const digest = createHash("sha256").update(candidate.trim()).digest();
  return timingSafeEqual(digest, AUTH_TOKEN_HASH);
}

function getHeaderToken(req: IncomingMessage): string {
  const val = req.headers[HEADERS.token.toLowerCase()];
  return Array.isArray(val) ? (val[0] ?? "") : (val ?? "");
}

function setCors(res: ServerResponse): void {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  res.setHeader(
    "Access-Control-Allow-Headers",
    `Content-Type, ${HEADERS.token}, ${HEADERS.transferId}, ${HEADERS.filename}, ${HEADERS.senderId}, ${HEADERS.targetId}, ${HEADERS.mime}`
  );
}

function sendJson(res: ServerResponse, status: number, payload: unknown): void {
  res.writeHead(status, { "Content-Type": "application/json" });
  res.end(JSON.stringify(payload));
}

interface ClientConn {
  ws: WebSocket;
  deviceId: string | null;
  lastSeenAt: number;
  pingSentAt: number | null;
}

const store = new DeviceStore(DATA_DIR, HOMESERVER_LAN_IP, HOMESERVER_TS_IP, BIND_PORT);
const clients = new Set<ClientConn>();
const socketsByDevice = new Map<string, Set<ClientConn>>();

function sendWs(ws: WebSocket, payload: string): void {
  if (ws.readyState === WebSocket.OPEN) {
    ws.send(payload);
  }
}

function buildDevicesPayload(): string {
  const msg: WsDevicesMessage = {
    type: "devices",
    devices: store.list(),
    serverTs: Date.now(),
  };
  return JSON.stringify(msg);
}

function broadcastDevices(): void {
  if (clients.size === 0) return;
  const payload = buildDevicesPayload();
  for (const client of clients) {
    sendWs(client.ws, payload);
  }
}

function emitToDevices(deviceIds: string[], msg: WsServerMessage): void {
  if (deviceIds.length === 0) return;
  const payload = JSON.stringify(msg);
  for (const id of deviceIds) {
    const set = socketsByDevice.get(id);
    if (!set) continue;
    for (const conn of set) {
      sendWs(conn.ws, payload);
    }
  }
}

function relayMessage(sender: ClientConn, msg: WsRelayMessage): void {
  const fromId = msg.fromId || sender.deviceId || "unknown";

  if (msg.type === "beam_clipboard") {
    const isBroadcast = !msg.toId || msg.toId === "all" || msg.toId === "*";
    const normalized = {
      ...msg,
      fromId,
      toId: msg.toId || "all",
    };

    if (normalized.passive === true) {
      // Never write vault .txt files for passive clipboard sync.
      if (normalized.toId === VAULT_DEVICE_ID) return;
      const payload = JSON.stringify(normalized);
      if (isBroadcast) {
        for (const [deviceId, conns] of socketsByDevice) {
          if (
            deviceId === fromId ||
            deviceId === VAULT_DEVICE_ID
          ) {
            continue;
          }
          if (store.getKind(deviceId) === "server") continue;
          for (const conn of conns) {
            if (conn !== sender) sendWs(conn.ws, payload);
          }
        }
        return;
      }
      const targets = socketsByDevice.get(normalized.toId);
      if (!targets) return;
      for (const conn of targets) {
        if (conn !== sender && conn.deviceId !== fromId) sendWs(conn.ws, payload);
      }
      return;
    }

    if (normalized.toId === VAULT_DEVICE_ID) {
      void saveVaultClipboard(
        VAULT_DIR,
        normalized.transferId,
        normalized.fromId,
        normalized.text,
        emitToDevices
      );
      return;
    }

    const payload = JSON.stringify(normalized);
    if (isBroadcast) {
      for (const conn of clients) {
        if (conn !== sender && conn.deviceId !== fromId) sendWs(conn.ws, payload);
      }
      return;
    }

    const targets = socketsByDevice.get(normalized.toId);
    if (!targets) return;
    for (const conn of targets) {
      sendWs(conn.ws, payload);
    }
    return;
  }

  const normalized: WsRelayMessage = { ...msg, fromId };
  const payload = JSON.stringify(normalized);
  if (normalized.toId === "*" || normalized.toId === "all") {
    for (const conn of clients) {
      if (conn !== sender) sendWs(conn.ws, payload);
    }
    return;
  }

  const targets = socketsByDevice.get(normalized.toId);
  if (!targets) return;
  for (const conn of targets) {
    sendWs(conn.ws, payload);
  }
}

const server = http.createServer((req, res) => {
  setCors(res);

  if (req.method === "OPTIONS") {
    res.writeHead(204);
    res.end();
    return;
  }

  const parsedUrl = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
  const pathname = parsedUrl.pathname;

  if (req.method === "GET" && pathname === PATHS.health) {
    const body: HealthResponse = {
      ok: true,
      service: "vela-server",
      onlineDevices: store.getOnlineCount(),
    };
    sendJson(res, 200, body);
    return;
  }

  if (req.method === "GET" && pathname === PATHS.devices) {
    if (!isValidToken(getHeaderToken(req))) {
      sendJson(res, 401, { ok: false, error: "unauthorized" });
      return;
    }
    const body: DevicesResponse = { devices: store.list() };
    sendJson(res, 200, body);
    return;
  }

  if (req.method === "POST" && pathname === PATHS.vaultUpload) {
    if (!isValidToken(getHeaderToken(req))) {
      req.resume();
      sendJson(res, 401, { ok: false, error: "unauthorized" });
      return;
    }
    void handleVaultUpload(req, res, VAULT_DIR, emitToDevices);
    return;
  }

  sendJson(res, 404, { ok: false, error: "not_found" });
});

server.requestTimeout = 0;
server.headersTimeout = 30_000;
server.keepAliveTimeout = 60_000;

const wss = new WebSocketServer({
  noServer: true,
  perMessageDeflate: false,
  maxPayload: 4 * 1024 * 1024,
});

server.on("upgrade", (req: IncomingMessage, socket: Duplex, head: Buffer) => {
  const parsedUrl = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
  if (parsedUrl.pathname !== PATHS.wsBeam) {
    socket.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
    socket.destroy();
    return;
  }

  const token = parsedUrl.searchParams.get("token") || getHeaderToken(req);
  if (!isValidToken(token)) {
    socket.write(
      'HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{"ok":false,"error":"unauthorized"}'
    );
    socket.destroy();
    return;
  }

  if ("setNoDelay" in socket && typeof (socket as { setNoDelay?: (b: boolean) => void }).setNoDelay === "function") {
    (socket as { setNoDelay: (b: boolean) => void }).setNoDelay(true);
  }

  wss.handleUpgrade(req, socket, head, (ws) => {
    wss.emit("connection", ws, req);
  });
});

function unregisterClient(conn: ClientConn): void {
  clients.delete(conn);
  if (!conn.deviceId) return;
  const set = socketsByDevice.get(conn.deviceId);
  if (set) {
    set.delete(conn);
    if (set.size === 0) {
      socketsByDevice.delete(conn.deviceId);
      if (store.setOnline(conn.deviceId, false)) {
        broadcastDevices();
      }
    }
  }
}

wss.on("connection", (ws: WebSocket) => {
  const conn: ClientConn = {
    ws,
    deviceId: null,
    lastSeenAt: Date.now(),
    pingSentAt: null,
  };
  clients.add(conn);

  // Immediately deliver current device roster on open.
  sendWs(ws, buildDevicesPayload());

  ws.on("pong", () => {
    conn.lastSeenAt = Date.now();
    if (conn.pingSentAt !== null && conn.deviceId) {
      const rtt = performance.now() - conn.pingSentAt;
      conn.pingSentAt = null;
      store.updateRtt(conn.deviceId, rtt);
    }
  });

  ws.on("message", (data, isBinary) => {
    conn.lastSeenAt = Date.now();
    if (isBinary) return;

    let msg: WsClientMessage;
    try {
      msg = JSON.parse(data.toString("utf8")) as WsClientMessage;
    } catch {
      return;
    }
    if (!msg || typeof msg.type !== "string") return;

    switch (msg.type) {
      case "hello": {
        if (!msg.deviceId) return;
        if (conn.deviceId && conn.deviceId !== msg.deviceId) {
          unregisterClient(conn);
          clients.add(conn);
        }
        conn.deviceId = msg.deviceId;
        let set = socketsByDevice.get(msg.deviceId);
        if (!set) {
          set = new Set();
          socketsByDevice.set(msg.deviceId, set);
        }
        set.add(conn);
        store.upsertHello(msg);
        conn.pingSentAt = performance.now();
        ws.ping();
        broadcastDevices();
        break;
      }

      case "ping": {
        if (conn.deviceId) {
          if (typeof msg.rttMs === "number" && Number.isFinite(msg.rttMs)) {
            store.updateRtt(conn.deviceId, msg.rttMs);
          } else {
            store.touch(conn.deviceId);
          }
        }
        const pong: WsPongMessage = {
          type: "pong",
          ts: typeof msg.ts === "number" ? msg.ts : Date.now(),
          serverTs: Date.now(),
        };
        sendWs(ws, JSON.stringify(pong));
        break;
      }

      case "beam_prepare":
      case "beam_progress":
      case "beam_complete": {
        if (!msg.toId) return;
        relayMessage(conn, msg);
        break;
      }

      case "beam_clipboard": {
        if (!msg.toId && !msg.passive) return;
        relayMessage(conn, msg);
        break;
      }
    }
  });

  ws.on("close", () => unregisterClient(conn));
  ws.on("error", () => unregisterClient(conn));
});

const HEARTBEAT_MS = 15_000;
const STALE_TIMEOUT_MS = 40_000;

const heartbeatTimer = setInterval(() => {
  const now = Date.now();
  for (const conn of clients) {
    if (now - conn.lastSeenAt > STALE_TIMEOUT_MS) {
      conn.ws.terminate();
      unregisterClient(conn);
      continue;
    }
    if (conn.ws.readyState === WebSocket.OPEN) {
      conn.pingSentAt = performance.now();
      conn.ws.ping();
    }
  }
}, HEARTBEAT_MS);
heartbeatTimer.unref();

function shutdown(): void {
  clearInterval(heartbeatTimer);
  store.flushSync();
  for (const conn of clients) {
    conn.ws.close(1001, "server_shutdown");
  }
  wss.close(() => {
    server.close(() => process.exit(0));
  });
  setTimeout(() => process.exit(0), 2000).unref();
}

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);

server.listen(BIND_PORT, BIND_HOST, () => {
  console.log(`vela-server listening on http://${BIND_HOST}:${BIND_PORT} (vault=${VAULT_DIR})`);
});
