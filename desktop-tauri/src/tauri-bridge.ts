import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import { getCurrentWebview } from '@tauri-apps/api/webview';
import type {
  DesktopStateSnapshot,
  InteractiveRect,
  MirrorInputEvent,
  NativeDragPreview,
  PhoneMirrorSnapshot,
  PhoneMirrorStartOptions,
  RemoteDesktopSnapshot,
  UniversalControlSnapshot,
  UpdateStateSnapshot,
  VelaApi,
  WebcamSnapshot,
  WirelessAdbQrSession,
  WirelessAdbSnapshot,
} from './shared/ipc';

const NATIVE_DROP_TTL_MS = 3000;

let pendingNativeDropPaths: string[] = [];
let pendingNativeDropTs = 0;
let lastKnownOverlayMode: DesktopStateSnapshot['overlayMode'] = 'idle';

function isTauriRuntime(): boolean {
  return typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;
}

async function getCachedDragPaths(): Promise<string[]> {
  if (!isTauriRuntime()) return [];
  try {
    const res = await invoke<string[]>('vela_get_cached_drag_paths');
    return Array.isArray(res) ? res.filter((p): p is string => typeof p === 'string' && p.length > 0) : [];
  } catch {
    return [];
  }
}

function fireAndForget(cmd: string, args?: Record<string, unknown>): void {
  if (!isTauriRuntime()) return;
  void invoke(cmd, args).catch(() => {
    // Ignore teardown / race errors on fire-and-forget UI signals
  });
}

function basenameFromPath(fullPath: string): string {
  const clean = fullPath.replace(/[\\/]+$/, '');
  const parts = clean.split(/[\\/]/);
  return parts[parts.length - 1] || 'file';
}

function buildSyntheticFileStubs(paths: string[]): File[] {
  return paths.map((p) => {
    const file = new File([], basenameFromPath(p), { type: '' });
    try {
      Object.defineProperty(file, 'path', { value: p, configurable: true });
    } catch {
      // Non-fatal if engine freezes File
    }
    return file;
  });
}

function dispatchSyntheticDragEvent(
  target: EventTarget,
  type: 'dragenter' | 'dragover' | 'dragleave' | 'drop',
  clientX: number,
  clientY: number,
  files: File[]
): void {
  const ev = new DragEvent(type, {
    bubbles: true,
    cancelable: true,
    clientX,
    clientY,
  });
  const dtShim = {
    types: ['Files'],
    files,
    items: files.map((f) => ({ kind: 'file', type: f.type, getAsFile: () => f })),
    dropEffect: 'copy' as DataTransfer['dropEffect'],
    effectAllowed: 'all' as DataTransfer['effectAllowed'],
    getData: () => '',
    setData: () => {},
    clearData: () => {},
  };
  try {
    Object.defineProperty(ev, 'dataTransfer', {
      value: dtShim,
      configurable: true,
    });
  } catch {
    // Fallback if browser denies overriding dataTransfer
  }
  target.dispatchEvent(ev);
}

function resolveDragTarget(clientX: number, clientY: number, isDrop: boolean): EventTarget {
  const hit = document.elementFromPoint(clientX, clientY);
  if (hit) {
    if (isDrop) {
      // Ensure overlay drops always reach .celestial-drop-stage even if cursor hits an unclickable gap
      const stage = document.querySelector('.celestial-drop-stage');
      if (stage && !stage.contains(hit) && window.location.hash.includes('overlay')) {
        return stage;
      }
    }
    return hit;
  }
  return (
    document.querySelector('.celestial-drop-stage') ||
    document.querySelector('.pop-dropzone') ||
    document.body ||
    window
  );
}

