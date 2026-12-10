import type { DesktopStateSnapshot, UpdateStateSnapshot } from '../../../shared/ipc';

export function buildMockPreviewQrSvg(): string {
  // Deterministic 21x21 offline SVG pattern strictly for ?preview=mock QA visual capture
  const cells = [
    '111111101010101111111',
    '100000100101001000001',
    '101110101100101011101',
    '101110100011001011101',
    '101110101010101011101',
    '100000100100101000001',
    '111111101010101111111',
    '000000001101000000000',
    '101101110010110110101',
    '010010001101001001010',
    '110101101011010110011',
    '001010010100101001100',
    '101110101101011010110',
    '000000001010100101001',
    '111111100101101011010',
    '100000101010010100101',
    '101110101101101110110',
    '101110100010010001001',
    '101110101110101101101',
    '100000100101010010010',
    '111111101011001101011',
  ];
  const parts: string[] = [];
  for (let r = 0; r < cells.length; r += 1) {
    for (let c = 0; c < cells[r].length; c += 1) {
      if (cells[r][c] === '1') {
        parts.push(`M${c + 2},${r + 2}h1v1h-1z`);
      }
    }
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 25 25" shape-rendering="crispEdges"><rect width="25" height="25" fill="#F5F7FA"/><path fill="#14171E" d="${parts.join('')}"/></svg>`;
}

export function buildMockPreviewState(
  base: DesktopStateSnapshot,
  webDropActive: boolean,
  updatePreview?: string | null
): DesktopStateSnapshot {
  const now = Date.now();
  const currentVersion = base.appVersion || '2.2.0';
  const mockPlatform =
    updatePreview === 'linux' ? 'linux' : base.platform || 'windows';
  const mockUpdateState: UpdateStateSnapshot = (() => {
    if (updatePreview === 'available' || updatePreview === 'linux') {
      return {
        status: 'available',
        currentVersion,
        latestVersion: 'v2.2.0',
        releaseName: 'Vela v2.2.0',
        releaseUrl: 'https://github.com/vael01id/veladrop/releases/tag/v2.2.0',
        assetName:
          mockPlatform === 'linux'
            ? 'Vela-2.2.0-linux-x86_64.AppImage'
            : 'Vela-Setup-2.2.0.exe',
        assetUrl:
          mockPlatform === 'linux'
            ? 'https://github.com/vael01id/veladrop/releases/download/v2.2.0/Vela-2.2.0-linux-x86_64.AppImage'
            : 'https://github.com/vael01id/veladrop/releases/download/v2.2.0/Vela-Setup-2.2.0.exe',
        lastCheckedAt: now - 60_000,
      };
    }
    if (updatePreview === 'downloading') {
      return {
        status: 'downloading',
        currentVersion,
        latestVersion: 'v2.2.0',
        downloadPct: 42,
        lastCheckedAt: now - 60_000,
      };
    }
    if (updatePreview === 'verifying') {
      return {
        status: 'verifying',
        currentVersion,
        latestVersion: 'v2.2.0',
        downloadPct: 100,
        lastCheckedAt: now - 60_000,
      };
    }
    if (updatePreview === 'ready') {
      return {
        status: 'ready_to_install',
        currentVersion,
        latestVersion: 'v2.2.0',
        downloadPct: 100,
        lastCheckedAt: now - 60_000,
      };
    }
    return (
      base.updateState ?? {
        status: 'up_to_date',
        currentVersion,
        lastCheckedAt: now - 3_600_000,
      }
    );
  })();

  return {
    ...base,
    connectionState: 'connected',
    discoveryActive: true,
    selfDevice: {
      deviceId: 'mock-pc-self',
      name: 'MyBookHypeAMD',
      kind: 'pc',
      lanIp: '192.168.1.42',
      tailscaleIp: '100.91.173.67',
      httpPort: 3102,
      httpsPort: 3112,
      online: true,
      rttMs: 0,
      lastSeen: now,
      accentColor: '#CBD5E1',
    },
    devices: [
      {
        deviceId: 'mock-xiaomi',
        name: 'Xiaomi CPH2585',
        kind: 'phone',
        lanIp: '192.168.1.11',
        tailscaleIp: '100.105.204.104',
        httpPort: 3103,
        httpsPort: 3113,
        online: true,
        paired: true,
        rttMs: 4,
        lastSeen: now,
        accentColor: '#CBD5E1',
        route: 'lan',
        probeRttMs: 4,
      },
      {
        deviceId: 'mock-arch',
        name: 'Arch-Syid',
        kind: 'pc',
        lanIp: '192.168.1.58',
        tailscaleIp: '',
        httpPort: 3102,
        httpsPort: 3112,
        online: false,
        paired: true,
        rttMs: null,
        lastSeen: now - 3600_000,
        accentColor: '#8B95A5',
        route: 'offline',
        probeRttMs: null,
      },
      {
        deviceId: 'mock-vivo',
        name: 'Vivo V2322',
        kind: 'phone',
        lanIp: '192.168.1.74',
        tailscaleIp: '',
        httpPort: 3103,
        httpsPort: 3113,
        online: true,
        paired: false,
        rttMs: 9,
        lastSeen: now,
        accentColor: '#CBD5E1',
        route: 'lan',
        probeRttMs: 9,
      },
    ],
    pairedDeviceIds: ['mock-xiaomi', 'mock-arch'],
    activeTargetId: 'mock-xiaomi',
    pendingPairRequest: null,
    pendingGuestRequest: null,
    activeIncoming: null,
    activeIncomingBatch: null,
    activeOutgoing: null,
    activeOutgoingBatch: null,
    autoClipboardSync: true,
    autoOpenReceived: false,
    sortByCategory: true,
    bleProximityEnabled: true,
    startOnLogin: false,
    bleStatus: 'available',
    guestModeExpiresAt: null,
    webDrop: {
      active: webDropActive,
      url: 'http://192.168.1.42:3102/drop?pin=482910',
      tailscaleUrl: 'http://100.64.0.12:3102/drop',
      pin: '482910',
      qrSvg: buildMockPreviewQrSvg(),
      expiresAt: now + 14 * 60 * 1000 + 38 * 1000,
      sharedFiles: [
        {
          id: 'mock-f1',
          name: 'Vela_Brand_Deck.pdf',
          sizeBytes: 3_420_000,
          mime: 'application/pdf',
        },
      ],
    },
    history: [
      {
        id: 'mock-h1',
        direction: 'in',
        peerId: 'mock-xiaomi',
        peerName: 'Xiaomi CPH2585',
        kind: 'image',
        filename: 'IMG_20261209_0814.jpg',
        sizeBytes: 3_460_000,
        via: 'direct_lan',
        savedPath: 'C:\\Users\\User\\Downloads\\Vela\\Images\\IMG_20261209_0814.jpg',
        savedFolder: 'Images',
        ok: true,
        timestamp: now - 120_000,
      },
      {
        id: 'mock-h2',
        direction: 'in',
        peerId: 'mock-xiaomi',
        peerName: 'Xiaomi CPH2585',
        kind: 'clipboard',
        filename: 'Clipboard text',
        textPreview: 'https://github.com/vael01id/veladrop',
        sizeBytes: 36,
        via: 'direct_lan',
        ok: true,
        timestamp: now - 420_000,
      },
    ],
    dropDir: base.dropDir || 'C:\\Users\\User\\Downloads\\Vela',
    defaultDropDir: base.defaultDropDir || 'C:\\Users\\User\\Downloads\\Vela',
    appVersion: currentVersion,
    platform: mockPlatform,
    autoCheckUpdates: base.autoCheckUpdates ?? true,
    soundEnabled: base.soundEnabled ?? true,
    soundVolume: base.soundVolume ?? 40,
    clipboardSoundEnabled: base.clipboardSoundEnabled ?? false,
    updateState: mockUpdateState,
  };
}
