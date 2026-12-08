import crypto from 'node:crypto';
import fs from 'node:fs';
import https from 'node:https';
import path from 'node:path';
import tls from 'node:tls';
import { normalizeCertFingerprint } from '../shared/ipc';

export interface TlsIdentity {
  certPem: string;
  keyPem: string;
  certDer: Buffer;
  certFingerprint: string;
}

export class TlsPinMismatchError extends Error {
  public readonly code = 'TLS_PIN_MISMATCH';
  constructor(expected: string, actual: string) {
    super(
      `TLS_PIN_MISMATCH (expected ${expected.slice(0, 12)}, got ${actual ? actual.slice(0, 12) : 'none'})`
    );
    this.name = 'TlsPinMismatchError';
  }
}

export function isTlsPinMismatchError(err: unknown): boolean {
  if (!err || typeof err !== 'object') return false;
  const rec = err as { code?: unknown; message?: unknown };
  return (
    rec.code === 'TLS_PIN_MISMATCH' ||
    (typeof rec.message === 'string' && rec.message.includes('TLS_PIN_MISMATCH'))
  );
}

export function sha256Hex(data: Buffer | string): string {
  return crypto.createHash('sha256').update(data).digest('hex').toLowerCase();
}

export function safeCompareFingerprint(a: string, b: string): boolean {
  const na = normalizeCertFingerprint(a);
  const nb = normalizeCertFingerprint(b);
  if (!na || !nb || na.length !== nb.length) return false;
  return crypto.timingSafeEqual(Buffer.from(na, 'ascii'), Buffer.from(nb, 'ascii'));
}

// =========================================================
// Minimal RFC 5280 ASN.1 DER Encoder (Zero External Deps)
// =========================================================

function derLength(len: number): Buffer {
  if (len < 0x80) return Buffer.from([len]);
  const bytes: number[] = [];
  let n = len;
  while (n > 0) {
    bytes.unshift(n & 0xff);
    n >>= 8;
  }
  return Buffer.from([0x80 | bytes.length, ...bytes]);
}

function derTag(tag: number, content: Buffer): Buffer {
  return Buffer.concat([Buffer.from([tag]), derLength(content.length), content]);
}

function derSeq(...items: Buffer[]): Buffer {
  return derTag(0x30, Buffer.concat(items));
}

function derSet(...items: Buffer[]): Buffer {
  return derTag(0x31, Buffer.concat(items));
}

function derInt(raw: Buffer): Buffer {
  let start = 0;
  while (start < raw.length - 1 && raw[start] === 0x00) {
    start += 1;
  }
  const sliced = raw.subarray(start);
  const body = sliced[0] >= 0x80 ? Buffer.concat([Buffer.from([0x00]), sliced]) : sliced;
  return derTag(0x02, body);
}

function derBool(val: boolean): Buffer {
  return Buffer.from([0x01, 0x01, val ? 0xff : 0x00]);
}

function derBitString(bytes: Buffer, unusedBits = 0): Buffer {
  return derTag(0x03, Buffer.concat([Buffer.from([unusedBits & 0x07]), bytes]));
}

function derOctetString(bytes: Buffer): Buffer {
  return derTag(0x04, bytes);
}

function derUtf8(str: string): Buffer {
  return derTag(0x0c, Buffer.from(str, 'utf8'));
}

function derExplicit(tagNum: number, inner: Buffer): Buffer {
  return derTag(0xa0 | (tagNum & 0x1f), inner);
}

function derOid(arcs: number[]): Buffer {
  const out: number[] = [40 * arcs[0] + arcs[1]];
  for (let i = 2; i < arcs.length; i += 1) {
    let val = arcs[i];
    if (val === 0) {
      out.push(0);
      continue;
    }
    const enc: number[] = [];
    while (val > 0) {
      enc.unshift(val & 0x7f);
      val >>= 7;
    }
    for (let k = 0; k < enc.length - 1; k += 1) {
      enc[k] |= 0x80;
    }
    out.push(...enc);
  }
  return derTag(0x06, Buffer.from(out));
}

function derTime(date: Date): Buffer {
  const yyyy = date.getUTCFullYear();
  const pad2 = (n: number) => String(n).padStart(2, '0');
  const mm = pad2(date.getUTCMonth() + 1);
  const dd = pad2(date.getUTCDate());
  const hh = pad2(date.getUTCHours());
  const mi = pad2(date.getUTCMinutes());
  const ss = pad2(date.getUTCSeconds());
  if (yyyy >= 1950 && yyyy <= 2049) {
    const yy = pad2(yyyy % 100);
    return derTag(0x17, Buffer.from(`${yy}${mm}${dd}${hh}${mi}${ss}Z`, 'ascii'));
  }
  return derTag(0x18, Buffer.from(`${String(yyyy).padStart(4, '0')}${mm}${dd}${hh}${mi}${ss}Z`, 'ascii'));
}

function derExtension(oid: number[], critical: boolean, valueDer: Buffer): Buffer {
  const parts = [derOid(oid)];
  if (critical) parts.push(derBool(true));
  parts.push(derOctetString(valueDer));
  return derSeq(...parts);
}

