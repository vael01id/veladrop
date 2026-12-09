import { contextBridge, ipcRenderer, webUtils } from 'electron';
import type { DesktopStateSnapshot, InteractiveRect, VelaApi } from '../shared/ipc';

const api: VelaApi = {
  getState: () => ipcRenderer.invoke('vela:get-state'),
  onState: (cb: (state: DesktopStateSnapshot) => void) => {
    const listener = (_event: Electron.IpcRendererEvent, state: DesktopStateSnapshot) => cb(state);
    ipcRenderer.on('vela:state', listener);
    return () => ipcRenderer.removeListener('vela:state', listener);
  },
  setOverlayIgnoreMouse: (ignore: boolean) => {
    ipcRenderer.send('vela:overlay-ignore-mouse', ignore);
  },
  setInteractiveRects: (rects: InteractiveRect[]) => {
    ipcRenderer.send('vela:set-interactive-rects', rects);
  },
  confirmFileDrag: () => ipcRenderer.send('vela:confirm-file-drag'),
  closePortal: () => ipcRenderer.send('vela:close-portal'),
  openPortal: () => ipcRenderer.send('vela:open-portal'),
  beginIncomingClose: (transferId?: string) =>
    ipcRenderer.send('vela:begin-incoming-close', transferId),
  dismissCapsule: (transferId?: string) => ipcRenderer.send('vela:dismiss-capsule', transferId),
  notifyPortalDrop: () => ipcRenderer.send('vela:portal-drop'),
  sendFiles: (targetId: string, filePaths: string[]) =>
    ipcRenderer.invoke('vela:send-files', { targetId, filePaths }),
  pickAndSendFiles: (targetId: string) =>
    ipcRenderer.invoke('vela:pick-and-send-files', { targetId }),
  pickAndSendFolder: (targetId: string) =>
    ipcRenderer.invoke('vela:pick-and-send-folder', { targetId }),
  skipIncomingBatchItem: (batchId: string, transferId: string) =>
    ipcRenderer.invoke('vela:skip-incoming-batch-item', { batchId, transferId }),
  cancelIncomingBatch: (batchId: string) =>
    ipcRenderer.invoke('vela:cancel-incoming-batch', batchId),
  cancelIncomingSingle: (transferId: string) =>
    ipcRenderer.invoke('vela:cancel-incoming-single', transferId),
  skipOutgoingBatchItem: (batchId?: string, transferId?: string) =>
    ipcRenderer.invoke('vela:skip-outgoing-batch-item', { batchId, transferId }),
  cancelOutgoingBatch: (batchId?: string) =>
    ipcRenderer.invoke('vela:cancel-outgoing-batch', batchId),
  cancelOutgoingSingle: (transferId?: string) =>
    ipcRenderer.invoke('vela:cancel-outgoing-single', transferId),
  sendClipboard: (targetId: string, customText?: string) =>
    ipcRenderer.invoke('vela:send-clipboard', { targetId, customText }),
  requestPair: (deviceId: string) => ipcRenderer.invoke('vela:request-pair', deviceId),
  pairByIp: (rawAddress: string) => ipcRenderer.invoke('vela:pair-by-ip', rawAddress),
  respondPair: (requestId: string, accepted: boolean) =>
    ipcRenderer.invoke('vela:respond-pair', { requestId, accepted }),
  unpairDevice: (deviceId: string) => ipcRenderer.invoke('vela:unpair-device', deviceId),
  setActiveTarget: (deviceId: string) => ipcRenderer.invoke('vela:set-active-target', deviceId),
  refreshDiscovery: () => ipcRenderer.send('vela:refresh-discovery'),
  setAutoClipboardSync: (enabled: boolean) =>
    ipcRenderer.invoke('vela:set-auto-clipboard-sync', enabled),
  setAutoOpenReceived: (enabled: boolean) =>
    ipcRenderer.invoke('vela:set-auto-open-received', enabled),
  setSortByCategory: (enabled: boolean) =>
    ipcRenderer.invoke('vela:set-sort-by-category', enabled),
  setBleProximityEnabled: (enabled: boolean) =>
    ipcRenderer.invoke('vela:set-ble-proximity-enabled', enabled),
  setStartOnLogin: (enabled: boolean) =>
    ipcRenderer.invoke('vela:set-start-on-login', enabled),
  getClipboardPreview: () => ipcRenderer.invoke('vela:get-clipboard-preview'),
  copyFile: (savedPath: string) => ipcRenderer.invoke('vela:copy-file', savedPath),
  copyItem: (payload) => ipcRenderer.invoke('vela:copy-item', payload),
  openPath: (savedPath: string) => ipcRenderer.invoke('vela:open-path', savedPath),
  openExternalUrl: (url: string) => ipcRenderer.invoke('vela:open-external-url', url),
  revealInFolder: (savedPath: string) => ipcRenderer.invoke('vela:reveal-in-folder', savedPath),
  openDropFolder: () => ipcRenderer.invoke('vela:open-drop-folder'),
  startWebDrop: () => ipcRenderer.invoke('vela:start-web-drop'),
  stopWebDrop: () => ipcRenderer.invoke('vela:stop-web-drop'),
  pickWebDropFiles: () => ipcRenderer.invoke('vela:pick-web-drop-files'),
  removeWebDropFile: (fileId: string) => ipcRenderer.invoke('vela:remove-web-drop-file', fileId),
  setGuestMode: (enabled: boolean) => ipcRenderer.invoke('vela:set-guest-mode', enabled),
  respondGuestRequest: (requestId: string, accepted: boolean) =>
    ipcRenderer.invoke('vela:respond-guest-request', { requestId, accepted }),
  pickAndSendGuestFile: (deviceId: string) =>
    ipcRenderer.invoke('vela:pick-and-send-guest-file', { deviceId }),
  startDrag: (savedPath: string) => ipcRenderer.send('vela:start-drag', savedPath),
  getFilePaths: (files: File[]) => {
    const out: string[] = [];
    for (const file of files) {
      try {
        const p = webUtils.getPathForFile(file);
        if (p) out.push(p);
      } catch {
        const legacy = (file as File & { path?: string }).path;
        if (legacy) out.push(legacy);
      }
    }
    return out;
  },
  hidePopover: () => ipcRenderer.send('vela:hide-popover'),
};

contextBridge.exposeInMainWorld('vela', api);
