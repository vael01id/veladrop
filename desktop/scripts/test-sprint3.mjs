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
        const buf = Buffer.concat(chunks);
        const raw = buf.toString('utf8');
        let json = null;
        try {
          json = JSON.parse(raw);
        } catch {
          json = null;
        }
        resolve({ status: res.statusCode, headers: res.headers, buf, raw, json });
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
  const [proto, tlsMod, webDropMod, receiverMod, senderMod] = await Promise.all([
    loadTsModule('../shared/protocol.ts'),
    loadTsModule('src/main/tls.ts'),
    loadTsModule('src/main/webdrop.ts'),
    loadTsModule('src/main/receiver.ts'),
    loadTsModule('src/main/sender.ts'),
  ]);

  const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'vela-sprint3-test-'));
  const dropDir = path.join(tmpRoot, 'drop');
  const srcDir = path.join(tmpRoot, 'src');
  const pairedJsonPath = path.join(tmpRoot, 'paired.json');
  fs.mkdirSync(dropDir, { recursive: true });
  fs.mkdirSync(srcDir, { recursive: true });

  let receiver = null;
  let webDrop = null;

  try {
    // ---------------------------------------------------------
    // 1. Offline QR Matrix & SVG Generator (Zero External Deps)
    // ---------------------------------------------------------
    const sampleUrl = 'http://192.168.1.42:3102/drop?pin=482910';
    const matrix = webDropMod.generateQrMatrix(sampleUrl);
    assert.ok(Array.isArray(matrix) && matrix.length >= 21 && matrix.length <= 41, 'QR matrix size must be 21..41');
    assert.equal((matrix.length - 21) % 4, 0, 'QR dimension must satisfy 21 + 4*(v-1)');
    for (const row of matrix) {
      assert.equal(row.length, matrix.length, 'QR matrix must be square');
    }
    // Check top-left 7x7 finder border is dark
    for (let i = 0; i < 7; i += 1) {
      assert.equal(matrix[0][i], true, 'Finder top row dark');
      assert.equal(matrix[6][i], true, 'Finder bottom row dark');
      assert.equal(matrix[i][0], true, 'Finder left col dark');
      assert.equal(matrix[i][6], true, 'Finder right col dark');
    }
    // Check finder center 3x3 is dark
    assert.equal(matrix[3][3], true, 'Finder center dark');

    const qrSvg = webDropMod.generateQrSvg(sampleUrl);
    assert.ok(qrSvg.startsWith('<svg ') && qrSvg.endsWith('</svg>'), 'Valid inline SVG');
    assert.ok(!/https?:\/\/(?!www\.w3\.org\/2000\/svg)/i.test(qrSvg), 'QR SVG must have zero external URLs');
    assert.ok(!/#3b82f6/i.test(qrSvg), 'QR SVG must have zero royal blue');
    console.log(`[PASS] 1. Offline pure-TS QR matrix (${matrix.length}x${matrix.length}) & SVG generation`);

    // ---------------------------------------------------------
    // 2. Instant Link Handoff URL Validator (Strict Safety)
    // ---------------------------------------------------------
    assert.equal(proto.extractSingleHandoffUrl('https://example.com/path?a=1#top'), 'https://example.com/path?a=1#top');
    assert.equal(proto.extractSingleHandoffUrl('  http://192.168.1.10:3102/drop  '), 'http://192.168.1.10:3102/drop');
    assert.equal(proto.extractSingleHandoffUrl('http://localhost:8080/test'), 'http://localhost:8080/test');
    assert.equal(proto.extractSingleHandoffUrl('javascript:alert(1)'), null, 'Must reject javascript:');
    assert.equal(proto.extractSingleHandoffUrl('file:///C:/Windows/win.ini'), null, 'Must reject file:///');
    assert.equal(proto.extractSingleHandoffUrl('data:text/html,<h1>hi</h1>'), null, 'Must reject data:');
    assert.equal(proto.extractSingleHandoffUrl('ftp://files.example.com/a.zip'), null, 'Must reject ftp:');
    assert.equal(proto.extractSingleHandoffUrl('https://a.com\nhttps://b.com'), null, 'Must reject multi-line');
    assert.equal(proto.extractSingleHandoffUrl('check https://example.com now'), null, 'Must reject prose with URL');
    assert.equal(proto.extractSingleHandoffUrl('https://example.com/a b'), null, 'Must reject whitespace inside URL');
    assert.equal(proto.extractSingleHandoffUrl('hello world'), null, 'Must reject plain text');
    console.log('[PASS] 2. Strict extractSingleHandoffUrl validation');

    // ---------------------------------------------------------
    // 3. Spin up Receiver + WebDropManager + Guest Callbacks
    // ---------------------------------------------------------
    const httpPort = await getFreePort();
    const httpsPort = await getFreePort();
    const certPath = path.join(tmpRoot, 'tls-cert.pem');
    const keyPath = path.join(tmpRoot, 'tls-key.pem');
    const tlsId = tlsMod.ensureTlsIdentity(certPath, keyPath, 'pc-s3-receiver');

    const receiverConfig = {
      deviceId: 'pc-s3-receiver',
      name: 'Vela-S3-Host',
      dropDir,
      httpPort,
      httpsPort,
      wsRelayUrl: '',
      autoClipboard: false,
      sortByCategory: false,
      bleProximity: false,
      startOnLogin: false,
    };

    webDrop = new webDropMod.WebDropManager();
    let guestModeActive = false;
    let guestAutoAccept = true;
    const guestRequestsSeen = [];

    receiver = new receiverMod.LocalHttpReceiver(
      receiverConfig,
      tlsId,
      () => null,
      () => null,
      () => false,
      webDrop,
      {
        getGuestStatus: () => ({ active: guestModeActive, expiresInSec: guestModeActive ? 540 : 0 }),
        onGuestRequest: async (req) => {
          guestRequestsSeen.push(req);
          return guestAutoAccept;
        },
      }
    );

    const completedUploads = [];
    receiver.on('upload_complete', (ev) => completedUploads.push(ev));
    await receiver.start();

    // ---------------------------------------------------------
    // 4. Web Drop Inactive -> 403 Guards & Offline HTML
    // ---------------------------------------------------------
    const inactivePage = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.webDrop,
      method: 'GET',
    });
    assert.equal(inactivePage.status, 200);
    assert.ok(/Web Drop is currently inactive/i.test(inactivePage.raw), 'Inactive /drop page must inform user');
    assert.ok(!/https?:\/\//i.test(inactivePage.raw), 'Web Drop HTML must contain zero external URLs/CDNs');
    assert.ok(!/#3b82f6/i.test(inactivePage.raw), 'Web Drop HTML must contain zero royal blue');

    const inactiveAuth = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.webDropAuth,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      },
      JSON.stringify({ pin: '000000' })
    );
    assert.equal(inactiveAuth.status, 403, 'Inactive /drop/auth must return 403');

    const inactiveFiles = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.webDropFiles,
      method: 'GET',
    });
    assert.equal(inactiveFiles.status, 403, 'Inactive /drop/files must return 403');

    const inactiveUpload = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.webDropUpload,
        method: 'POST',
        headers: { [proto.HEADERS.fileName]: 'blocked.txt' },
      },
      Buffer.from('nope')
    );
    assert.equal(inactiveUpload.status, 403, 'Inactive /drop/upload must return 403');
    console.log('[PASS] 3. Web Drop inactive state returns offline HTML & 403 across all API routes');

    // ---------------------------------------------------------
    // 5. Web Drop Active: PIN Auth, Upload, Shared Download, Stop
    // ---------------------------------------------------------
    webDrop.start(60_000);
    const snap = webDrop.getSnapshot('127.0.0.1', httpPort);
    assert.equal(snap.active, true);
    assert.match(snap.pin, /^\d{6}$/, 'Web Drop PIN must be 6 digits');
    assert.ok(snap.qrSvg.startsWith('<svg '), 'Snapshot must carry inline QR SVG');

    // Stage a local file for browser download
    const sharedFilePath = path.join(srcDir, 'celestial-deck.bin');
    const sharedPayload = crypto.randomBytes(64 * 1024 + 313);
    fs.writeFileSync(sharedFilePath, sharedPayload);
    const staged = webDrop.addSharedFiles([sharedFilePath]);
    assert.equal(staged.length, 1);

    // Wrong PIN -> 401
    const badPinRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.webDropAuth,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      },
      JSON.stringify({ pin: snap.pin === '000000' ? '999999' : '000000' })
    );
    assert.equal(badPinRes.status, 401, 'Invalid PIN must return 401');

    // Valid PIN -> 200 + sessionToken
    const goodPinRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.webDropAuth,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      },
      JSON.stringify({ pin: snap.pin })
    );
    assert.equal(goodPinRes.status, 200, 'Valid PIN must return 200');
    assert.ok(goodPinRes.json?.ok && typeof goodPinRes.json.sessionToken === 'string' && goodPinRes.json.sessionToken.length >= 32);
    const dropToken = goodPinRes.json.sessionToken;

    // List shared files with valid drop token
    const listRes = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.webDropFiles,
      method: 'GET',
      headers: { [proto.HEADERS.dropToken]: dropToken },
    });
    assert.equal(listRes.status, 200);
    assert.equal(listRes.json.files.length, 1);
    assert.equal(listRes.json.files[0].name, 'celestial-deck.bin');

    // Download shared file & verify SHA-256
    const dlRes = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: `${proto.PATHS.webDropDownload}/${staged[0].id}?token=${encodeURIComponent(dropToken)}`,
      method: 'GET',
    });
    assert.equal(dlRes.status, 200);
    assert.equal(sha256(dlRes.buf), sha256(sharedPayload), 'Downloaded Web Drop file must match byte-for-byte');

    // Browser upload -> triggers incoming upload_complete labeled "Web Drop"
    const browserPayload = crypto.randomBytes(48 * 1024 + 97);
    const upRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.webDropUpload,
        method: 'POST',
        headers: {
          [proto.HEADERS.dropToken]: dropToken,
          [proto.HEADERS.fileName]: encodeURIComponent('photo from browser.png'),
          [proto.HEADERS.mimeType]: 'image/png',
          'Content-Length': String(browserPayload.length),
        },
      },
      browserPayload
    );
    assert.equal(upRes.status, 200, `Web Drop upload failed: ${upRes.raw}`);
    assert.equal(upRes.json?.ok, true);
    const lastEv = completedUploads[completedUploads.length - 1];
    assert.ok(lastEv, 'Expected upload_complete event');
    assert.equal(lastEv.fromNameOverride, 'Web Drop', 'Web Drop upload must label sender as Web Drop');
    assert.equal(sha256(fs.readFileSync(lastEv.savedPath)), sha256(browserPayload), 'Uploaded file SHA-256 mismatch');

    // Stop Web Drop -> token immediately invalidated (403)
    webDrop.stop();
    const afterStopFiles = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.webDropFiles,
      method: 'GET',
      headers: { [proto.HEADERS.dropToken]: dropToken },
    });
    assert.equal(afterStopFiles.status, 403, 'Stopped Web Drop must invalidate existing sessionToken');
    console.log('[PASS] 4. Web Drop PIN auth, browser upload ("Web Drop"), shared file download & stop invalidation');

    // ---------------------------------------------------------
    // 6. Everyone (10m) Guest Share: Off -> 403, On -> Ephemeral HTTPS + Single-Use
    // ---------------------------------------------------------
    const healthOff = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.health,
      method: 'GET',
    });
    assert.equal(healthOff.json.guestMode, false);

    const guestOffRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.guestRequest,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      },
      JSON.stringify({
        transferId: 'guest-off-1',
        fromDeviceId: 'guest-sender-1',
        fromName: 'Stranger-PC',
        fromPlatform: 'pc',
        fileName: 'hello.txt',
        fileSize: 5,
      })
    );
    assert.equal(guestOffRes.status, 403, 'Guest request when Everyone is OFF must return 403');
    assert.equal(guestOffRes.json?.error, 'guest_mode_off');

    // Turn Guest Mode ON
    guestModeActive = true;
    const healthOn = await rawRequest(false, {
      hostname: '127.0.0.1',
      port: httpPort,
      path: proto.PATHS.health,
      method: 'GET',
    });
    assert.equal(healthOn.json.guestMode, true);
    assert.ok(healthOn.json.guestExpiresInSec > 0);

    // Declined guest request -> accepted: false, no token
    guestAutoAccept = false;
    const declinedRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.guestRequest,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      },
      JSON.stringify({
        transferId: 'guest-decline-1',
        fromDeviceId: 'guest-sender-1',
        fromName: 'Stranger-PC',
        fromPlatform: 'pc',
        fileName: 'nope.txt',
        fileSize: 12,
      })
    );
    assert.equal(declinedRes.status, 200);
    assert.equal(declinedRes.json?.accepted, false);
    assert.equal(declinedRes.json?.guestToken, undefined);

    // Accepted guest transfer via BeamSender.sendGuestFile (strictly pinned HTTPS)
    guestAutoAccept = true;
    const senderConfig = {
      deviceId: 'guest-sender-pc',
      name: 'Guest-Sender-PC',
      dropDir: path.join(tmpRoot, 'sender-drop'),
      httpPort: await getFreePort(),
      httpsPort: await getFreePort(),
      wsRelayUrl: '',
      autoClipboard: false,
      sortByCategory: false,
      bleProximity: false,
      startOnLogin: false,
    };
    const stubSignaling = { send: () => {}, isConnected: () => false };
    const sender = new senderMod.BeamSender(
      senderConfig,
      stubSignaling,
      () => null,
      () => {},
      () => {},
      () => {},
      () => null,
      async () => null
    );
    const guestFilePath = path.join(srcDir, 'guest-brief.bin');
    const guestPayload = crypto.randomBytes(128 * 1024 + 55);
    fs.writeFileSync(guestFilePath, guestPayload);

    const guestTarget = {
      deviceId: 'pc-s3-receiver',
      name: 'Vela-S3-Host',
      platform: 'pc',
      lanIp: '127.0.0.1',
      httpPort,
      httpsPort,
      certFingerprint: tlsId.certFingerprint,
      online: true,
      lastSeenAt: Date.now(),
      guestMode: true,
    };

    const sendRes = await sender.sendGuestFile(guestTarget, guestFilePath);
    assert.equal(sendRes.ok, true, `sendGuestFile failed: ${sendRes.error}`);
    const guestEv = completedUploads[completedUploads.length - 1];
    assert.equal(guestEv.fromNameOverride, 'Guest-Sender-PC');
    assert.equal(sha256(fs.readFileSync(guestEv.savedPath)), sha256(guestPayload), 'Guest HTTPS transfer SHA-256 mismatch');
    assert.equal(fs.existsSync(pairedJsonPath), false, 'Guest Share must NEVER persist to paired.json');

    // Verify single-use consumption + HTTPS requirement directly on /guest/request -> /upload
    const directGrantRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.guestRequest,
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
      },
      JSON.stringify({
        transferId: 'single-use-tid-1',
        fromDeviceId: 'guest-raw',
        fromName: 'Guest-Raw',
        fromPlatform: 'android',
        fileName: 'once.txt',
        fileSize: 9,
      })
    );
    assert.equal(directGrantRes.status, 200);
    assert.equal(directGrantRes.json?.accepted, true);
    const ephemeralToken = directGrantRes.json.guestToken;
    assert.ok(typeof ephemeralToken === 'string' && ephemeralToken.length >= 32);

    // Attempt 0: Plaintext HTTP with guestToken MUST be rejected (HTTPS required)
    const plainGuestRes = await rawRequest(
      false,
      {
        hostname: '127.0.0.1',
        port: httpPort,
        path: proto.PATHS.peerUpload,
        method: 'POST',
        headers: {
          Authorization: `Bearer ${ephemeralToken}`,
          [proto.HEADERS.transferId]: 'single-use-tid-1',
          [proto.HEADERS.senderId]: 'guest-raw',
          [proto.HEADERS.fileName]: 'once.txt',
          'Content-Length': '9',
        },
      },
      Buffer.from('only-once')
    );
    assert.ok(plainGuestRes.status === 426 || plainGuestRes.status === 401, `Plaintext guest upload must be rejected, got ${plainGuestRes.status}`);

    // Attempt 1: Pinned HTTPS with matching transferId + guestToken -> 200 OK
    const pinnedAgent = tlsMod.getPinnedHttpsAgent(directGrantRes.json.certFingerprint);
    const firstUseRes = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: directGrantRes.json.httpsPort,
        path: proto.PATHS.peerUpload,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${ephemeralToken}`,
          [proto.HEADERS.transferId]: 'single-use-tid-1',
          [proto.HEADERS.senderId]: 'guest-raw',
          [proto.HEADERS.fileName]: 'once.txt',
          'Content-Length': '9',
        },
      },
      Buffer.from('only-once')
    );
    assert.equal(firstUseRes.status, 200, `First pinned HTTPS guest upload failed: ${firstUseRes.raw}`);

    // Attempt 2: Reusing SAME guestToken MUST fail with 401!
    const replayRes = await rawRequest(
      true,
      {
        hostname: '127.0.0.1',
        port: directGrantRes.json.httpsPort,
        path: proto.PATHS.peerUpload,
        method: 'POST',
        agent: pinnedAgent,
        headers: {
          Authorization: `Bearer ${ephemeralToken}`,
          [proto.HEADERS.transferId]: 'single-use-tid-1',
          [proto.HEADERS.senderId]: 'guest-raw',
          [proto.HEADERS.fileName]: 'twice.txt',
          'Content-Length': '9',
        },
      },
      Buffer.from('no-replay')
    );
    assert.equal(replayRes.status, 401, `Reused guestToken MUST return 401, got ${replayRes.status}`);
    console.log('[PASS] 5. Guest Share (Everyone 10m): 403 off, Accept/Decline, pinned HTTPS upload, zero pairing persistence & strictly single-use token');

    console.log('ALL_SPRINT3_TESTS=PASS');
  } finally {
    if (webDrop) webDrop.stop();
    if (receiver) {
      try {
        await Promise.resolve(receiver.stop());
      } catch {
        // ignore cleanup error
      }
    }
    fs.rmSync(tmpRoot, { recursive: true, force: true });
  }
}

run().catch((err) => {
  console.error('[FAIL] Sprint 3 test suite error:', err);
  process.exit(1);
});
