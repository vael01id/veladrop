import { execFile, spawn, type ChildProcess } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

function resolveWin32Exe(): string {
  const candidates: string[] = [];
  if (typeof process.resourcesPath === 'string' && process.resourcesPath.length > 0) {
    candidates.push(path.join(process.resourcesPath, 'bin', 'vela-win32.exe'));
  }
  candidates.push(
    path.resolve(__dirname, '../bin/vela-win32.exe'),
    path.resolve(process.cwd(), 'bin/vela-win32.exe')
  );
  for (const c of candidates) {
    if (fs.existsSync(c)) return c;
  }
  return candidates[0];
}

export type Win32BleStatus = 'available' | 'unavailable' | 'disabled';

export class Win32Helper {
  private readonly exePath: string;
  private dragProc: ChildProcess | null = null;
  private stopped = false;
  private restartTimer: NodeJS.Timeout | null = null;
  private backdropWaiters: Array<(dataUrl: string | null) => void> = [];
  private bleStatusHandler: ((status: Win32BleStatus, detail: string) => void) | null = null;
  private bleSeenHandler: ((rssi: number, hex36: string) => void) | null = null;
  private clipboardChangedHandler: ((seq: number) => void) | null = null;
  private desiredBleAdvertiseHex: string | null = null;

  constructor() {
    this.exePath = resolveWin32Exe();
  }

  public isAvailable(): boolean {
    return fs.existsSync(this.exePath);
  }

  public setBleHandlers(
    onStatus: (status: Win32BleStatus, detail: string) => void,
    onSeen: (rssi: number, hex36: string) => void
  ): void {
    this.bleStatusHandler = onStatus;
    this.bleSeenHandler = onSeen;
  }

  public setClipboardChangedHandler(onChanged: (seq: number) => void): void {
    this.clipboardChangedHandler = onChanged;
  }

  public sendBleAdvertise(hex36: string): void {
    const clean = (hex36 || '').trim().toUpperCase();
    if (!/^[0-9A-F]{36}$/.test(clean)) return;
    this.desiredBleAdvertiseHex = clean;
    if (this.dragProc?.stdin?.writable) {
      try {
        this.dragProc.stdin.write(`BLE_ADVERTISE ${clean}\n`);
      } catch {
        // Re-sent cleanly if helper restarts
      }
    }
  }

  public sendBleStop(): void {
    this.desiredBleAdvertiseHex = null;
    if (this.dragProc?.stdin?.writable) {
      try {
        this.dragProc.stdin.write('BLE_STOP\n');
      } catch {
        // Ignore write error during shutdown
      }
    }
  }

  public startDragWatcher(onArm: () => void, onLeave: () => void): void {
    this.stopped = false;
    if (!this.isAvailable()) {
      console.error('[win32] Helper missing:', this.exePath);
      this.bleStatusHandler?.('unavailable', 'helper_missing');
      return;
    }

    const launch = () => {
      if (this.stopped) return;
      const proc = spawn(this.exePath, ['--watch-drag'], {
        windowsHide: true,
        stdio: ['pipe', 'pipe', 'pipe'],
      });
      this.dragProc = proc;

      if (this.desiredBleAdvertiseHex && proc.stdin?.writable) {
        try {
          proc.stdin.write(`BLE_ADVERTISE ${this.desiredBleAdvertiseHex}\n`);
        } catch {
          // Non-fatal
        }
      }

      let buf = '';
      proc.stdout?.on('data', (chunk: Buffer) => {
        buf += chunk.toString('utf8');
        const lines = buf.split(/\r?\n/);
        buf = lines.pop() || '';
        for (const raw of lines) {
          const line = raw.trim();
          if (line === 'DRAG_TOP_ARM' || line === 'DRAG_TOP_ENTER') onArm();
          else if (line === 'DRAG_TOP_LEAVE') onLeave();
          else if (line.startsWith('BACKDROP:')) {
            const b64 = line.slice('BACKDROP:'.length).trim();
            const waiter = this.backdropWaiters.shift();
            if (waiter) {
              waiter(b64.length > 0 ? `data:image/jpeg;base64,${b64}` : null);
            }
          } else if (line.startsWith('BLE_STATUS ')) {
            const rest = line.slice('BLE_STATUS '.length).trim();
            const sp = rest.indexOf(' ');
            const rawStatus = (sp >= 0 ? rest.slice(0, sp) : rest).toLowerCase();
            const detail = sp >= 0 ? rest.slice(sp + 1).trim() : '';
            const status: Win32BleStatus =
              rawStatus === 'available' || rawStatus === 'disabled' ? rawStatus : 'unavailable';
            this.bleStatusHandler?.(status, detail);
          } else if (line.startsWith('CLIP_CHANGED ')) {
            const seq = Number(line.slice('CLIP_CHANGED '.length).trim());
            if (Number.isFinite(seq)) {
              this.clipboardChangedHandler?.(seq);
            }
          } else if (line.startsWith('BLE_SEEN ')) {
            const parts = line.split(/\s+/);
            if (parts.length >= 3) {
              const rssi = Number(parts[1]);
              const hex = parts[2].trim();
              if (Number.isFinite(rssi) && /^[0-9a-fA-F]{36}$/.test(hex)) {
                this.bleSeenHandler?.(rssi, hex);
              }
            }
          }
        }
      });

      proc.on('exit', () => {
        while (this.backdropWaiters.length) {
          this.backdropWaiters.shift()?.(null);
        }
        if (this.dragProc === proc) this.dragProc = null;
        if (!this.stopped) {
          this.restartTimer = setTimeout(launch, 1500);
        }
      });
    };

    launch();
  }

