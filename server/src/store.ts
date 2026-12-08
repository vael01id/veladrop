import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { writeFile } from "node:fs/promises";
import path from "node:path";
import {
  DeviceRecord,
  WsHelloMessage,
} from "../../shared/protocol.js";

export const VAULT_DEVICE_ID = process.env.VAULT_DEVICE_ID || "vela-vault";

interface PersistedDevice {
  deviceId: string;
  name: string;
  kind: DeviceRecord["kind"];
  lanIp: string;
  tailscaleIp: string;
  httpPort: number;
  lastSeen: number;
  accentColor: string;
}

export class DeviceStore {
  private readonly records = new Map<string, DeviceRecord>();
  private readonly persistPath: string;
  private dirty = false;
  private saveTimer: NodeJS.Timeout | null = null;

  constructor(
    dataDir: string,
    homeserverLanIp: string,
    homeserverTsIp: string,
    homeserverPort: number
  ) {
    this.persistPath = path.join(dataDir, "devices.json");
    const now = Date.now();

    this.records.set(VAULT_DEVICE_ID, {
      deviceId: VAULT_DEVICE_ID,
      name: process.env.VAULT_DEVICE_NAME || "Vela Vault",
      kind: "server",
      lanIp: homeserverLanIp,
      tailscaleIp: homeserverTsIp,
      httpPort: homeserverPort,
      online: true,
      alwaysOn: true,
      rttMs: 0,
      lastSeen: now,
      accentColor: "#38BDF8",
    });

    this.loadPersisted();
  }

  private loadPersisted(): void {
    if (!existsSync(this.persistPath)) return;
    try {
      const raw = JSON.parse(readFileSync(this.persistPath, "utf8")) as PersistedDevice[];
      if (!Array.isArray(raw)) return;
      for (const item of raw) {
        if (!item?.deviceId || item.deviceId === VAULT_DEVICE_ID) continue;
        this.records.set(item.deviceId, {
          deviceId: item.deviceId,
          name: item.name || item.deviceId,
          kind: item.kind === "pc" || item.kind === "phone" || item.kind === "server" ? item.kind : "pc",
          online: false,
          lanIp: item.lanIp || "",
          tailscaleIp: item.tailscaleIp || "",
          httpPort: Number(item.httpPort) || 3102,
          rttMs: null,
          lastSeen: Number(item.lastSeen) || 0,
          accentColor: item.accentColor || "#38BDF8",
        });
      }
    } catch {
      // Ignore corrupt persistence file and rebuild on next save.
    }
  }

  upsertHello(msg: WsHelloMessage): DeviceRecord {
    const existing = this.records.get(msg.deviceId);
    const now = Date.now();
    const record: DeviceRecord = {
      deviceId: msg.deviceId,
      name: msg.name || existing?.name || msg.deviceId,
      kind: msg.kind,
      online: true,
      ...(existing?.alwaysOn ? { alwaysOn: true } : {}),
      lanIp: msg.lanIp || existing?.lanIp || "",
      tailscaleIp: msg.tailscaleIp || existing?.tailscaleIp || "",
      httpPort: msg.httpPort || existing?.httpPort || 3102,
      rttMs: existing?.rttMs ?? null,
      lastSeen: now,
      accentColor: msg.accentColor || existing?.accentColor || "#38BDF8",
    };
    this.records.set(msg.deviceId, record);
    this.scheduleSave();
    return record;
  }

  setOnline(deviceId: string, online: boolean): boolean {
    const rec = this.records.get(deviceId);
    if (!rec || rec.alwaysOn) return false;
    const changed = rec.online !== online;
    rec.online = online;
    rec.lastSeen = Date.now();
    if (!online) rec.rttMs = null;
    if (changed) this.scheduleSave();
    return changed;
  }

  updateRtt(deviceId: string, rttMs: number): void {
    const rec = this.records.get(deviceId);
    if (!rec || rec.alwaysOn) return;
    rec.rttMs = Math.max(0, Math.round(rttMs));
    rec.lastSeen = Date.now();
  }

  touch(deviceId: string): void {
    const rec = this.records.get(deviceId);
    if (rec && !rec.alwaysOn) rec.lastSeen = Date.now();
  }

  isOnline(deviceId: string): boolean {
    return this.records.get(deviceId)?.online === true;
  }

  getKind(deviceId: string): DeviceRecord["kind"] | undefined {
    return this.records.get(deviceId)?.kind;
  }

  getOnlineCount(): number {
    let count = 0;
    for (const rec of this.records.values()) {
      if (rec.online) count++;
    }
    return count;
  }

  list(): DeviceRecord[] {
    const now = Date.now();
    const vault = this.records.get(VAULT_DEVICE_ID);
    if (vault) vault.lastSeen = now;
    return Array.from(this.records.values()).map((d) => ({ ...d }));
  }

  private scheduleSave(): void {
    this.dirty = true;
    if (this.saveTimer) return;
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      if (!this.dirty) return;
      this.dirty = false;
      void writeFile(this.persistPath, this.serialize(), "utf8").catch(() => {});
    }, 500);
    this.saveTimer.unref();
  }

  flushSync(): void {
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
    }
    if (!this.dirty) return;
    this.dirty = false;
    try {
      writeFileSync(this.persistPath, this.serialize(), "utf8");
    } catch {
      // Ignore shutdown flush errors.
    }
  }

  private serialize(): string {
    const out: PersistedDevice[] = [];
    for (const d of this.records.values()) {
      if (d.deviceId === VAULT_DEVICE_ID) continue;
      out.push({
        deviceId: d.deviceId,
        name: d.name,
        kind: d.kind,
        lanIp: d.lanIp,
        tailscaleIp: d.tailscaleIp,
        httpPort: d.httpPort,
        lastSeen: d.lastSeen,
        accentColor: d.accentColor,
      });
    }
    return JSON.stringify(out, null, 2);
  }
}