function installNativeDragDropBridge(): void {
  if (!isTauriRuntime()) return;

  let lastHoverTarget: EventTarget | null = null;
  let activePaths: string[] = [];
  let cachedFetchInFlight: Promise<string[]> | null = null;
  const pendingDragSentinelStub: File[] = [new File([], 'vela-pending-drop', { type: '' })];

  const hydrateCachedPaths = (): Promise<string[]> => {
    if (!cachedFetchInFlight) {
      cachedFetchInFlight = getCachedDragPaths()
        .then((paths) => {
          if (paths.length > 0 && activePaths.length === 0) {
            activePaths = paths;
          }
          return paths;
        })
        .finally(() => {
          cachedFetchInFlight = null;
        });
    }
    return cachedFetchInFlight;
  };

  // Cold-spawned overlay may mount after native IDropTarget already caught DragEnter;
  // pre-hydrate cached paths immediately and listen to forwarded native Win32 DragOver coordinates
  // so PortalShaderCanvas pointerX/pull & device target chips track smoothly while the native
  // IDropTarget probe HWND remains above WebView2 for the full drag session.
  if (window.location.hash.includes('overlay')) {
    void hydrateCachedPaths();

    void listen<{ clientX: number; clientY: number }>('vela:portal-drag-over', (ev) => {
      const clientX = Math.round(ev.payload?.clientX ?? 0);
      const clientY = Math.round(ev.payload?.clientY ?? 0);
      if (activePaths.length === 0) {
        void hydrateCachedPaths();
      }
      const stubs =
        activePaths.length > 0 ? buildSyntheticFileStubs(activePaths) : pendingDragSentinelStub;
      const target = resolveDragTarget(clientX, clientY, false);
      if (target !== lastHoverTarget) {
        const prev = lastHoverTarget;
        lastHoverTarget = target;
        dispatchSyntheticDragEvent(target, 'dragenter', clientX, clientY, stubs);
        if (prev) {
          dispatchSyntheticDragEvent(prev, 'dragleave', clientX, clientY, stubs);
        }
      }
      dispatchSyntheticDragEvent(target, 'dragover', clientX, clientY, stubs);
    }).catch(() => {
      // Non-fatal if webview closes during mount
    });

    void listen<DesktopStateSnapshot>('vela:state', (ev) => {
      if (ev.payload?.overlayMode !== 'portal') {
        lastHoverTarget = null;
        activePaths = [];
      }
    }).catch(() => {});
  }

  try {
    void getCurrentWebview()
      .onDragDropEvent((event) => {
        const payload = event.payload;
        const dpr = Math.max(1, window.devicePixelRatio || 1);

        if (payload.type === 'enter') {
          const incoming = Array.isArray(payload.paths) ? payload.paths.filter(Boolean) : [];
          if (incoming.length > 0) {
            activePaths = incoming;
          } else {
            void hydrateCachedPaths();
          }
          const clientX = Math.round(payload.position.x / dpr);
          const clientY = Math.round(payload.position.y / dpr);
          const target = resolveDragTarget(clientX, clientY, false);
          const stubs = activePaths.length > 0 ? buildSyntheticFileStubs(activePaths) : pendingDragSentinelStub;
          lastHoverTarget = target;
          dispatchSyntheticDragEvent(target, 'dragenter', clientX, clientY, stubs);
          dispatchSyntheticDragEvent(target, 'dragover', clientX, clientY, stubs);
          return;
        }

        if (payload.type === 'over') {
          const clientX = Math.round(payload.position.x / dpr);
          const clientY = Math.round(payload.position.y / dpr);
          const target = resolveDragTarget(clientX, clientY, false);

          if (activePaths.length === 0) {
            void hydrateCachedPaths();
          }
          const hasPortalOrDragContext =
            activePaths.length > 0 ||
            lastKnownOverlayMode === 'portal' ||
            lastHoverTarget !== null ||
            window.location.hash.includes('overlay');

          // Never dispatch an empty DataTransfer during cold-spawn handoff; preserve draggingFiles
          const stubs =
            activePaths.length > 0
              ? buildSyntheticFileStubs(activePaths)
              : hasPortalOrDragContext
                ? pendingDragSentinelStub
                : [];
          if (stubs.length === 0) return;

          if (target !== lastHoverTarget) {
            const prev = lastHoverTarget;
            lastHoverTarget = target;
            // Dispatch enter BEFORE leave (standard DOM order) so window dragDepth never hits 0 mid-drag
            dispatchSyntheticDragEvent(target, 'dragenter', clientX, clientY, stubs);
            if (prev) {
              dispatchSyntheticDragEvent(prev, 'dragleave', clientX, clientY, stubs);
            }
          }
          dispatchSyntheticDragEvent(target, 'dragover', clientX, clientY, stubs);
          return;
        }

        if (payload.type === 'leave') {
          const prev = lastHoverTarget || document.body || window;
          lastHoverTarget = null;
          activePaths = [];
          dispatchSyntheticDragEvent(prev, 'dragleave', 0, 0, []);
          return;
        }

        if (payload.type === 'drop') {
          const rawDropPaths = Array.isArray(payload.paths) ? payload.paths.filter(Boolean) : [];
          const fallbackActive = [...activePaths];
          const clientX = Math.round(payload.position.x / dpr);
          const clientY = Math.round(payload.position.y / dpr);
          lastHoverTarget = null;
          activePaths = [];

          void (async () => {
            let droppedPaths = rawDropPaths.length > 0 ? rawDropPaths : fallbackActive;
            if (droppedPaths.length === 0) {
              droppedPaths = await getCachedDragPaths();
            }

            if (droppedPaths.length > 0) {
              pendingNativeDropPaths = [...droppedPaths];
              pendingNativeDropTs = Date.now();
            }

            const target = resolveDragTarget(clientX, clientY, true);
            const stubs = buildSyntheticFileStubs(droppedPaths);
            dispatchSyntheticDragEvent(target, 'drop', clientX, clientY, stubs);
          })();
        }
      })
      .catch(() => {
        // Non-fatal if webview closes during mount
      });
  } catch {
    // Non-fatal outside Tauri runtime
  }
}