  public captureTopBackdrop(heightPx = 460): Promise<string | null> {
    if (!this.isAvailable()) return Promise.resolve(null);
    if (this.dragProc?.stdin?.writable) {
      return new Promise((resolve) => {
        let settled = false;
        const timer = setTimeout(() => {
          if (settled) return;
          settled = true;
          const idx = this.backdropWaiters.indexOf(cb);
          if (idx >= 0) this.backdropWaiters.splice(idx, 1);
          resolve(null);
        }, 250);
        const cb = (dataUrl: string | null) => {
          if (settled) return;
          settled = true;
          clearTimeout(timer);
          resolve(dataUrl);
        };
        this.backdropWaiters.push(cb);
        try {
          this.dragProc!.stdin!.write(`CAPTURE_TOP ${Math.round(heightPx)}\n`);
        } catch {
          if (!settled) {
            settled = true;
            clearTimeout(timer);
            const idx = this.backdropWaiters.indexOf(cb);
            if (idx >= 0) this.backdropWaiters.splice(idx, 1);
            resolve(null);
          }
        }
      });
    }

    return new Promise((resolve) => {
      execFile(
        this.exePath,
        ['--capture-top', String(Math.round(heightPx))],
        { windowsHide: true, timeout: 600, maxBuffer: 4 * 1024 * 1024, encoding: 'utf8' },
        (err, stdout) => {
          const b64 = (stdout || '').trim();
          if (err || !b64) resolve(null);
          else resolve(`data:image/jpeg;base64,${b64}`);
        }
      );
    });
  }

  public stop(): void {
    this.stopped = true;
    if (this.restartTimer) {
      clearTimeout(this.restartTimer);
      this.restartTimer = null;
    }
    if (this.dragProc) {
      try {
        this.dragProc.kill();
      } catch {
        // Ignore kill error
      }
      this.dragProc = null;
    }
  }

  public getActiveExplorerFolder(): Promise<string | null> {
    if (!this.isAvailable()) return Promise.resolve(null);
    return new Promise((resolve) => {
      execFile(
        this.exePath,
        ['--active-folder'],
        { windowsHide: true, timeout: 500, encoding: 'utf8' },
        (err, stdout) => {
          if (err) {
            resolve(null);
            return;
          }
          const folder = (stdout || '').trim();
          if (folder && fs.existsSync(folder)) {
            resolve(folder);
          } else {
            resolve(null);
          }
        }
      );
    });
  }

  public refreshExplorer(folderPath: string): void {
    if (!this.isAvailable() || !folderPath) return;
    execFile(
      this.exePath,
      ['--refresh-explorer', folderPath],
      { windowsHide: true, timeout: 1500 },
      () => {}
    );
  }

  public copyFilesToClipboard(filePaths: string[]): Promise<boolean> {
    if (!this.isAvailable() || !filePaths.length) return Promise.resolve(false);
    return new Promise((resolve) => {
      execFile(
        this.exePath,
        ['--copy-files', ...filePaths],
        { windowsHide: true, timeout: 1500 },
        (err) => resolve(!err)
      );
    });
  }

  public copyImageFileToClipboard(filePath: string): Promise<boolean> {
    if (!this.isAvailable() || !filePath) return Promise.resolve(false);
    return new Promise((resolve) => {
      execFile(
        this.exePath,
        ['--copy-image-file', filePath],
        { windowsHide: true, timeout: 1500 },
        (err) => resolve(!err)
      );
    });
  }
}
