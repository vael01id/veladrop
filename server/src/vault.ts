import { randomBytes, randomUUID } from "node:crypto";
import { createWriteStream } from "node:fs";
import { link, mkdir, rename, unlink, writeFile } from "node:fs/promises";
import type { IncomingMessage, ServerResponse } from "node:http";
import path from "node:path";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";
import {
  HEADERS,
  UploadResponse,
  WsBeamCompleteMessage,
  WsBeamProgressMessage,
} from "../../shared/protocol.js";
import { VAULT_DEVICE_ID } from "./store.js";

export type VaultEmitter = (
  deviceIds: string[],
  msg: WsBeamProgressMessage | WsBeamCompleteMessage
) => void;

const HIGH_WATER_MARK = 64 * 1024;
const PROGRESS_INTERVAL_MS = 120;

export function sanitizeFilename(raw?: string): string {
  let decoded = raw ?? "";
  try {
    decoded = decodeURIComponent(decoded);
  } catch {
    // Keep raw string if not valid percent-encoding.
  }
  const baseName = decoded.replace(/\\/g, "/").split("/").pop() ?? "";
  const cleaned = baseName
    .replace(/[\x00-\x1f\x7f<>:"/\\|?*]/g, "_")
    .replace(/^\.+/, "")
    .trim();

  if (!cleaned) return `beam-${Date.now()}.bin`;

  const ext = path.extname(cleaned).slice(0, 24);
  const stem = cleaned.slice(0, cleaned.length - ext.length).slice(0, 150) || "beam";
  return `${stem}${ext}`;
}

async function commitUniqueFile(
  tmpPath: string,
  vaultDir: string,
  desiredName: string
): Promise<{ filename: string; savedPath: string }> {
  const ext = path.extname(desiredName);
  const stem = desiredName.slice(0, desiredName.length - ext.length);

  for (let i = 0; i < 1000; i++) {
    const candidate = i === 0 ? desiredName : `${stem} (${i})${ext}`;
    const destPath = path.join(vaultDir, candidate);
    try {
      await link(tmpPath, destPath);
      await unlink(tmpPath).catch(() => {});
      return { filename: candidate, savedPath: destPath };
    } catch (err) {
      const code = (err as NodeJS.ErrnoException).code;
      if (code === "EEXIST") continue;
      if (code === "EPERM" || code === "EXDEV" || code === "ENOSYS") {
        const fallbackName = `${stem}-${randomBytes(3).toString("hex")}${ext}`;
        const fallbackPath = path.join(vaultDir, fallbackName);
        await rename(tmpPath, fallbackPath);
        return { filename: fallbackName, savedPath: fallbackPath };
      }
      throw err;
    }
  }

  const fallbackName = `${stem}-${randomBytes(4).toString("hex")}${ext}`;
  const fallbackPath = path.join(vaultDir, fallbackName);
  await rename(tmpPath, fallbackPath);
  return { filename: fallbackName, savedPath: fallbackPath };
}

function headerStr(req: IncomingMessage, name: string): string {
  const val = req.headers[name];
  if (Array.isArray(val)) return val[0] ?? "";
  return val ?? "";
}

function collectRecipients(senderId: string, targetId: string): string[] {
  const ids = new Set<string>();
  if (senderId && senderId !== VAULT_DEVICE_ID) ids.add(senderId);
  if (targetId && targetId !== VAULT_DEVICE_ID) ids.add(targetId);
  return Array.from(ids);
}

async function makeTempPath(vaultDir: string, prefix: string): Promise<string> {
  const stagingDir = path.join(path.dirname(vaultDir), ".vela-tmp");
  try {
    await mkdir(stagingDir, { recursive: true });
    return path.join(stagingDir, `${prefix}-${randomBytes(6).toString("hex")}.part`);
  } catch {
    return path.join(vaultDir, `.${prefix}-${randomBytes(6).toString("hex")}.part`);
  }
}

export async function handleVaultUpload(
  req: IncomingMessage,
  res: ServerResponse,
  vaultDir: string,
  emit: VaultEmitter
): Promise<void> {
  const transferId =
    headerStr(req, HEADERS.transferId.toLowerCase()) ||
    headerStr(req, "x-beam-transfer-id") ||
    randomUUID();
  const desiredName = sanitizeFilename(
    headerStr(req, HEADERS.filename.toLowerCase()) || headerStr(req, "x-beam-filename")
  );
  const senderId =
    headerStr(req, HEADERS.senderId.toLowerCase()) ||
    headerStr(req, "x-vela-sender-id") ||
    headerStr(req, "x-beam-sender-id") ||
    "unknown";
  const targetId =
    headerStr(req, HEADERS.targetId.toLowerCase()) ||
    headerStr(req, "x-beam-target-id") ||
    VAULT_DEVICE_ID;
  const contentLength = Number(headerStr(req, "content-length"));
  const totalBytes = Number.isFinite(contentLength) && contentLength > 0 ? contentLength : 0;
  const recipients = collectRecipients(senderId, targetId);

  await mkdir(vaultDir, { recursive: true });
  const tmpPath = await makeTempPath(vaultDir, "vela");

  let sentBytes = 0;
  let lastProgressAt = 0;

  const emitProgress = (force: boolean): void => {
    const now = Date.now();
    if (!force && now - lastProgressAt < PROGRESS_INTERVAL_MS) return;
    lastProgressAt = now;
    const effectiveTotal = totalBytes > 0 ? totalBytes : sentBytes;
    const pct = force
      ? 100
      : effectiveTotal > 0
        ? Math.min(99, Math.round((sentBytes / effectiveTotal) * 100))
        : 0;
    emit(recipients, {
      type: "beam_progress",
      transferId,
      fromId: senderId,
      toId: targetId,
      sentBytes,
      totalBytes: effectiveTotal,
      pct,
    });
  };

  const meter = new Transform({
    highWaterMark: HIGH_WATER_MARK,
    transform(chunk: Buffer, _encoding, callback) {
      sentBytes += chunk.length;
      emitProgress(false);
      callback(null, chunk);
    },
  });

  const writer = createWriteStream(tmpPath, {
    flags: "wx",
    highWaterMark: HIGH_WATER_MARK,
  });

  try {
    await pipeline(req, meter, writer);
    const { filename, savedPath } = await commitUniqueFile(tmpPath, vaultDir, desiredName);

    emitProgress(true);
    emit(recipients, {
      type: "beam_complete",
      transferId,
      fromId: senderId,
      toId: targetId,
      filename,
      savedPath,
      savedFolder: "Sync/Drop",
      via: "homeserver_vault",
      ok: true,
    });

    const body: UploadResponse = {
      ok: true,
      transferId,
      filename,
      savedPath,
      savedFolder: "Sync/Drop",
      sizeBytes: sentBytes,
      via: "homeserver_vault",
    };
    res.writeHead(200, { "Content-Type": "application/json" });
    res.end(JSON.stringify(body));
  } catch (err) {
    await unlink(tmpPath).catch(() => {});
    const message = err instanceof Error ? err.message : "upload_failed";

    emit(recipients, {
      type: "beam_complete",
      transferId,
      fromId: senderId,
      toId: targetId,
      filename: desiredName,
      savedPath: "",
      via: "homeserver_vault",
      ok: false,
      error: message,
    });

    if (!res.headersSent) {
      const body: UploadResponse = {
        ok: false,
        transferId,
        filename: desiredName,
        savedPath: "",
        sizeBytes: sentBytes,
        via: "homeserver_vault",
        error: message,
      };
      res.writeHead(500, { "Content-Type": "application/json" });
      res.end(JSON.stringify(body));
    }
  }
}

export async function saveVaultClipboard(
  vaultDir: string,
  transferId: string,
  fromId: string,
  text: string,
  emit: VaultEmitter
): Promise<void> {
  try {
    await mkdir(vaultDir, { recursive: true });
    const tmpPath = await makeTempPath(vaultDir, "vela-clip");
    await writeFile(tmpPath, text, "utf8");
    const desiredName = sanitizeFilename(`clipboard-${Date.now()}.txt`);
    const { filename, savedPath } = await commitUniqueFile(tmpPath, vaultDir, desiredName);
    emit([fromId], {
      type: "beam_complete",
      transferId,
      fromId,
      toId: VAULT_DEVICE_ID,
      filename,
      savedPath,
      savedFolder: "Sync/Drop",
      via: "homeserver_vault",
      ok: true,
    });
  } catch (err) {
    emit([fromId], {
      type: "beam_complete",
      transferId,
      fromId,
      toId: VAULT_DEVICE_ID,
      filename: "clipboard.txt",
      savedPath: "",
      via: "homeserver_vault",
      ok: false,
      error: err instanceof Error ? err.message : "clipboard_save_failed",
    });
  }
}