function derToPem(der: Buffer, label: string): string {
  const b64 = der.toString('base64');
  const lines = b64.match(/.{1,64}/g) || [];
  return `-----BEGIN ${label}-----\n${lines.join('\n')}\n-----END ${label}-----\n`;
}

export function generateSelfSignedEcdsaCert(commonName: string, validityDays = 3650): TlsIdentity {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('ec', {
    namedCurve: 'prime256v1',
  });
  const spkiDer = publicKey.export({ type: 'spki', format: 'der' }) as Buffer;
  const keyPem = privateKey.export({ type: 'pkcs8', format: 'pem' }) as string;

  const serialBytes = crypto.randomBytes(16);
  serialBytes[0] &= 0x7f;
  if (serialBytes[0] === 0) serialBytes[0] = 0x01;

  // ecdsa-with-SHA256 (1.2.840.10045.4.3.2) — no NULL params per RFC 5758
  const sigAlg = derSeq(derOid([1, 2, 840, 10045, 4, 3, 2]));

  const cleanCn = (commonName || 'vela-device').replace(/[^\x20-\x7e]/g, '_').slice(0, 64);
  const nameDer = derSeq(derSet(derSeq(derOid([2, 5, 4, 3]), derUtf8(cleanCn))));

  const now = Date.now();
  const notBefore = new Date(now - 24 * 60 * 60 * 1000);
  const notAfter = new Date(now + validityDays * 24 * 60 * 60 * 1000);
  const validityDer = derSeq(derTime(notBefore), derTime(notAfter));

  const sanDer = derSeq(
    derTag(0x82, Buffer.from('vela.local', 'ascii')),
    derTag(0x82, Buffer.from('localhost', 'ascii')),
    derTag(0x87, Buffer.from([127, 0, 0, 1]))
  );

  const extensionsDer = derExplicit(
    3,
    derSeq(
      // BasicConstraints (cA = FALSE)
      derExtension([2, 5, 29, 19], true, derSeq()),
      // KeyUsage (digitalSignature = bit 0 -> 0x80, 7 unused bits)
      derExtension([2, 5, 29, 15], true, derBitString(Buffer.from([0x80]), 7)),
      // ExtendedKeyUsage (serverAuth + clientAuth)
      derExtension(
        [2, 5, 29, 37],
        false,
        derSeq(derOid([1, 3, 6, 1, 5, 5, 7, 3, 1]), derOid([1, 3, 6, 1, 5, 5, 7, 3, 2]))
      ),
      // SubjectAlternativeName
      derExtension([2, 5, 29, 17], false, sanDer)
    )
  );

  const tbsDer = derSeq(
    derExplicit(0, derInt(Buffer.from([0x02]))), // X.509 v3
    derInt(serialBytes),
    sigAlg,
    nameDer,
    validityDer,
    nameDer,
    spkiDer,
    extensionsDer
  );

  const sigDer = crypto.sign('sha256', tbsDer, privateKey);
  const certDer = derSeq(tbsDer, sigAlg, derBitString(sigDer, 0));
  const certPem = derToPem(certDer, 'CERTIFICATE');
  const certFingerprint = sha256Hex(certDer);

  // Self-check parseability via OpenSSL/Node X509Certificate
  const x509 = new crypto.X509Certificate(certDer);
  if (!x509.verify(publicKey)) {
    throw new Error('Generated X.509 self-signed certificate failed self-verification');
  }

  return { certPem, keyPem, certDer, certFingerprint };
}

export function ensureTlsIdentity(
  certPath: string,
  keyPath: string,
  deviceId: string
): TlsIdentity {
  try {
    if (fs.existsSync(certPath) && fs.existsSync(keyPath)) {
      const certPem = fs.readFileSync(certPath, 'utf8');
      const keyPem = fs.readFileSync(keyPath, 'utf8');
      const x509 = new crypto.X509Certificate(certPem);
      const priv = crypto.createPrivateKey(keyPem);
      const pubFromPriv = crypto.createPublicKey(priv);
      const pubMatches =
        pubFromPriv.export({ type: 'spki', format: 'der' }).equals(
          x509.publicKey.export({ type: 'spki', format: 'der' })
        );
      const validToMs = Date.parse(x509.validTo);
      const notExpiringSoon = !Number.isNaN(validToMs) && validToMs - Date.now() > 30 * 86400_000;
      if (pubMatches && notExpiringSoon) {
        const certDer = Buffer.from(x509.raw);
        return {
          certPem,
          keyPem,
          certDer,
          certFingerprint: sha256Hex(certDer),
        };
      }
    }
  } catch {
    // Regenerate below if corrupted/invalid
  }

  const generated = generateSelfSignedEcdsaCert(`vela-${deviceId}`);
  try {
    fs.mkdirSync(path.dirname(certPath), { recursive: true });
    fs.writeFileSync(certPath, generated.certPem, 'utf8');
    fs.writeFileSync(keyPath, generated.keyPem, { encoding: 'utf8', mode: 0o600 });
  } catch (err) {
    console.warn('[Vela] Could not persist TLS cert/key:', (err as Error).message);
  }
  return generated;
}

