import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { createRequire } from 'node:module';
import { build } from 'esbuild';

const require = createRequire(import.meta.url);

async function loadTsModule(entryPoint) {
  const res = await build({
    entryPoints: [entryPoint],
    bundle: true,
    platform: 'node',
    target: 'node20',
    format: 'cjs',
    external: ['electron', 'ws'],
    write: false,
  });
  const mod = { exports: {} };
  const fn = new Function('require', 'module', 'exports', '__filename', '__dirname', res.outputFiles[0].text);
  fn(require, mod, mod.exports, path.resolve(entryPoint), path.dirname(path.resolve(entryPoint)));
  return mod.exports;
}

function getFreePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.listen(0, '127.0.0.1', () => {
      const addr = srv.address();
      const port = typeof addr === 'object' && addr ? addr.port : 0;
      srv.close(() => resolve(port));
    });
    srv.on('error', reject);
  });
}

function rawRequest(isHttps, options, body) {
  return new Promise((resolve, reject) => {
    const mod = isHttps ? https : http;
    const req = mod.request(options, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const raw = Buffer.concat(chunks).toString('utf8');
        let json = null;
        try {
          json = JSON.parse(raw);
        } catch {
          json = null;
        }
        resolve({ status: res.statusCode, headers: res.headers, raw, json });
      });
    });
    req.on('error', reject);
    if (body) req.write(body);
    req.end();
  });
}

function sha256(buf) {
  return crypto.createHash('sha256').update(buf).digest('hex').toLowerCase();
}