const api: VelaApi = {
  getState: async () => {
    if (!isTauriRuntime()) {
      const qs =
        new URLSearchParams(window.location.search).get('preview') ||
        new URLSearchParams((window.location.hash.split('?')[1] || '')).get('preview');
      if (qs === 'mock') {
        return {
          connectionState: 'connected',
          signalingRoute: 'lan',
          serverRttMs: 4,
          discoveryActive: true,
          selfDevice: {
            deviceId: 'mock-self',
            name: 'MyBookHypeAMD',
            kind: 'pc',
            lanIp: '192.168.1.42',
            tailscaleIp: '100.91.173.67',
            httpPort: 3102,
            httpsPort: 3112,
            online: true,
            rttMs: 0,
            lastSeen: Date.now(),
            accentColor: '#93C5FD',
          },
          devices: [],
          pairedDeviceIds: [],
          activeTargetId: null,
          pendingPairRequest: null,
          pendingGuestRequest: null,
          webDrop: { active: false, url: '', pin: '', qrSvg: '', expiresAt: null, sharedFiles: [] },
          guestModeExpiresAt: null,
          activeIncoming: null,
          activeIncomingBatch: null,
          activeOutgoing: null,
          activeOutgoingBatch: null,
          passiveNotice: null,
          history: [],
          dropDir: 'C:\\Users\\User\\Downloads\\Vela',
          defaultDropDir: 'C:\\Users\\User\\Downloads\\Vela',
          autoClipboardSync: true,
          autoOpenReceived: false,
          sortByCategory: true,
          bleProximityEnabled: true,
          startOnLogin: false,
          bleStatus: 'available',
          proximityLockedDeviceId: null,
          overlayMode: 'idle',
          isDarkTheme: true,
          cursorOverCard: false,
          incomingClosing: false,
          incomingAutoDismissMs: 5000,
          demoIngest: null,
          appVersion: '2.2.0',
          platform: 'windows',
          autoCheckUpdates: true,
          soundEnabled: true,
          soundVolume: 40,
          clipboardSoundEnabled: false,
          updateState: {
            status: 'idle',
            currentVersion: '2.2.0',
          },
        } satisfies DesktopStateSnapshot;
      }
    }
    const snap = await invoke<DesktopStateSnapshot>('vela_get_state');
    if (snap?.overlayMode) lastKnownOverlayMode = snap.overlayMode;
    return snap;
  },

  onState: (cb: (state: DesktopStateSnapshot) => void) => {
    if (!isTauriRuntime()) return () => {};
    let active = true;
    let unlisten: UnlistenFn | null = null;
    void listen<DesktopStateSnapshot>('vela:state', (event) => {
      if (active && event.payload) {
        if (event.payload.overlayMode) {
          lastKnownOverlayMode = event.payload.overlayMode;
        }
        cb(event.payload);
      }
    })
      .then((fn) => {
        if (!active) {
          fn();
        } else {
          unlisten = fn;
        }
      })
      .catch(() => {});

    return () => {
      active = false;
      if (unlisten) {
        unlisten();
        unlisten = null;
      }
    };
  },

  setOverlayIgnoreMouse: (ignore: boolean) => {
    fireAndForget('vela_overlay_ignore_mouse', { ignore });
  },

  setInteractiveRects: (rects: InteractiveRect[]) => {
    fireAndForget('vela_set_interactive_rects', { rects });
  },

  confirmFileDrag: () => fireAndForget('vela_confirm_file_drag'),
  closePortal: () => fireAndForget('vela_close_portal'),
  openPortal: () => fireAndForget('vela_open_portal'),

  beginIncomingClose: (transferId?: string) =>
    fireAndForget('vela_begin_incoming_close', { transferId: transferId ?? null }),

  dismissCapsule: (transferId?: string) =>
    fireAndForget('vela_dismiss_capsule', { transferId: transferId ?? null }),

  notifyPortalDrop: () => fireAndForget('vela_portal_drop'),

  sendFiles: (targetId: string, filePaths: string[]) =>
    invoke('vela_send_files', { targetId, filePaths }),

  pickAndSendFiles: (targetId: string) =>
    invoke('vela_pick_and_send_files', { targetId }),

  pickAndSendFolder: (targetId: string) =>
    invoke('vela_pick_and_send_folder', { targetId }),

  skipIncomingBatchItem: (batchId: string, transferId: string) =>
    invoke('vela_skip_incoming_batch_item', { batchId, transferId }),

  cancelIncomingBatch: (batchId: string) =>
    invoke('vela_cancel_incoming_batch', { batchId }),

  cancelIncomingSingle: (transferId: string) =>
    invoke('vela_cancel_incoming_single', { transferId }),

  skipOutgoingBatchItem: (batchId?: string, transferId?: string) =>
    invoke('vela_skip_outgoing_batch_item', {
      batchId: batchId ?? null,
      transferId: transferId ?? null,
    }),

  cancelOutgoingBatch: (batchId?: string) =>
    invoke('vela_cancel_outgoing_batch', { batchId: batchId ?? null }),

  cancelOutgoingSingle: (transferId?: string) =>
    invoke('vela_cancel_outgoing_single', { transferId: transferId ?? null }),

  sendClipboard: (targetId: string, customText?: string) =>
    invoke('vela_send_clipboard', { targetId, customText: customText ?? null }),

  requestPair: (deviceId: string) =>
    invoke('vela_request_pair', { deviceId }),

  pairByIp: (rawAddress: string) =>
    invoke('vela_pair_by_ip', { rawAddress }),

  respondPair: (requestId: string, accepted: boolean) =>
    invoke('vela_respond_pair', { requestId, accepted }),

  unpairDevice: (deviceId: string) =>
    invoke('vela_unpair_device', { deviceId }),

  setActiveTarget: (deviceId: string) =>
    invoke('vela_set_active_target', { deviceId }),

  refreshDiscovery: () => fireAndForget('vela_refresh_discovery'),

  setAutoClipboardSync: (enabled: boolean) =>
    invoke('vela_set_auto_clipboard_sync', { enabled }),

  setAutoOpenReceived: (enabled: boolean) =>
    invoke('vela_set_auto_open_received', { enabled }),

  setSortByCategory: (enabled: boolean) =>
    invoke('vela_set_sort_by_category', { enabled }),

  setBleProximityEnabled: (enabled: boolean) =>
    invoke('vela_set_ble_proximity_enabled', { enabled }),

  setStartOnLogin: (enabled: boolean) =>
    invoke('vela_set_start_on_login', { enabled }),

  setAutoCheckUpdates: (enabled: boolean) => {
    if (!isTauriRuntime()) return Promise.resolve(enabled);
    return invoke('vela_set_auto_check_updates', { enabled });
  },

  setSoundEnabled: (enabled: boolean) => {
    if (!isTauriRuntime()) return Promise.resolve(enabled);
    return invoke<boolean>('vela_set_sound_enabled', { enabled });
  },

  setSoundVolume: (volume: number) => {
    const clamped = Math.max(0, Math.min(100, Math.round(volume)));
    if (!isTauriRuntime()) return Promise.resolve(clamped);
    return invoke<number>('vela_set_sound_volume', { volume: clamped });
  },

  setClipboardSoundEnabled: (enabled: boolean) => {
    if (!isTauriRuntime()) return Promise.resolve(enabled);
    return invoke<boolean>('vela_set_clipboard_sound_enabled', { enabled });
  },

  checkForUpdates: (force?: boolean) => {
    if (!isTauriRuntime()) {
      return Promise.resolve<UpdateStateSnapshot>({
        status: 'up_to_date',
        currentVersion: '2.2.0',
        lastCheckedAt: Date.now(),
      });
    }
    return invoke<UpdateStateSnapshot>('vela_check_for_updates', { force: Boolean(force) });
  },

  installUpdate: () => {
    if (!isTauriRuntime()) return Promise.resolve({ ok: true });
    return invoke<{ ok: boolean; error?: string }>('vela_install_update');
  },

  dismissUpdate: (version: string) => {
    if (!isTauriRuntime()) return Promise.resolve({ ok: true });
    return invoke<{ ok: boolean }>('vela_dismiss_update', { version });
  },

  getClipboardPreview: () => invoke('vela_get_clipboard_preview'),

  copyFile: (savedPath: string) => invoke('vela_copy_file', { savedPath }),

  copyItem: (payload) => invoke('vela_copy_item', { payload }),

  openPath: (savedPath: string) => invoke('vela_open_path', { savedPath }),

  openExternalUrl: (url: string) => invoke('vela_open_external_url', { url }),

  revealInFolder: (savedPath: string) => invoke('vela_reveal_in_folder', { savedPath }),

  openDropFolder: () => invoke('vela_open_drop_folder'),

  pickDropDir: async () => {
    if (!isTauriRuntime()) {
      return { ok: true, dropDir: 'D:\\Vela', cancelled: false };
    }
    return invoke('vela_pick_drop_dir');
  },

  resetDropDir: async () => {
    if (!isTauriRuntime()) {
      return { ok: true, dropDir: 'C:\\Users\\User\\Downloads\\Vela' };
    }
    return invoke('vela_reset_drop_dir');
  },

  startWebDrop: () => invoke('vela_start_web_drop'),
  stopWebDrop: () => invoke('vela_stop_web_drop'),
  pickWebDropFiles: () => invoke('vela_pick_web_drop_files'),

  removeWebDropFile: (fileId: string) =>
    invoke('vela_remove_web_drop_file', { fileId }),

  setGuestMode: (enabled: boolean) =>
    invoke('vela_set_guest_mode', { enabled }),

  respondGuestRequest: (requestId: string, accepted: boolean) =>
    invoke('vela_respond_guest_request', { requestId, accepted }),

  pickAndSendGuestFile: (deviceId: string) =>
    invoke('vela_pick_and_send_guest_file', { deviceId }),

  startDrag: (savedPath: string) =>
    fireAndForget('vela_start_drag', { savedPath }),

  getFilePaths: (files: File[]) => {
    if (
      pendingNativeDropPaths.length > 0 &&
      Date.now() - pendingNativeDropTs <= NATIVE_DROP_TTL_MS
    ) {
      const consumed = [...pendingNativeDropPaths];
      pendingNativeDropPaths = [];
      pendingNativeDropTs = 0;
      return consumed;
    }

    const out: string[] = [];
    for (const file of files) {
      const p = (file as File & { path?: string }).path;
      if (p) out.push(p);
    }
    return out;
  },

  hidePopover: () => fireAndForget('vela_hide_popover'),

  dismissNotification: async (fromId: string, key: string) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_dismiss_notification', { fromId, key });
  },

  replyNotification: async (fromId: string, key: string, replyText: string) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_reply_notification', {
      fromId,
      key,
      replyText,
    });
  },

  copyNotificationOtp: async (fromId: string, key: string, otp: string) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_copy_notification_otp', {
      fromId,
      key,
      otp,
    });
  },

  requestContinuityCapture: async (targetId: string, mode: 'photo' | 'document' | 'sketch') => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_request_continuity_capture', {
      targetId,
      mode,
    });
  },

  setTabHandoffEnabled: async (enabled: boolean) => {
    if (!isTauriRuntime()) return enabled;
    return invoke<boolean>('vela_set_tab_handoff_enabled', { enabled });
  },

  regenerateTabHandoffToken: async () => {
    if (!isTauriRuntime()) return '';
    return invoke<string>('vela_regenerate_tab_handoff_token');
  },

  openTabHandoff: async () => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_open_tab_handoff');
  },

  dismissTabHandoff: async () => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_dismiss_tab_handoff');
  },

  setWirelessAdbEnabled: async (enabled: boolean) => {
    if (!isTauriRuntime()) {
      return {
        enabled,
        autoConnect: true,
        adbAvailable: false,
        status: enabled ? 'ready' : 'disabled',
        connectedDevices: [],
        discoveredConnect: [],
        discoveredPairing: [],
      };
    }
    return invoke<WirelessAdbSnapshot>('vela_set_wireless_adb_enabled', { enabled });
  },

  setWirelessAdbAutoConnect: async (enabled: boolean) => {
    if (!isTauriRuntime()) {
      return {
        enabled: true,
        autoConnect: enabled,
        adbAvailable: false,
        status: 'ready',
        connectedDevices: [],
        discoveredConnect: [],
        discoveredPairing: [],
      };
    }
    return invoke<WirelessAdbSnapshot>('vela_set_wireless_adb_auto_connect', { enabled });
  },

  wirelessAdbStartQr: async () => {
    return invoke<WirelessAdbQrSession>('vela_wireless_adb_start_qr');
  },

  wirelessAdbCancelQr: async () => {
    return invoke<WirelessAdbSnapshot>('vela_wireless_adb_cancel_qr');
  },

  wirelessAdbPairCode: async (address: string, code: string) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_wireless_adb_pair_code', {
      address,
      code,
    });
  },

  wirelessAdbConnect: async (address?: string) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_wireless_adb_connect', {
      address: address ?? null,
    });
  },

  wirelessAdbDisconnect: async () => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_wireless_adb_disconnect');
  },

  wirelessAdbScan: async () => {
    return invoke<WirelessAdbSnapshot>('vela_wireless_adb_scan');
  },

  wirelessAdbGrantSecureSettings: async (serial?: string) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_wireless_adb_grant_secure_settings', {
      serial: serial ?? null,
    });
  },

  webcamStart: async (targetId, opts) => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_webcam_start', {
      targetId,
      facing: opts?.facing ?? null,
      width: opts?.width ?? null,
      height: opts?.height ?? null,
      fps: opts?.fps ?? null,
    });
  },

  webcamStop: async () => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_webcam_stop');
  },

  webcamSwitchCamera: async () => {
    return invoke<WebcamSnapshot>('vela_webcam_switch_camera');
  },

  webcamRotate: async () => {
    return invoke<WebcamSnapshot>('vela_webcam_rotate');
  },

  webcamToggleMirror: async () => {
    return invoke<WebcamSnapshot>('vela_webcam_toggle_mirror');
  },

  webcamRegisterDriver: async () => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_webcam_register_driver');
  },

  webcamUnregisterDriver: async () => {
    if (!isTauriRuntime()) return { ok: true };
    return invoke<{ ok: boolean; error?: string }>('vela_webcam_unregister_driver');
  },

  mirrorStart: async (opts?: PhoneMirrorStartOptions) => {
    return invoke<PhoneMirrorSnapshot>('vela_mirror_start', { opts: opts ?? null });
  },

  mirrorStop: async () => {
    return invoke<PhoneMirrorSnapshot>('vela_mirror_stop');
  },

  mirrorSetScreenOff: async (off: boolean) => {
    return invoke<PhoneMirrorSnapshot>('vela_mirror_set_screen_off', { off });
  },

  mirrorInput: async (event: MirrorInputEvent) => {
    if (!isTauriRuntime()) return true;
    return invoke<boolean>('vela_mirror_input', { event });
  },

  setUniversalControlEnabled: async (enabled: boolean) => {
    return invoke<UniversalControlSnapshot>('vela_set_universal_control_enabled', { enabled });
  },

  setUniversalControlEdge: async (edge: 'right' | 'left') => {
    return invoke<UniversalControlSnapshot>('vela_set_universal_control_edge', { edge });
  },

  setUniversalControlSensitivity: async (sensitivity: number) => {
    return invoke<UniversalControlSnapshot>('vela_set_universal_control_sensitivity', {
      sensitivity,
    });
  },

  universalControlEngage: async () => {
    return invoke<UniversalControlSnapshot>('vela_universal_control_engage');
  },

  universalControlRelease: async () => {
    return invoke<UniversalControlSnapshot>('vela_universal_control_release');
  },

  remoteDesktopStop: async () => {
    return invoke<RemoteDesktopSnapshot>('vela_remote_desktop_stop');
  },

  remoteDesktopSetPrivacy: async (enable: boolean) => {
    return invoke<RemoteDesktopSnapshot>('vela_remote_desktop_set_privacy', { enable });
  },

  onNativeDragPreview: (cb: (preview: NativeDragPreview) => void) => {
    if (!isTauriRuntime()) return () => {};
    let unlisten: UnlistenFn | null = null;
    let disposed = false;
    void listen<NativeDragPreview>('vela:native-drag-preview', (ev) => {
      if (!disposed && ev.payload) cb(ev.payload);
    }).then((fn) => {
      if (disposed) fn();
      else unlisten = fn;
    }).catch(() => {});
    return () => {
      disposed = true;
      unlisten?.();
    };
  },

  onNativeDragMove: (cb: (pos: { x: number; y: number }) => void) => {
    if (!isTauriRuntime()) return () => {};
    let unlisten: UnlistenFn | null = null;
    let disposed = false;
    void listen<{ x: number; y: number }>('vela:native-drag-move', (ev) => {
      if (!disposed && ev.payload) cb(ev.payload);
    }).then((fn) => {
      if (disposed) fn();
      else unlisten = fn;
    }).catch(() => {});
    return () => {
      disposed = true;
      unlisten?.();
    };
  },

  onNativeDragDrop: (cb: (preview: NativeDragPreview) => void) => {
    if (!isTauriRuntime()) return () => {};
    let unlisten: UnlistenFn | null = null;
    let disposed = false;
    void listen<NativeDragPreview>('vela:native-drag-drop', (ev) => {
      if (!disposed && ev.payload) cb(ev.payload);
    }).then((fn) => {
      if (disposed) fn();
      else unlisten = fn;
    }).catch(() => {});
    return () => {
      disposed = true;
      unlisten?.();
    };
  },

  onNativeDragLeave: (cb: () => void) => {
    if (!isTauriRuntime()) return () => {};
    let unlisten: UnlistenFn | null = null;
    let disposed = false;
    void listen('vela:native-drag-leave', () => {
      if (!disposed) cb();
    }).then((fn) => {
      if (disposed) fn();
      else unlisten = fn;
    }).catch(() => {});
    return () => {
      disposed = true;
      unlisten?.();
    };
  },
};

if (typeof window !== 'undefined' && !window.vela) {
  window.vela = api;
  installNativeDragDropBridge();
}