/**
 * Strictly pinned HTTPS agent: completes TLS handshake and verifies the server's
 * leaf certificate SHA-256 equals `expectedFingerprint` BEFORE invoking the Agent
 * socket callback — so ZERO HTTP headers, Bearer tokens, or payload bytes are ever
 * sent to a mismatched/forged peer.
 */
export class PinnedHttpsAgent extends https.Agent {
  private readonly expectedFingerprint: string;

  constructor(expectedFingerprint: string, opts: https.AgentOptions = {}) {
    const normalized = normalizeCertFingerprint(expectedFingerprint);
    if (!normalized) {
      throw new Error('Invalid pinned certificate fingerprint');
    }
    super({
      keepAlive: opts.keepAlive ?? true,
      maxSockets: opts.maxSockets ?? 4,
      maxCachedSessions: 0,
      ...opts,
    });
    this.expectedFingerprint = normalized;
  }

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  public override createConnection(options: any, callback?: any): tls.TLSSocket {
    const host = String(options.host || options.hostname || '');
    const port = Number(options.port || 443);

    const socket = tls.connect({
      host,
      port,
      rejectUnauthorized: false,
      minVersion: 'TLSv1.2',
    });

    let done = false;
    const finish = (err: Error | null, sock?: tls.TLSSocket) => {
      if (done) return;
      done = true;
      if (typeof callback === 'function') {
        callback(err, sock);
      } else if (err) {
        socket.destroy(err);
      }
    };

    socket.once('secureConnect', () => {
      try {
        const peerCert = socket.getPeerCertificate(false);
        const raw = peerCert?.raw;
        const actual = raw ? sha256Hex(raw) : '';
        if (!actual || !safeCompareFingerprint(actual, this.expectedFingerprint)) {
          const mismatch = new TlsPinMismatchError(this.expectedFingerprint, actual);
          socket.destroy();
          finish(mismatch);
          return;
        }
        finish(null, socket);
      } catch (err) {
        socket.destroy();
        finish(err as Error);
      }
    });

    socket.once('error', (err) => {
      finish(err);
    });

    // When Node's http.Agent passes a callback, returning undefined instructs Agent
    // to wait for callback(err, socket) BEFORE writing ANY HTTP headers/Bearer token!
    if (typeof callback === 'function') {
      return undefined as unknown as tls.TLSSocket;
    }
    return socket;
  }
}

const pinnedAgentCache = new Map<string, PinnedHttpsAgent>();

export function getPinnedHttpsAgent(expectedFingerprint: string): PinnedHttpsAgent {
  const norm = normalizeCertFingerprint(expectedFingerprint);
  if (!norm) throw new Error('Invalid pinned certificate fingerprint');
  const existing = pinnedAgentCache.get(norm);
  if (existing) return existing;
  if (pinnedAgentCache.size > 32) {
    const oldestKey = pinnedAgentCache.keys().next().value;
    if (oldestKey) {
      pinnedAgentCache.get(oldestKey)?.destroy();
      pinnedAgentCache.delete(oldestKey);
    }
  }
  const agent = new PinnedHttpsAgent(norm, { keepAlive: true, maxSockets: 4 });
  pinnedAgentCache.set(norm, agent);
  return agent;
}

export function destroyPinnedHttpsAgents(): void {
  for (const agent of pinnedAgentCache.values()) {
    agent.destroy();
  }
  pinnedAgentCache.clear();
}

export function pinnedHttpsGetJson<T>(
  host: string,
  port: number,
  reqPath: string,
  expectedFingerprint: string,
  headers: Record<string, string> = {},
  timeoutMs = 3000
): Promise<{ status: number; data: T | null; raw: string }> {
  return new Promise((resolve, reject) => {
    let agent: PinnedHttpsAgent;
    try {
      agent = getPinnedHttpsAgent(expectedFingerprint);
    } catch (err) {
      reject(err);
      return;
    }

    let settled = false;
    const done = (err: Error | null, res?: { status: number; data: T | null; raw: string }) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      if (err) reject(err);
      else resolve(res!);
    };

    const req = https.request(
      {
        hostname: host,
        port,
        path: reqPath,
        method: 'GET',
        agent,
        headers,
        timeout: timeoutMs,
      },
      (res) => {
        const chunks: Buffer[] = [];
        res.on('data', (c: Buffer) => chunks.push(c));
        res.on('end', () => {
          const raw = Buffer.concat(chunks).toString('utf8');
          let data: T | null = null;
          try {
            data = JSON.parse(raw) as T;
          } catch {
            data = null;
          }
          done(null, { status: res.statusCode || 500, data, raw });
        });
        res.on('error', (err) => done(err));
      }
    );

    const timer = setTimeout(() => {
      req.destroy(new Error(`HTTPS timeout (${timeoutMs}ms)`));
    }, timeoutMs);

    req.on('timeout', () => req.destroy(new Error(`HTTPS timeout (${timeoutMs}ms)`)));
    req.on('error', (err) => done(err));
    req.end();
  });
}