async function run() {
  const [proto, tlsMod, receiverMod, senderMod] = await Promise.all([
    loadTsModule('../shared/protocol.ts'),
    loadTsModule('src/main/tls.ts'),
    loadTsModule('src/main/receiver.ts'),
    loadTsModule('src/main/sender.ts'),
  ]);

  const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'vela-sprint2-test-'));
  const dropDir = path.join(tmpRoot, 'drop');
  const srcDir = path.join(tmpRoot, 'src');
  fs.mkdirSync(dropDir, { recursive: true });
  fs.mkdirSync(srcDir, { recursive: true });

  let receiver = null;

  try {
    // ---------------------------------------------------------
    // 1. Offline ECDSA P-256 X.509 v3 cert generation & reload
    // ---------------------------------------------------------
    const certPath = path.join(tmpRoot, 'tls-cert.pem');
    const keyPath = path.join(tmpRoot, 'tls-key.pem');
    const id1 = tlsMod.ensureTlsIdentity(certPath, keyPath, 'pc-receiver-test');
    assert.match(id1.certFingerprint, /^[0-9a-f]{64}$/, 'certFingerprint must be 64-char hex SHA-256');
    const id1Reloaded = tlsMod.ensureTlsIdentity(certPath, keyPath, 'pc-receiver-test');
    assert.equal(id1Reloaded.certFingerprint, id1.certFingerprint, 'reloaded certFingerprint must match');
    const forgedId = tlsMod.generateSelfSignedEcdsaCert('vela-forged-attacker');
    assert.notEqual(forgedId.certFingerprint, id1.certFingerprint);
    console.log('[PASS] 1a. Offline ECDSA P-256 X.509 v3 cert generation, persistence & fingerprint');

    // ---------------------------------------------------------
    // 2. Path-traversal sanitization unit tests
    // ---------------------------------------------------------
    assert.equal(proto.sanitizeRelPath('MyFolder/SubDir/report.pdf'), 'MyFolder/SubDir/report.pdf');
    assert.equal(proto.sanitizeRelPath('MyFolder\\SubDir\\report.pdf'), 'MyFolder/SubDir/report.pdf');
    assert.equal(proto.sanitizeRelPath('/MyFolder//SubDir/./report.pdf'), 'MyFolder/SubDir/report.pdf');
    assert.equal(proto.sanitizeRelPath(encodeURIComponent('Photos 2026/Summer/pic.jpg')), 'Photos 2026/Summer/pic.jpg');
    assert.equal(proto.sanitizeRelPath('../etc/passwd'), '', 'must reject leading ..');
    assert.equal(proto.sanitizeRelPath('safe/../../evil.exe'), '', 'must reject nested ..');
    assert.equal(proto.sanitizeRelPath('C:\\Windows\\System32\\cmd.exe'), '', 'must reject Windows drive letter');
    assert.equal(proto.sanitizeRelPath('folder/file\0.txt'), '', 'must reject null byte');
    assert.equal(proto.sanitizeRelPath('folder/file.txt:ads'), '', 'must reject NTFS ADS colon');
    console.log('[PASS] 2a. Strict X-Vela-Rel-Path traversal sanitization');

    // ---------------------------------------------------------
    // 3. Dual-port HTTP/HTTPS server + Strict Pinning + 426 Guard
    // ---------------------------------------------------------
    const httpPort = await getFreePort();
    const httpsPort = await getFreePort();
    const sharedSecret = crypto.randomBytes(24).toString('hex');

    const receiverConfig = {
      token: '',
      deviceId: 'pc-receiver',
      name: 'Receiver PC',
      kind: 'pc',
      lanIp: '127.0.0.1',
      tailscaleIp: '',
      httpPort,
      httpsPort,
      accentColor: '#93C5FD',
      signalingUrls: [],
      vaultUrls: [],
      dropDir,
      autoClipboardSync: true,
      autoOpenReceived: false,
      sortByCategory: true,
      bleProximityEnabled: false,
      startOnLogin: false,
      activeTargetId: null,
      configPath: path.join(tmpRoot, 'config.json'),
      pairedPath: path.join(tmpRoot, 'paired.json'),
      tlsCertPath: certPath,
      tlsKeyPath: keyPath,
    };

    const pairedSender = {
      deviceId: 'pc-sender',
      name: 'Sender PC',
      kind: 'pc',
      sharedSecret,
      lanIp: '127.0.0.1',
      tailscaleIp: '',
      httpPort: 3102,
      httpsPort: 3112,
      certFingerprint: forgedId.certFingerprint,
      accentColor: '#93C5FD',
      pairedAt: Date.now(),
    };

    const legacySecret = crypto.randomBytes(24).toString('hex');
    const legacyPeer = {
      deviceId: 'android-legacy-v101',
      name: 'Legacy Phone',
      kind: 'phone',
      sharedSecret: legacySecret,
      lanIp: '127.0.0.1',
      tailscaleIp: '',
      httpPort: 3103,
      accentColor: '#93C5FD',
      pairedAt: Date.now(),
    };

    receiver = new receiverMod.LocalHttpReceiver(
      receiverConfig,
      id1,
      (id) =>
        id === pairedSender.deviceId
          ? pairedSender
          : id === legacyPeer.deviceId
            ? legacyPeer
            : null,
      (tok) =>
        tok === sharedSecret ? pairedSender : tok === legacySecret ? legacyPeer : null,
      () => true
    );
    await receiver.start();

    // 3a. HTTP /health exposes httpsPort + certFingerprint
    const healthRes = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.health,
      method: 'GET',
    });
    assert.equal(healthRes.status, 200);
    assert.equal(healthRes.json.httpsPort, httpsPort);
    assert.equal(healthRes.json.certFingerprint, id1.certFingerprint);

    // 3b. /auth/cert requires valid Bearer auth
    const unauthCert = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.authCert,
      method: 'GET',
    });
    assert.equal(unauthCert.status, 401);

    const authCert = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.authCert,
      method: 'GET',
      headers: { Authorization: `Bearer ${sharedSecret}` },
    });
    assert.equal(authCert.status, 200);
    assert.equal(authCert.json.certFingerprint, id1.certFingerprint);
    assert.equal(authCert.json.httpsPort, httpsPort);

    // 3c. Strict pinned HTTPS accepts valid cert
    const validTlsRes = await tlsMod.pinnedHttpsGetJson(
      '127.0.0.1',
      httpsPort,
      proto.PATHS.health,
      id1.certFingerprint
    );
    assert.equal(validTlsRes.status, 200);
    assert.equal(validTlsRes.data.deviceId, 'pc-receiver');

    // 3d. Strict pinned HTTPS REJECTS mismatched/forged cert with TLS_PIN_MISMATCH
    let pinErr = null;
    try {
      await tlsMod.pinnedHttpsGetJson(
        '127.0.0.1',
        httpsPort,
        proto.PATHS.health,
        forgedId.certFingerprint
      );
    } catch (err) {
      pinErr = err;
    }
    assert.ok(pinErr && tlsMod.isTlsPinMismatchError(pinErr), 'must fail hard with TLS_PIN_MISMATCH');

    // 3e. Plaintext HTTP /beam/upload & /beam/upload-status return 426 Upgrade Required for TLS peer
    const plainUpload = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.peerUpload,
        method: 'POST',
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [proto.HEADERS.senderId]: 'pc-sender',
          [proto.HEADERS.filename]: 'test.txt',
          'Content-Length': '5',
        },
      },
      Buffer.from('hello')
    );
    assert.equal(plainUpload.status, 426);
    assert.equal(plainUpload.json.error, 'tls_required');

    const plainStatus = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: `${proto.PATHS.peerUploadStatus}?transferId=t1`,
      method: 'GET',
      headers: { Authorization: `Bearer ${sharedSecret}` },
    });
    assert.equal(plainStatus.status, 426);

    // 3f. Legacy v1.0.1 paired peer (without certFingerprint/httpsPort) still accepted over HTTP
    const legacyHttpUpload = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.peerUpload,
        method: 'POST',
        headers: {
          [proto.HEADERS.token]: legacySecret,
          [proto.HEADERS.senderId]: legacyPeer.deviceId,
          [proto.HEADERS.filename]: 'legacy-v101.txt',
          'Content-Length': '6',
        },
      },
      Buffer.from('legacy')
    );
    assert.equal(legacyHttpUpload.status, 200);
    assert.equal(legacyHttpUpload.json.ok, true);
    console.log('[PASS] 3. Dual-port HTTPS, /auth/cert auth, strict cert pinning (accept valid / reject forged), 426 guard + legacy v1.0.1 compat');

    // ---------------------------------------------------------
    // 4. BeamSender strict pin rejection (ZERO silent HTTP fallback)
    // ---------------------------------------------------------
    const stubSignaling = { state: 'offline', route: null, send: () => false };
    const senderConfig = { ...receiverConfig, deviceId: 'pc-sender', name: 'Sender PC' };
    const peerTargetValid = {
      deviceId: 'pc-receiver',
      name: 'Receiver PC',
      kind: 'pc',
      online: true,
      paired: true,
      lanIp: '127.0.0.1',
      tailscaleIp: '',
      httpPort,
      httpsPort,
      certFingerprint: id1.certFingerprint,
      rttMs: 1,
      lastSeen: Date.now(),
      accentColor: '#93C5FD',
    };

    const tinyFile = path.join(srcDir, 'tiny.txt');
    fs.writeFileSync(tinyFile, 'hello-pinned-world', 'utf8');

    const senderBadPin = new senderMod.BeamSender(
      senderConfig,
      stubSignaling,
      () => sharedSecret,
      () => {},
      () => {},
      () => {},
      () => ({ httpsPort, certFingerprint: forgedId.certFingerprint })
    );
    const badPinResult = await senderBadPin.sendFile(
      { ...peerTargetValid, certFingerprint: forgedId.certFingerprint },
      tinyFile
    );
    assert.equal(badPinResult.ok, false);
    assert.match(badPinResult.error || '', /TLS_PIN_MISMATCH/, 'BeamSender must fail hard on pin mismatch');
    console.log('[PASS] 4. BeamSender enforces strict TLS pin with zero plaintext fallback');

    // ---------------------------------------------------------
    // 5. Recursive whole folder transfer over pinned HTTPS + traversal reject
    // ---------------------------------------------------------
    const folderRoot = path.join(srcDir, 'ProjectAlpha');
    fs.mkdirSync(path.join(folderRoot, 'Docs'), { recursive: true });
    fs.mkdirSync(path.join(folderRoot, 'Assets', 'Sub'), { recursive: true });
    const f1Bytes = Buffer.from('Vela Sprint 2 nested doc payload\n', 'utf8');
    const f2Bytes = crypto.randomBytes(64 * 1024);
    fs.writeFileSync(path.join(folderRoot, 'Docs', 'readme.txt'), f1Bytes);
    fs.writeFileSync(path.join(folderRoot, 'Assets', 'Sub', 'texture.bin'), f2Bytes);

    const sender = new senderMod.BeamSender(
      senderConfig,
      stubSignaling,
      () => sharedSecret,
      () => {},
      () => {},
      () => {},
      () => ({ httpsPort, certFingerprint: id1.certFingerprint }),
      async () => ({ httpsPort, certFingerprint: id1.certFingerprint }),
      { chunkThresholdBytes: 256 * 1024, chunkSizeBytes: 256 * 1024 }
    );

    const folderRes = await sender.sendBatch(peerTargetValid, [folderRoot]);
    assert.equal(folderRes.ok, true, `Folder send failed: ${folderRes.error}`);

    const savedDoc = path.join(dropDir, 'ProjectAlpha', 'Docs', 'readme.txt');
    const savedTex = path.join(dropDir, 'ProjectAlpha', 'Assets', 'Sub', 'texture.bin');
    assert.equal(fs.existsSync(savedDoc), true, 'Nested Docs/readme.txt must exist (no category sort override)');
    assert.equal(fs.existsSync(savedTex), true, 'Nested Assets/Sub/texture.bin must exist');
    assert.equal(sha256(fs.readFileSync(savedDoc)), sha256(f1Bytes));
    assert.equal(sha256(fs.readFileSync(savedTex)), sha256(f2Bytes));

    // Reject path-traversal header over HTTPS
    const traversalRes = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: httpsPort,
        path: proto.PATHS.peerUpload,
        method: 'POST',
        agent: tlsMod.getPinnedHttpsAgent(id1.certFingerprint),
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [proto.HEADERS.senderId]: 'pc-sender',
          [proto.HEADERS.filename]: 'evil.txt',
          [proto.HEADERS.relPath]: encodeURIComponent('../../evil.txt'),
          'Content-Length': '4',
        },
      },
      Buffer.from('evil')
    );
    assert.equal(traversalRes.status, 400);
    assert.equal(traversalRes.json.error, 'invalid_rel_path');
    assert.equal(fs.existsSync(path.join(tmpRoot, 'evil.txt')), false);
    console.log('[PASS] 5. Whole-folder nested transfer over pinned HTTPS & traversal rejection');

    // ---------------------------------------------------------
    // 6. Resumable Chunked Upload: mid-file disconnect + resume + 409 + 422 rollback + cancel cleanup
    // ---------------------------------------------------------
    const bigFilePath = path.join(srcDir, 'big-video.bin');
    const chunkSize = 256 * 1024;
    const totalSize = chunkSize * 5 + 12_345; // 5 full chunks + 1 tail chunk
    const bigBuf = crypto.randomBytes(totalSize);
    fs.writeFileSync(bigFilePath, bigBuf);

    const resumeTransferId = 'chunk-resume-test-01';
    const pinnedAgent = tlsMod.getPinnedHttpsAgent(id1.certFingerprint);

    // 6a. Upload chunk 0 (0..256KB)
    const c0 = bigBuf.subarray(0, chunkSize);
    const r0 = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: httpsPort,
        path: proto.PATHS.peerUploadChunk,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [proto.HEADERS.senderId]: 'pc-sender',
          [proto.HEADERS.transferId]: resumeTransferId,
          [proto.HEADERS.fileName]: 'big-video.bin',
          [proto.HEADERS.mimeType]: 'application/octet-stream',
          [proto.HEADERS.totalSize]: String(totalSize),
          [proto.HEADERS.chunkOffset]: '0',
          [proto.HEADERS.chunkLength]: String(c0.length),
          [proto.HEADERS.chunkSha256]: sha256(c0),
          'Content-Length': String(c0.length),
        },
      },
      c0
    );
    assert.equal(r0.status, 200);
    assert.equal(r0.json.receivedBytes, chunkSize);
    assert.equal(r0.json.completed, false);

    // 6b. Wrong offset -> 409 offset_mismatch with authoritative receivedBytes
    const wrongOff = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: httpsPort,
        path: proto.PATHS.peerUploadChunk,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [proto.HEADERS.senderId]: 'pc-sender',
          [proto.HEADERS.transferId]: resumeTransferId,
          [proto.HEADERS.fileName]: 'big-video.bin',
          [proto.HEADERS.mimeType]: 'application/octet-stream',
          [proto.HEADERS.totalSize]: String(totalSize),
          [proto.HEADERS.chunkOffset]: String(chunkSize * 2),
          [proto.HEADERS.chunkLength]: String(c0.length),
          [proto.HEADERS.chunkSha256]: sha256(c0),
          'Content-Length': String(c0.length),
        },
      },
      c0
    );
    assert.equal(wrongOff.status, 409);
    assert.equal(wrongOff.json.error, 'offset_mismatch');
    assert.equal(wrongOff.json.receivedBytes, chunkSize);

    // 6c. Corrupted SHA-256 -> 422 chunk_hash_mismatch + rollback truncate to exact offset
    const c1 = bigBuf.subarray(chunkSize, chunkSize * 2);
    const badHashRes = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: httpsPort,
        path: proto.PATHS.peerUploadChunk,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [proto.HEADERS.senderId]: 'pc-sender',
          [proto.HEADERS.transferId]: resumeTransferId,
          [proto.HEADERS.fileName]: 'big-video.bin',
          [proto.HEADERS.mimeType]: 'application/octet-stream',
          [proto.HEADERS.totalSize]: String(totalSize),
          [proto.HEADERS.chunkOffset]: String(chunkSize),
          [proto.HEADERS.chunkLength]: String(c1.length),
          [proto.HEADERS.chunkSha256]: '0'.repeat(64),
          'Content-Length': String(c1.length),
        },
      },
      c1
    );
    assert.equal(badHashRes.status, 422);
    assert.equal(badHashRes.json.error, 'chunk_hash_mismatch');
    assert.equal(badHashRes.json.receivedBytes, chunkSize);

    // Verify GET & HEAD /beam/upload-status report exact rolled-back offset
    const statusGet = await rawRequest(true, {
      hostname: '127.0.0.1',
      port: httpsPort,
      path: `${proto.PATHS.peerUploadStatus}?transferId=${resumeTransferId}`,
      method: 'GET',
      agent: pinnedAgent,
      headers: { Authorization: `Bearer ${sharedSecret}` },
    });
    assert.equal(statusGet.status, 200);
    assert.equal(statusGet.json.receivedBytes, chunkSize);
    assert.equal(statusGet.json.completed, false);

    const statusHead = await rawRequest(true, {
      hostname: '127.0.0.1',
      port: httpsPort,
      path: `${proto.PATHS.peerUploadStatus}?transferId=${resumeTransferId}`,
      method: 'HEAD',
      agent: pinnedAgent,
      headers: { Authorization: `Bearer ${sharedSecret}` },
    });
    assert.equal(statusHead.status, 200);
    assert.equal(Number(statusHead.headers[proto.HEADERS.receivedBytes.toLowerCase()]), chunkSize);

    // 6d. Resume remaining chunks via BeamSender.sendFileChunked from exact offset (never resetting to 0!)
    const progressPoints = [];
    const chunkedResult = await sender.sendFileChunked({
      target: peerTargetValid,
      tlsInfo: { httpsPort, certFingerprint: id1.certFingerprint },
      filePath: bigFilePath,
      sizeBytes: totalSize,
      transferId: resumeTransferId,
      filename: 'big-video.bin',
      mime: 'application/octet-stream',
      authToken: sharedSecret,
      onProgress: (sent) => progressPoints.push(sent),
    });
    assert.equal(chunkedResult.response.ok, true);
    assert.ok(progressPoints.length > 0 && progressPoints[0] >= chunkSize, 'Resume must start at committed offset, never 0');
    assert.equal(progressPoints[progressPoints.length - 1], totalSize);
    assert.equal(sha256(fs.readFileSync(chunkedResult.response.savedPath)), sha256(bigBuf));
    assert.equal(
      fs.existsSync(path.join(dropDir, '.vela-partial', `${resumeTransferId}.part`)),
      false,
      '.part file must be finalized & removed'
    );

    // 6e. Cancel cleans up staging .part file immediately
    const cancelTransferId = 'chunk-cancel-test-02';
    const rCancel0 = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: httpsPort,
        path: proto.PATHS.peerUploadChunk,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          [proto.HEADERS.senderId]: 'pc-sender',
          [proto.HEADERS.transferId]: cancelTransferId,
          [proto.HEADERS.fileName]: 'cancelled.bin',
          [proto.HEADERS.mimeType]: 'application/octet-stream',
          [proto.HEADERS.totalSize]: String(totalSize),
          [proto.HEADERS.chunkOffset]: '0',
          [proto.HEADERS.chunkLength]: String(c0.length),
          [proto.HEADERS.chunkSha256]: sha256(c0),
          'Content-Length': String(c0.length),
        },
      },
      c0
    );
    assert.equal(rCancel0.status, 200);
    const partPathCancel = path.join(dropDir, '.vela-partial', `${cancelTransferId}.part`);
    assert.equal(fs.existsSync(partPathCancel), true);

    const cancelBody = Buffer.from(
      JSON.stringify({ fromId: 'pc-sender', scope: 'item', transferId: cancelTransferId }),
      'utf8'
    );
    const cancelRes = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: httpsPort,
        path: proto.PATHS.peerCancel,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${sharedSecret}`,
          'Content-Type': 'application/json',
          'Content-Length': String(cancelBody.length),
        },
      },
      cancelBody
    );
    assert.equal(cancelRes.status, 200);
    await new Promise((r) => setTimeout(r, 80));
    assert.equal(fs.existsSync(partPathCancel), false, 'Cancel must delete staging .part file');
    console.log('[PASS] 6. Resumable chunked upload: 409 offset check, 422 SHA-256 rollback, exact-offset resume, cancel cleanup');

    console.log('ALL_SPRINT2_TESTS=PASS');
  } finally {
    if (receiver) receiver.stop();
    tlsMod.destroyPinnedHttpsAgents();
    fs.rmSync(tmpRoot, { recursive: true, force: true });
  }
}

run().catch((err) => {
  console.error('SPRINT2_TEST_FAIL:', err);
  process.exit(1);
});
