import {
  Clipboard,
  FolderOpen,
  History,
  Link2,
  MonitorSmartphone,
  MousePointer2,
  QrCode,
  RefreshCw,
  Target,
  Terminal,
  Unlink,
  Upload,
} from 'lucide-react';
import { type FormEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type {
  DesktopStateSnapshot,
  EnrichedDevice,
  TransferHistoryItem,
  UpdateStateSnapshot,
} from '../../shared/ipc';
import { buildMockPreviewState } from './popover/mockPreview';
import {
  APPEARANCE_STORAGE_KEY,
  type ActionMenuItem,
  type AppearancePref,
  type NavRow,
  type SettingsCategory,
  type TrayView,
  formatCountdown,
  normalizeFsPath,
  normalizeVersionString,
  readStoredAppearance,
  readUrlQueryParam,
  shouldShowUpdateBanner,
} from './popover/popoverUtils';
import { TrayActivityView } from './popover/TrayActivityView';
import { TrayConnectView } from './popover/TrayConnectView';
import { TrayMainView } from './popover/TrayMainView';
import { TraySettingsView } from './popover/TraySettingsView';
import { clampSoundVolume, releaseSfxAudio } from '../utils/sfxPlayer';

export function PopoverView({ state: rawState }: { state: DesktopStateSnapshot }) {
  const isMockPreview = useMemo(() => readUrlQueryParam('preview') === 'mock', []);
  const initialQueryView = useMemo(() => readUrlQueryParam('view'), []);
  const queryTheme = useMemo(() => readUrlQueryParam('theme'), []);
  const queryUpdatePreview = useMemo(() => readUrlQueryParam('update'), []);

  const state = useMemo(
    () =>
      isMockPreview
        ? buildMockPreviewState(rawState, initialQueryView === 'connect', queryUpdatePreview)
        : rawState,
    [initialQueryView, isMockPreview, queryUpdatePreview, rawState]
  );

  const [view, setView] = useState<TrayView>(() => {
    if (initialQueryView === 'settings') return 'settings';
    if (initialQueryView === 'connect') return 'connect';
    if (initialQueryView === 'activity') return 'activity';
    return 'main';
  });
  const [returnView, setReturnView] = useState<TrayView>('main');
  const [settingsCategory, setSettingsCategory] = useState<SettingsCategory>('general');
  const [switcherOpen, setSwitcherOpen] = useState(false);
  const [actionsOpen, setActionsOpen] = useState<boolean>(() => initialQueryView === 'actions');
  const [actionIdx, setActionIdx] = useState(0);
  const [actionTargetId, setActionTargetId] = useState<string | null>(null);

  const [appearance, setAppearance] = useState<AppearancePref>(() => {
    if (queryTheme === 'light' || queryTheme === 'dark') return queryTheme;
    return readStoredAppearance();
  });
  const [systemLight, setSystemLight] = useState<boolean>(() => {
    try {
      return window.matchMedia('(prefers-color-scheme: light)').matches;
    } catch {
      return false;
    }
  });

  const [searchQuery, setSearchQuery] = useState('');
  const [selectedIdx, setSelectedIdx] = useState(0);
  const [dropActive, setDropActive] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [copiedIp, setCopiedIp] = useState(false);
  const [copiedWebDrop, setCopiedWebDrop] = useState(false);
  const [manualIp, setManualIp] = useState('');
  const [manualBusy, setManualBusy] = useState(false);
  const [manualStatus, setManualStatus] = useState<string | null>(null);
  const [dropDirBusy, setDropDirBusy] = useState(false);
  const [dropDirError, setDropDirError] = useState<string | null>(null);
  const [mockDropDirOverride, setMockDropDirOverride] = useState<string | null>(null);
  const [updateCheckBusy, setUpdateCheckBusy] = useState(false);
  const [updateInstallBusy, setUpdateInstallBusy] = useState(false);
  const [dismissedUpdateLocal, setDismissedUpdateLocal] = useState<string | null>(null);
  const [mockAutoCheckOverride, setMockAutoCheckOverride] = useState<boolean | null>(null);
  const [mockUpdateOverride, setMockUpdateOverride] = useState<UpdateStateSnapshot | null>(null);
  const [mockSoundEnabledOverride, setMockSoundEnabledOverride] = useState<boolean | null>(null);
  const [mockSoundVolumeOverride, setMockSoundVolumeOverride] = useState<number | null>(null);
  const [mockClipboardSoundOverride, setMockClipboardSoundOverride] = useState<boolean | null>(null);
  const [nowMs, setNowMs] = useState(() => Date.now());

  const searchInputRef = useRef<HTMLInputElement | null>(null);
  const manualIpRef = useRef<HTMLInputElement | null>(null);
  const noticeTimerRef = useRef<number | null>(null);
  const rowRefs = useRef<Map<string, HTMLElement>>(new Map());
  const dragDepthRef = useRef(0);

  const resolvedTheme: 'dark' | 'light' = useMemo(() => {
    if (queryTheme === 'light' || queryTheme === 'dark') return queryTheme;
    if (appearance === 'light') return 'light';
    if (appearance === 'dark') return 'dark';
    return systemLight || !state.isDarkTheme ? 'light' : 'dark';
  }, [appearance, queryTheme, state.isDarkTheme, systemLight]);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', resolvedTheme);
  }, [resolvedTheme]);

  useEffect(() => {
    return () => {
      releaseSfxAudio();
    };
  }, []);

  useEffect(() => {
    const mq = window.matchMedia('(prefers-color-scheme: light)');
    const onChange = (ev: MediaQueryListEvent) => setSystemLight(ev.matches);
    setSystemLight(mq.matches);
    mq.addEventListener('change', onChange);
    return () => mq.removeEventListener('change', onChange);
  }, []);

  // Countdown ticker only while Guest Mode or Web Drop is active
  const needsCountdown = Boolean(state.guestModeExpiresAt || state.webDrop?.active);
  useEffect(() => {
    if (!needsCountdown) return;
    setNowMs(Date.now());
    const id = window.setInterval(() => setNowMs(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [needsCountdown]);

  useEffect(() => {
    return () => {
      if (noticeTimerRef.current) window.clearTimeout(noticeTimerRef.current);
    };
  }, []);

  const flashNotice = useCallback((msg: string) => {
    setNotice(msg);
    if (noticeTimerRef.current) window.clearTimeout(noticeTimerRef.current);
    noticeTimerRef.current = window.setTimeout(() => setNotice(null), 2400);
  }, []);

  const setAppearancePref = useCallback((next: AppearancePref) => {
    setAppearance(next);
    try {
      window.localStorage.setItem(APPEARANCE_STORAGE_KEY, next);
    } catch {
      // Ignore storage restriction
    }
  }, []);

  const pairedSet = useMemo(() => new Set(state.pairedDeviceIds), [state.pairedDeviceIds]);
  const queryNorm = searchQuery.trim().toLowerCase();

  const { pairedOnline, pairedOffline, nearbyDevices } = useMemo(() => {
    const pOnline: EnrichedDevice[] = [];
    const pOffline: EnrichedDevice[] = [];
    const nearby: EnrichedDevice[] = [];

    for (const dev of state.devices) {
      if (queryNorm && !dev.name.toLowerCase().includes(queryNorm)) continue;
      if (pairedSet.has(dev.deviceId)) {
        if (dev.online) pOnline.push(dev);
        else pOffline.push(dev);
      } else if (dev.online) {
        nearby.push(dev);
      }
    }

    pOnline.sort((a, b) => {
      if (a.deviceId === state.activeTargetId) return -1;
      if (b.deviceId === state.activeTargetId) return 1;
      return a.name.localeCompare(b.name);
    });
    pOffline.sort((a, b) => a.name.localeCompare(b.name));
    nearby.sort((a, b) => a.name.localeCompare(b.name));

    return { pairedOnline: pOnline, pairedOffline: pOffline, nearbyDevices: nearby };
  }, [pairedSet, queryNorm, state.activeTargetId, state.devices]);

  const portalTargetId = useMemo(() => {
    if (
      state.activeTargetId &&
      pairedOnline.some((d) => d.deviceId === state.activeTargetId)
    ) {
      return state.activeTargetId;
    }
    return pairedOnline[0]?.deviceId ?? null;
  }, [pairedOnline, state.activeTargetId]);

  const navRows: NavRow[] = useMemo(() => {
    const rows: NavRow[] = [
      { key: 'quick:files', kind: 'quick-files' },
      { key: 'quick:clipboard', kind: 'quick-clipboard' },
      { key: 'quick:downloads', kind: 'quick-downloads' },
    ];
    for (const dev of nearbyDevices) {
      rows.push({ key: `nearby:${dev.deviceId}`, kind: 'nearby', device: dev });
    }
    return rows;
  }, [nearbyDevices]);

  useEffect(() => {
    if (selectedIdx >= navRows.length) {
      setSelectedIdx(Math.max(0, navRows.length - 1));
    }
  }, [navRows.length, selectedIdx]);

  const activeNavRow = navRows[selectedIdx] ?? navRows[0] ?? null;

  // Primary send target: selected online paired device, else active portal target, else first online paired
  const effectiveTarget: EnrichedDevice | null = useMemo(() => {
    if (activeNavRow?.kind === 'paired-online' && activeNavRow.device) {
      return activeNavRow.device;
    }
    return (
      pairedOnline.find((d) => d.deviceId === portalTargetId) ||
      pairedOnline[0] ||
      state.devices.find((d) => pairedSet.has(d.deviceId) && d.online) ||
      null
    );
  }, [activeNavRow, pairedOnline, pairedSet, portalTargetId, state.devices]);

  // Context device for Actions [Ctrl+K] popover
  const contextDevice: EnrichedDevice | null = useMemo(() => {
    if (actionTargetId) {
      const explicit = state.devices.find((d) => d.deviceId === actionTargetId);
      if (explicit) return explicit;
    }
    if (activeNavRow?.device) return activeNavRow.device;
    return effectiveTarget || pairedOffline[0] || null;
  }, [actionTargetId, activeNavRow, effectiveTarget, pairedOffline, state.devices]);

  const openSubView = useCallback(
    (targetView: TrayView) => {
      setActionsOpen(false);
      setSwitcherOpen(false);
      setActionTargetId(null);
      setReturnView(view);
      setView(targetView);
    },
    [view]
  );

  const openSettingsCategory = useCallback((cat: SettingsCategory) => {
    setActionsOpen(false);
    setSwitcherOpen(false);
    setActionTargetId(null);
    setReturnView('main');
    setSettingsCategory(cat);
    setView('settings');
  }, []);

  const handleBack = useCallback(() => {
    setActionsOpen(false);
    setActionTargetId(null);
    if (view === 'connect' || view === 'activity') {
      setView(returnView === view ? 'main' : returnView);
      return;
    }
    if (view === 'settings') {
      setView('main');
      return;
    }
    window.vela.hidePopover();
  }, [returnView, view]);

  const handleSendFiles = useCallback(
    async (target: EnrichedDevice | null) => {
      if (!target) {
        flashNotice('No online paired device');
        return;
      }
      const res = await window.vela.pickAndSendFiles(target.deviceId);
      if (res.ok) {
        flashNotice(`Sending to ${target.name}`);
      } else if (res.error && !/cancel/i.test(res.error)) {
        flashNotice(res.error);
      }
    },
    [flashNotice]
  );

  const handleSendFolder = useCallback(
    async (target: EnrichedDevice | null) => {
      if (!target) {
        flashNotice('No online paired device');
        return;
      }
      const res = await window.vela.pickAndSendFolder(target.deviceId);
      if (res.ok) {
        flashNotice(`Sending folder to ${target.name}`);
      } else if (res.error && !/cancel/i.test(res.error)) {
        flashNotice(res.error);
      }
    },
    [flashNotice]
  );

  const handleSendClipboard = useCallback(
    async (target: EnrichedDevice | null) => {
      if (!target) {
        flashNotice('No online paired device');
        return;
      }
      const res = await window.vela.sendClipboard(target.deviceId);
      flashNotice(res.ok ? `Clipboard sent to ${target.name}` : res.error || 'Clipboard empty');
    },
    [flashNotice]
  );

  const handlePairNearby = useCallback(
    async (dev: EnrichedDevice) => {
      const res = await window.vela.requestPair(dev.deviceId);
      if (res.ok) {
        flashNotice(res.code ? `Code ${res.code} sent to ${dev.name}` : `Pair request sent to ${dev.name}`);
      } else {
        flashNotice(res.error || 'Pair request failed');
      }
    },
    [flashNotice]
  );

  const handleGuestSend = useCallback(
    async (dev: EnrichedDevice) => {
      const res = await window.vela.pickAndSendGuestFile(dev.deviceId);
      if (res.ok) {
        flashNotice(`Guest file sent to ${dev.name}`);
      } else if (res.error && !/cancel/i.test(res.error)) {
        flashNotice(res.error);
      }
    },
    [flashNotice]
  );

  const handleRequestContinuityCapture = useCallback(
    async (dev: EnrichedDevice | null, mode: 'photo' | 'document' | 'sketch') => {
      if (!dev) {
        flashNotice('Pair with an online phone first');
        return;
      }
      const res = await window.vela.requestContinuityCapture(dev.deviceId, mode);
      if (res.ok) {
        const label =
          mode === 'document'
            ? 'Document scan requested'
            : mode === 'sketch'
              ? 'Sketch pad requested'
              : 'Camera snap requested';
        flashNotice(`${label} on ${dev.name}`);
      } else {
        flashNotice(res.error || 'Continuity request failed');
      }
    },
    [flashNotice]
  );

  const handleToggleWebcam = useCallback(
    async (dev: EnrichedDevice | null) => {
      if (state.webcam?.active) {
        const res = await window.vela.webcamStop();
        flashNotice(res.ok ? 'Virtual webcam stopped' : res.error || 'Stop webcam failed');
        return;
      }
      if (!dev) {
        flashNotice('Pair with an online phone first');
        return;
      }
      if (!state.webcam?.driverRegistered) {
        flashNotice('Register Virtual Camera once (Admin) to start');
        const reg = await window.vela.webcamRegisterDriver();
        if (!reg.ok) {
          flashNotice(reg.error || 'Virtual camera registration failed');
          return;
        }
      }
      const res = await window.vela.webcamStart(dev.deviceId, {
        facing: 'back',
        width: 1280,
        height: 720,
        fps: 30,
      });
      if (res.ok) {
        flashNotice(`Starting Live Webcam from ${dev.name}`);
      } else {
        flashNotice(res.error || 'Live Webcam failed to start');
      }
    },
    [flashNotice, state.webcam?.active, state.webcam?.driverRegistered]
  );

  const handleWebcamSwitchCamera = useCallback(async () => {
    await window.vela.webcamSwitchCamera();
  }, []);

  const handleWebcamRotate = useCallback(async () => {
    await window.vela.webcamRotate();
  }, []);

  const handleWebcamMirror = useCallback(async () => {
    await window.vela.webcamToggleMirror();
  }, []);

  const handleWebcamStop = useCallback(async () => {
    await window.vela.webcamStop();
    flashNotice('Virtual webcam stopped');
  }, [flashNotice]);

  const handleToggleMirrorPhone = useCallback(
    async (dev: EnrichedDevice | null) => {
      if (state.phoneMirror?.active) {
        await window.vela.mirrorStop();
        flashNotice('Phone mirroring stopped');
        return;
      }
      if (!state.wirelessAdb?.enabled) {
        openSettingsCategory('advanced');
        flashNotice('Enable Wireless ADB in Settings -> Advanced');
        return;
      }
      try {
        await window.vela.mirrorStart({
          deviceName: dev?.name,
          maxSize: 1280,
          bitrateMbps: 8,
          fps: 60,
          codec: 'h264',
        });
        flashNotice(`Mirroring ${dev?.name || 'phone'} (GPU)`);
      } catch (err) {
        const msg =
          typeof err === 'string' && err.trim()
            ? err
            : err instanceof Error && err.message
              ? err.message
              : 'Mirror failed to start';
        flashNotice(msg);
      }
    },
    [flashNotice, state.phoneMirror?.active, state.wirelessAdb?.enabled]
  );

  const handleMirrorToggleScreenOff = useCallback(async () => {
    try {
      const next = !state.phoneMirror?.screenOff;
      await window.vela.mirrorSetScreenOff(next);
      flashNotice(next ? 'Phone screen turned off' : 'Phone screen restored');
    } catch (err) {
      const msg =
        typeof err === 'string' && err.trim()
          ? err
          : err instanceof Error && err.message
            ? err.message
            : 'Screen power toggle failed';
      flashNotice(msg);
    }
  }, [flashNotice, state.phoneMirror?.screenOff]);

  const handleMirrorStop = useCallback(async () => {
    await window.vela.mirrorStop();
    flashNotice('Phone mirroring stopped');
  }, [flashNotice]);

  const handleRemoteDesktopTogglePrivacy = useCallback(async () => {
    const next = !state.remoteDesktop?.privacyOn;
    await window.vela.remoteDesktopSetPrivacy(next);
    flashNotice(next ? 'PC monitor privacy enabled' : 'PC monitor restored');
  }, [flashNotice, state.remoteDesktop?.privacyOn]);

  const handleRemoteDesktopStop = useCallback(async () => {
    await window.vela.remoteDesktopStop();
    flashNotice('Remote Desktop disconnected');
  }, [flashNotice]);

  const handleToggleUniversalControlQuick = useCallback(async () => {
    const uc = state.universalControl;
    if (uc?.active) {
      await window.vela.universalControlRelease();
      flashNotice('Cursor returned to PC');
      return;
    }
    if (!uc?.enabled) {
      openSettingsCategory('continuity');
      flashNotice('Enable Edge Control in Settings -> Continuity');
      return;
    }
    if (uc.status === 'armed') {
      try {
        await window.vela.universalControlEngage();
        window.vela.hidePopover();
      } catch (err) {
        flashNotice(err instanceof Error ? err.message : 'Universal Control unavailable');
      }
    } else {
      openSettingsCategory('advanced');
      flashNotice(uc.statusDetail || 'Connect Wireless ADB first');
    }
  }, [flashNotice, openSettingsCategory, state.universalControl]);

  const handlePairByIp = useCallback(
    async (e?: FormEvent) => {
      e?.preventDefault();
      const addr = manualIp.trim();
      if (!addr || manualBusy) return;
      setManualBusy(true);
      setManualStatus(null);
      try {
        const res = await window.vela.pairByIp(addr);
        if (res.ok) {
          if (res.alreadyPaired) {
            setManualStatus(res.message || `${res.peerName || addr} already paired`);
          } else {
            setManualStatus(
              res.code
                ? `Code ${res.code} sent to ${res.peerName || addr}`
                : `Pair request sent to ${res.peerName || addr}`
            );
          }
          setManualIp('');
        } else {
          setManualStatus(res.error || 'Could not reach Vela device');
        }
      } finally {
        setManualBusy(false);
      }
    },
    [manualBusy, manualIp]
  );

  const handleCopyLocalIp = useCallback(async () => {
    const ip = state.selfDevice.tailscaleIp || state.selfDevice.lanIp;
    if (!ip) return;
    const ok = await window.vela.copyItem({ kind: 'clipboard', text: ip });
    if (!ok) {
      try {
        await navigator.clipboard.writeText(ip);
      } catch {
        // Ignore clipboard denial
      }
    }
    setCopiedIp(true);
    window.setTimeout(() => setCopiedIp(false), 1800);
  }, [state.selfDevice.lanIp, state.selfDevice.tailscaleIp]);

  const handleCopyWebDropUrl = useCallback(async (url: string) => {
    const ok = await window.vela.copyItem({ kind: 'clipboard', text: url });
    if (!ok) {
      try {
        await navigator.clipboard.writeText(url);
      } catch {
        // ignore
      }
    }
    setCopiedWebDrop(true);
    window.setTimeout(() => setCopiedWebDrop(false), 1800);
  }, []);

  const handleCopyHistory = useCallback(async (item: TransferHistoryItem) => {
    const ok = await window.vela.copyItem({
      kind: item.kind,
      savedPath: item.savedPath,
      text: item.textPreview,
    });
    if (ok) {
      setCopiedId(item.id);
      window.setTimeout(() => {
        setCopiedId((cur) => (cur === item.id ? null : cur));
      }, 1900);
    }
  }, []);

  const handleDropAnywhere = useCallback(
    async (e: React.DragEvent) => {
      e.preventDefault();
      e.stopPropagation();
      dragDepthRef.current = 0;
      setDropActive(false);

      const target = effectiveTarget;
      if (!target) {
        flashNotice('No online paired device');
        return;
      }

      const files = Array.from(e.dataTransfer.files || []);
      const paths = window.vela.getFilePaths(files);
      if (paths.length > 0) {
        const res = await window.vela.sendFiles(target.deviceId, paths);
        flashNotice(
          res.ok
            ? `Sending ${paths.length} ${paths.length === 1 ? 'item' : 'items'} to ${target.name}`
            : res.error || 'Transfer failed'
        );
        return;
      }

      const text = e.dataTransfer.getData('text/plain')?.trim();
      if (text) {
        const res = await window.vela.sendClipboard(target.deviceId, text);
        flashNotice(res.ok ? `Clipboard sent to ${target.name}` : res.error || 'Failed');
      }
    },
    [effectiveTarget, flashNotice]
  );

  const executeNavRow = useCallback(
    (row: NavRow | null) => {
      if (!row) return;
      if (row.kind === 'paired-online' && row.device) {
        void handleSendFiles(row.device);
        return;
      }
      if (row.kind === 'nearby' && row.device) {
        void handlePairNearby(row.device);
        return;
      }
      if (row.kind === 'quick-files') {
        void handleSendFiles(effectiveTarget);
        return;
      }
      if (row.kind === 'quick-clipboard') {
        void handleSendClipboard(effectiveTarget);
        return;
      }
      if (row.kind === 'quick-downloads') {
        void window.vela.openDropFolder();
      }
    },
    [effectiveTarget, handlePairNearby, handleSendClipboard, handleSendFiles]
  );

  const actionMenuItems: ActionMenuItem[] = useMemo(() => {
    const items: ActionMenuItem[] = [];
    const dev = contextDevice;
    const isPaired = Boolean(dev && pairedSet.has(dev.deviceId));
    const isOnline = Boolean(dev && dev.online);

    if (dev && isPaired && isOnline) {
      if (dev.deviceId !== portalTargetId) {
        items.push({
          id: 'set-portal',
          label: 'Set as Portal Target',
          icon: <Target size={14} />,
          onSelect: () => {
            void window.vela.setActiveTarget(dev.deviceId);
            flashNotice(`${dev.name} set as Portal target`);
          },
        });
      }
      items.push({
        id: 'send-folder',
        label: 'Send Folder...',
        icon: <FolderOpen size={14} />,
        onSelect: () => void handleSendFolder(dev),
      });
      items.push({
        id: 'send-clipboard',
        label: 'Send Clipboard',
        icon: <Clipboard size={14} />,
        onSelect: () => void handleSendClipboard(dev),
      });
    } else if (dev && !isPaired && isOnline) {
      items.push({
        id: 'pair-device',
        label: `Pair with ${dev.name}`,
        icon: <Link2 size={14} />,
        onSelect: () => void handlePairNearby(dev),
      });
      if (dev.guestMode) {
        items.push({
          id: 'guest-send',
          label: 'Send File (Guest)',
          icon: <Upload size={14} />,
          onSelect: () => void handleGuestSend(dev),
        });
      }
    }

    items.push({
      id: 'web-drop',
      label: 'Web Drop / QR',
      icon: <QrCode size={14} />,
      dividerBefore: items.length > 0,
      onSelect: () => openSubView('connect'),
    });
    items.push({
      id: 'connect-manual',
      label: 'Connect Manually',
      icon: <Link2 size={14} />,
      onSelect: () => {
        openSubView('connect');
        window.setTimeout(() => manualIpRef.current?.focus(), 40);
      },
    });
    items.push({
      id: 'recent-activity',
      label: 'Recent Activity',
      icon: <History size={14} />,
      badge: state.history.length > 0 ? String(state.history.length) : undefined,
      onSelect: () => openSubView('activity'),
    });
    items.push({
      id: 'refresh-devices',
      label: 'Refresh Devices',
      icon: <RefreshCw size={14} />,
      onSelect: () => {
        window.vela.refreshDiscovery();
        flashNotice('Scanning local network...');
      },
    });

    if (state.wirelessAdb?.enabled) {
      const adbConn = state.wirelessAdb.connectedDevices?.[0];
      items.push({
        id: 'wireless-adb-connect',
        label: adbConn ? `Wireless ADB (${adbConn})` : 'Connect Wireless ADB',
        icon: <Terminal size={14} />,
        badge: adbConn ? 'ON' : undefined,
        onSelect: () => {
          void window.vela.wirelessAdbConnect().then((res) => {
            flashNotice(res.ok ? 'Wireless ADB connected' : res.error || 'Scanning Wireless ADB...');
          });
        },
      });
      items.push({
        id: 'mirror-phone',
        label: state.phoneMirror?.active ? 'Stop Phone Mirror' : 'Mirror Phone Screen',
        icon: <MonitorSmartphone size={14} />,
        badge: state.phoneMirror?.active ? 'LIVE' : undefined,
        onSelect: () => {
          void handleToggleMirrorPhone(
            pairedOnline.find((d) => d.kind === 'phone') ?? null
          );
        },
      });
      items.push({
        id: 'universal-control-toggle',
        label: state.universalControl?.active
          ? 'Release Phone Cursor'
          : state.universalControl?.enabled
            ? 'Control Phone Now'
            : 'Setup Universal Control',
        icon: <MousePointer2 size={14} />,
        badge: state.universalControl?.enabled ? 'ON' : undefined,
        onSelect: () => {
          void handleToggleUniversalControlQuick();
        },
      });
    }

    if (dev && isPaired) {
      items.push({
        id: 'unpair-device',
        label: `Unpair ${dev.name}`,
        icon: <Unlink size={14} />,
        dividerBefore: true,
        onSelect: () => {
          void window.vela.unpairDevice(dev.deviceId);
          flashNotice(`Unpaired ${dev.name}`);
        },
      });
    }

    return items;
  }, [
    contextDevice,
    flashNotice,
    handleGuestSend,
    handlePairNearby,
    handleSendClipboard,
    handleSendFolder,
    handleToggleMirrorPhone,
    handleToggleUniversalControlQuick,
    openSubView,
    pairedOnline,
    pairedSet,
    portalTargetId,
    state.history.length,
    state.phoneMirror?.active,
    state.universalControl?.active,
    state.universalControl?.enabled,
    state.wirelessAdb?.connectedDevices,
    state.wirelessAdb?.enabled,
  ]);

  useEffect(() => {
    if (actionIdx >= actionMenuItems.length) {
      setActionIdx(Math.max(0, actionMenuItems.length - 1));
    }
  }, [actionIdx, actionMenuItems.length]);

  // Global keyboard shortcuts & Raycast navigation
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.ctrlKey || e.metaKey;
      const key = e.key.toLowerCase();

      if (e.key === 'Escape') {
        e.preventDefault();
        if (actionsOpen) {
          setActionsOpen(false);
          setActionTargetId(null);
          return;
        }
        if (switcherOpen) {
          setSwitcherOpen(false);
          return;
        }
        if (view !== 'main') {
          handleBack();
          return;
        }
        if (searchQuery) {
          setSearchQuery('');
          return;
        }
        window.vela.hidePopover();
        return;
      }

      if (mod && key === 'k' && view === 'main') {
        e.preventDefault();
        setActionsOpen((prev) => {
          const next = !prev;
          if (next) setActionIdx(0);
          else setActionTargetId(null);
          return next;
        });
        return;
      }

      if (mod && key === ',') {
        e.preventDefault();
        openSettingsCategory('general');
        return;
      }

      if (mod && e.shiftKey && key === 'v' && view === 'main') {
        e.preventDefault();
        setActionsOpen(false);
        void handleSendClipboard(effectiveTarget);
        return;
      }

      if (mod && key === 'd' && view === 'main') {
        e.preventDefault();
        setActionsOpen(false);
        void window.vela.openDropFolder();
        return;
      }

      if (actionsOpen) {
        if (e.key === 'ArrowDown') {
          e.preventDefault();
          setActionIdx((i) => (actionMenuItems.length ? (i + 1) % actionMenuItems.length : 0));
        } else if (e.key === 'ArrowUp') {
          e.preventDefault();
          setActionIdx((i) =>
            actionMenuItems.length ? (i - 1 + actionMenuItems.length) % actionMenuItems.length : 0
          );
        } else if (e.key === 'Enter') {
          e.preventDefault();
          const chosen = actionMenuItems[actionIdx];
          setActionsOpen(false);
          setActionTargetId(null);
          chosen?.onSelect();
        }
        return;
      }

      if (view === 'main') {
        if (e.key === 'ArrowDown') {
          e.preventDefault();
          setSelectedIdx((i) => {
            const next = navRows.length ? (i + 1) % navRows.length : 0;
            const row = navRows[next];
            if (row) rowRefs.current.get(row.key)?.scrollIntoView({ block: 'nearest' });
            return next;
          });
        } else if (e.key === 'ArrowUp') {
          e.preventDefault();
          setSelectedIdx((i) => {
            const next = navRows.length ? (i - 1 + navRows.length) % navRows.length : 0;
            const row = navRows[next];
            if (row) rowRefs.current.get(row.key)?.scrollIntoView({ block: 'nearest' });
            return next;
          });
        } else if (e.key === 'Enter') {
          e.preventDefault();
          executeNavRow(activeNavRow);
        }
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [
    actionIdx,
    actionMenuItems,
    actionsOpen,
    activeNavRow,
    effectiveTarget,
    executeNavRow,
    handleBack,
    handleSendClipboard,
    navRows,
    openSettingsCategory,
    searchQuery,
    switcherOpen,
    view,
  ]);

  const guestCountdown = formatCountdown(state.guestModeExpiresAt, nowMs);
  const guestActive = Boolean(guestCountdown);
  const webDropCountdown = formatCountdown(state.webDrop?.expiresAt ?? null, nowMs);

  const incomingPair =
    state.pendingPairRequest?.direction === 'incoming' ? state.pendingPairRequest : null;
  const incomingGuest = !incomingPair ? state.pendingGuestRequest : null;

  const activeTransferBanner = useMemo(() => {
    if (state.activeOutgoingBatch && state.activeOutgoingBatch.status === 'sending') {
      const b = state.activeOutgoingBatch;
      return {
        label: `Sending ${b.currentIndex + 1}/${b.totalFiles} · ${b.currentFilename}`,
        pct: b.pct,
        onCancel: () => void window.vela.cancelOutgoingBatch(b.batchId),
      };
    }
    if (state.activeOutgoing && state.activeOutgoing.status === 'sending') {
      const o = state.activeOutgoing;
      return {
        label: `Sending ${o.filename}`,
        pct: o.pct,
        onCancel: () => void window.vela.cancelOutgoingSingle(o.transferId),
      };
    }
    if (state.activeIncomingBatch && state.activeIncomingBatch.status === 'receiving') {
      const b = state.activeIncomingBatch;
      return {
        label: `Receiving ${b.completedCount}/${b.totalFiles} from ${b.fromName}`,
        pct: b.pct,
        onCancel: () => void window.vela.cancelIncomingBatch(b.batchId),
      };
    }
    if (state.activeIncoming && state.activeIncoming.status === 'receiving') {
      const i = state.activeIncoming;
      return {
        label: `Receiving ${i.filename}`,
        pct: i.pct,
        onCancel: () => void window.vela.cancelIncomingSingle(i.transferId),
      };
    }
    return null;
  }, [
    state.activeIncoming,
    state.activeIncomingBatch,
    state.activeOutgoing,
    state.activeOutgoingBatch,
  ]);

  const primaryIpLabel = state.selfDevice.tailscaleIp ? 'Tailscale' : 'LAN IP';
  const primaryIpValue = state.selfDevice.tailscaleIp || state.selfDevice.lanIp || 'Unavailable';

  const effectiveDropDir = (isMockPreview && mockDropDirOverride) || state.dropDir || '';
  const isCustomDropDir = Boolean(
    state.defaultDropDir &&
      effectiveDropDir &&
      normalizeFsPath(effectiveDropDir) !== normalizeFsPath(state.defaultDropDir)
  );
  const effectiveAutoCheckUpdates =
    isMockPreview && mockAutoCheckOverride !== null
      ? mockAutoCheckOverride
      : (state.autoCheckUpdates ?? true);
  const effectiveSoundEnabled =
    isMockPreview && mockSoundEnabledOverride !== null
      ? mockSoundEnabledOverride
      : (state.soundEnabled ?? true);
  const effectiveSoundVolume =
    isMockPreview && mockSoundVolumeOverride !== null
      ? mockSoundVolumeOverride
      : clampSoundVolume(state.soundVolume ?? 40);
  const effectiveClipboardSoundEnabled =
    isMockPreview && mockClipboardSoundOverride !== null
      ? mockClipboardSoundOverride
      : (state.clipboardSoundEnabled ?? false);
  const effectiveUpdateState =
    isMockPreview && mockUpdateOverride ? mockUpdateOverride : state.updateState;
  const showUpdateBanner = useMemo(
    () => shouldShowUpdateBanner(effectiveUpdateState, dismissedUpdateLocal),
    [dismissedUpdateLocal, effectiveUpdateState]
  );

  const handleToggleAutoCheckUpdates = useCallback(async () => {
    const next = !effectiveAutoCheckUpdates;
    if (isMockPreview) setMockAutoCheckOverride(next);
    try {
      await window.vela.setAutoCheckUpdates(next);
    } catch {
      if (isMockPreview) setMockAutoCheckOverride(!next);
    }
  }, [effectiveAutoCheckUpdates, isMockPreview]);

  const handleToggleSoundEnabled = useCallback(async () => {
    const next = !effectiveSoundEnabled;
    if (isMockPreview) setMockSoundEnabledOverride(next);
    try {
      await window.vela.setSoundEnabled(next);
    } catch {
      if (isMockPreview) setMockSoundEnabledOverride(!next);
    }
  }, [effectiveSoundEnabled, isMockPreview]);

  const handleChangeSoundVolume = useCallback(
    async (volume: number) => {
      const clamped = clampSoundVolume(volume);
      if (isMockPreview) setMockSoundVolumeOverride(clamped);
      try {
        await window.vela.setSoundVolume(clamped);
      } catch {
        // Ignore transient IPC error while dragging slider
      }
    },
    [isMockPreview]
  );

  const handleToggleClipboardSoundEnabled = useCallback(async () => {
    const next = !effectiveClipboardSoundEnabled;
    if (isMockPreview) setMockClipboardSoundOverride(next);
    try {
      await window.vela.setClipboardSoundEnabled(next);
    } catch {
      if (isMockPreview) setMockClipboardSoundOverride(!next);
    }
  }, [effectiveClipboardSoundEnabled, isMockPreview]);

  const handleCheckForUpdates = useCallback(async () => {
    if (updateCheckBusy) return;
    setUpdateCheckBusy(true);
    try {
      const nextSnap = await window.vela.checkForUpdates(true);
      if (isMockPreview && nextSnap) {
        setMockUpdateOverride(nextSnap);
      }
      if (nextSnap?.status === 'available' && nextSnap.latestVersion) {
        setDismissedUpdateLocal(null);
      }
    } catch (err) {
      flashNotice(err instanceof Error ? err.message : 'Update check failed');
    } finally {
      setUpdateCheckBusy(false);
    }
  }, [flashNotice, isMockPreview, updateCheckBusy]);

  const handleInstallUpdate = useCallback(async () => {
    if (updateInstallBusy) return;
    setUpdateInstallBusy(true);
    try {
      const res = await window.vela.installUpdate();
      if (!res.ok) {
        const isLinux = (state.platform || '').toLowerCase() === 'linux';
        const fallbackUrl = effectiveUpdateState?.assetUrl || effectiveUpdateState?.releaseUrl;
        if (isLinux && fallbackUrl) {
          await window.vela.openExternalUrl(fallbackUrl);
        } else if (res.error) {
          flashNotice(res.error);
        }
      }
    } catch (err) {
      flashNotice(err instanceof Error ? err.message : 'Could not start update');
    } finally {
      setUpdateInstallBusy(false);
    }
  }, [
    effectiveUpdateState?.assetUrl,
    effectiveUpdateState?.releaseUrl,
    flashNotice,
    state.platform,
    updateInstallBusy,
  ]);

  const handleDismissUpdate = useCallback(async () => {
    const version = effectiveUpdateState?.latestVersion;
    if (!version) return;
    setDismissedUpdateLocal(version);
    try {
      await window.vela.dismissUpdate(version);
    } catch {
      // Ignore dismiss IPC race
    }
  }, [effectiveUpdateState?.latestVersion]);

  const handleOpenRelease = useCallback(() => {
    const url = effectiveUpdateState?.releaseUrl || effectiveUpdateState?.assetUrl;
    if (!url) return;
    void window.vela.openExternalUrl(url);
  }, [effectiveUpdateState?.assetUrl, effectiveUpdateState?.releaseUrl]);

  const handlePickDropDir = useCallback(async () => {
    if (dropDirBusy) return;
    setDropDirBusy(true);
    setDropDirError(null);
    try {
      const res = await window.vela.pickDropDir();
      if (res.cancelled) return;
      if (!res.ok) {
        setDropDirError(res.error || 'Selected folder is not writable');
        return;
      }
      if (isMockPreview && res.dropDir) {
        setMockDropDirOverride(res.dropDir);
      }
    } catch (err) {
      setDropDirError(err instanceof Error ? err.message : 'Could not change save folder');
    } finally {
      setDropDirBusy(false);
    }
  }, [dropDirBusy, isMockPreview]);

  const handleResetDropDir = useCallback(async () => {
    if (dropDirBusy) return;
    setDropDirBusy(true);
    setDropDirError(null);
    try {
      const res = await window.vela.resetDropDir();
      if (!res.ok) {
        setDropDirError(res.error || 'Could not reset save folder');
        return;
      }
      if (isMockPreview) {
        setMockDropDirOverride(res.dropDir || null);
      }
    } catch (err) {
      setDropDirError(err instanceof Error ? err.message : 'Could not reset save folder');
    } finally {
      setDropDirBusy(false);
    }
  }, [dropDirBusy, isMockPreview]);

  const registerRowRef = useCallback(
    (key: string) => (el: HTMLElement | null) => {
      if (el) rowRefs.current.set(key, el);
      else rowRefs.current.delete(key);
    },
    []
  );

  return (
    <div
      className={`tray-shell ${dropActive ? 'is-drop-active' : ''} ${isMockPreview ? 'is-preview-frame' : ''}`}
      data-theme={resolvedTheme}
      onDragEnter={(e) => {
        e.preventDefault();
        dragDepthRef.current += 1;
        setDropActive(true);
      }}
      onDragOver={(e) => {
        e.preventDefault();
        if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy';
        setDropActive(true);
      }}
      onDragLeave={() => {
        dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
        if (dragDepthRef.current === 0) setDropActive(false);
      }}
      onDrop={(e) => void handleDropAnywhere(e)}
    >
      {view === 'main' && (
        <TrayMainView
          state={state}
          searchInputRef={searchInputRef}
          searchQuery={searchQuery}
          onSearchChange={(q) => {
            setSearchQuery(q);
            setSelectedIdx(0);
          }}
          onClearSearch={() => setSearchQuery('')}
          switcherOpen={switcherOpen}
          onToggleSwitcher={() => setSwitcherOpen((v) => !v)}
          onCloseSwitcher={() => setSwitcherOpen(false)}
          onRefreshDiscovery={() => {
            window.vela.refreshDiscovery();
            flashNotice('Scanning local network...');
          }}
          openSubView={openSubView}
          onOpenSettings={() => openSettingsCategory('general')}
          onOpenSettingsCategory={openSettingsCategory}
          incomingPair={incomingPair}
          incomingGuest={incomingGuest}
          activeTransferBanner={activeTransferBanner}
          updateState={effectiveUpdateState}
          showUpdateBanner={showUpdateBanner}
          updateInstallBusy={updateInstallBusy}
          onInstallUpdate={() => void handleInstallUpdate()}
          onDismissUpdate={() => void handleDismissUpdate()}
          pairedOnline={pairedOnline}
          pairedOffline={pairedOffline}
          nearbyDevices={nearbyDevices}
          navRows={navRows}
          selectedIdx={selectedIdx}
          onSelectIdx={setSelectedIdx}
          portalTargetId={portalTargetId}
          effectiveTarget={effectiveTarget}
          registerRowRef={registerRowRef}
          onSendFiles={(dev) => void handleSendFiles(dev)}
          onSendClipboard={(dev) => void handleSendClipboard(dev)}
          onPairNearby={(dev) => void handlePairNearby(dev)}
          onGuestSend={(dev) => void handleGuestSend(dev)}
          onRequestContinuityCapture={(dev, mode) => void handleRequestContinuityCapture(dev, mode)}
          onToggleWebcam={(dev) => void handleToggleWebcam(dev)}
          onWebcamSwitchCamera={() => void handleWebcamSwitchCamera()}
          onWebcamRotate={() => void handleWebcamRotate()}
          onWebcamMirror={() => void handleWebcamMirror()}
          onWebcamStop={() => void handleWebcamStop()}
          onToggleMirrorPhone={(dev) => void handleToggleMirrorPhone(dev)}
          onMirrorToggleScreenOff={() => void handleMirrorToggleScreenOff()}
          onMirrorStop={() => void handleMirrorStop()}
          onToggleUniversalControlQuick={() => void handleToggleUniversalControlQuick()}
          onRemoteDesktopTogglePrivacy={() => void handleRemoteDesktopTogglePrivacy()}
          onRemoteDesktopStop={() => void handleRemoteDesktopStop()}
          onOpenContextMenu={(deviceId, idx) => {
            if (idx >= 0) setSelectedIdx(idx);
            setSwitcherOpen(false);
            setActionTargetId(deviceId);
            setActionIdx(0);
            setActionsOpen(true);
          }}
          notice={notice}
          actionsOpen={actionsOpen}
          actionIdx={actionIdx}
          setActionIdx={setActionIdx}
          onCloseActions={() => {
            setActionsOpen(false);
            setActionTargetId(null);
          }}
          onToggleActions={() => {
            setSwitcherOpen(false);
            setActionsOpen((prev) => {
              const next = !prev;
              if (next) setActionIdx(0);
              else setActionTargetId(null);
              return next;
            });
          }}
          actionMenuItems={actionMenuItems}
          guestActive={guestActive}
          guestCountdown={guestCountdown}
          activeNavRow={activeNavRow}
          executeNavRow={executeNavRow}
        />
      )}

      {view === 'settings' && (
        <TraySettingsView
          state={state}
          category={settingsCategory}
          onSelectCategory={setSettingsCategory}
          handleBack={handleBack}
          effectiveDropDir={effectiveDropDir}
          isCustomDropDir={isCustomDropDir}
          dropDirBusy={dropDirBusy}
          dropDirError={dropDirError}
          onPickDropDir={() => void handlePickDropDir()}
          onResetDropDir={() => void handleResetDropDir()}
          appearance={appearance}
          onSetAppearance={setAppearancePref}
          primaryIpLabel={primaryIpLabel}
          primaryIpValue={primaryIpValue}
          copiedIp={copiedIp}
          onCopyLocalIp={() => void handleCopyLocalIp()}
          onOpenConnect={() => openSubView('connect')}
          autoCheckUpdates={effectiveAutoCheckUpdates}
          updateState={effectiveUpdateState}
          updateCheckBusy={updateCheckBusy}
          updateInstallBusy={updateInstallBusy}
          onToggleAutoCheckUpdates={() => void handleToggleAutoCheckUpdates()}
          onCheckForUpdates={() => void handleCheckForUpdates()}
          onInstallUpdate={() => void handleInstallUpdate()}
          onOpenRelease={handleOpenRelease}
          soundEnabled={effectiveSoundEnabled}
          soundVolume={effectiveSoundVolume}
          clipboardSoundEnabled={effectiveClipboardSoundEnabled}
          onToggleSoundEnabled={() => void handleToggleSoundEnabled()}
          onChangeSoundVolume={(v) => void handleChangeSoundVolume(v)}
          onToggleClipboardSoundEnabled={() => void handleToggleClipboardSoundEnabled()}
          manualIp={manualIp}
          onManualIpChange={setManualIp}
          manualBusy={manualBusy}
          manualStatus={manualStatus}
          onPairByIp={(e) => void handlePairByIp(e)}
          onRemoteDesktopTogglePrivacy={() => void handleRemoteDesktopTogglePrivacy()}
          onRemoteDesktopStop={() => void handleRemoteDesktopStop()}
        />
      )}

      {view === 'connect' && (
        <TrayConnectView
          state={state}
          handleBack={handleBack}
          webDropCountdown={webDropCountdown}
          copiedWebDrop={copiedWebDrop}
          onCopyWebDropUrl={(url) => void handleCopyWebDropUrl(url)}
          manualIpRef={manualIpRef}
          manualIp={manualIp}
          onManualIpChange={setManualIp}
          manualBusy={manualBusy}
          manualStatus={manualStatus}
          onPairByIp={(e) => void handlePairByIp(e)}
        />
      )}

      {view === 'activity' && (
        <TrayActivityView
          history={state.history}
          copiedId={copiedId}
          versionLabel={
            normalizeVersionString(state.appVersion || effectiveUpdateState?.currentVersion) || '3.0.0'
          }
          handleBack={handleBack}
          onCopyHistory={(item) => void handleCopyHistory(item)}
        />
      )}
    </div>
  );
}
