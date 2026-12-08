import { EventEmitter } from 'node:events';
import WebSocket from 'ws';
import type { DesktopConfig } from './config';
import type {
  DeviceRecord,
  WsBeamClipboardMessage,
  WsBeamCompleteMessage,
  WsBeamPrepareMessage,
  WsBeamProgressMessage,
  WsDevicesMessage,
  WsHelloMessage,
  WsPingMessage,
  WsPongMessage,
} from '../shared/ipc';

export type SignalingConnectionState = 'connecting' | 'connected' | 'reconnecting' | 'offline';

type IncomingWsMessage =
  | WsDevicesMessage
  | WsPongMessage
  | WsBeamPrepareMessage
  | WsBeamProgressMessage
  | WsBeamCompleteMessage
  | WsBeamClipboardMessage;

export class SignalingClient extends EventEmitter {
  private ws: WebSocket | null = null;
  private urlIndex = 0;
  private retryMs = 600;
  private reconnectTimer: NodeJS.Timeout | null = null;
  private pingTimer: NodeJS.Timeout | null = null;
  private stopped = false;

  public state: SignalingConnectionState = 'connecting';
  public route: 'lan' | 'tailscale' | null = null;
  public rttMs: number | null = null;
  public devices: DeviceRecord[] = [];

  constructor(private readonly config: DesktopConfig) {
    super();
  }

  public start(): void {
    if (!this.config.signalingUrls.length) {
      this.stopped = true;
      this.setState('offline', null);
      return;
    }
    this.stopped = false;
    this.connect();
  }

  public stop(): void {
    this.stopped = true;
    this.clearTimers();
    if (this.ws) {
      try {
        this.ws.removeAllListeners();
        this.ws.close();
      } catch {
        // Ignore close errors
      }
      this.ws = null;
    }
    this.setState('offline', null);
  }

  public send(payload: object): boolean {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return false;
    try {
      this.ws.send(JSON.stringify(payload));
      return true;
    } catch {
      return false;
    }
  }

  private setState(state: SignalingConnectionState, route: 'lan' | 'tailscale' | null): void {
    this.state = state;
    this.route = route;
    this.emit('status', { state, route, rttMs: this.rttMs });
  }

  private clearTimers(): void {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.pingTimer) {
      clearInterval(this.pingTimer);
      this.pingTimer = null;
    }
  }

  private connect(): void {
    if (this.stopped) return;
    this.clearTimers();

    const baseUrl = this.config.signalingUrls[this.urlIndex % this.config.signalingUrls.length];
    const targetRoute: 'lan' | 'tailscale' = baseUrl.includes('100.') ? 'tailscale' : 'lan';
    const fullUrl = `${baseUrl}?token=${encodeURIComponent(this.config.token)}`;

    this.setState(this.state === 'connected' ? 'reconnecting' : 'connecting', null);

    let opened = false;
    const ws = new WebSocket(fullUrl, { handshakeTimeout: 2500 });
    this.ws = ws;

    ws.on('open', () => {
      if (this.stopped || this.ws !== ws) {
        ws.close();
        return;
      }
      opened = true;
      this.retryMs = 600;
      this.setState('connected', targetRoute);

      const hello: WsHelloMessage = {
        type: 'hello',
        deviceId: this.config.deviceId,
        name: this.config.name,
        kind: this.config.kind,
        lanIp: this.config.lanIp,
        tailscaleIp: this.config.tailscaleIp,
        httpPort: this.config.httpPort,
        accentColor: this.config.accentColor,
      };
      this.send(hello);
      this.sendPing();

      this.pingTimer = setInterval(() => this.sendPing(), 8000);
    });

    ws.on('message', (raw) => {
      try {
        const msg = JSON.parse(raw.toString('utf8')) as IncomingWsMessage;
        this.handleMessage(msg);
      } catch {
        // Ignore malformed messages
      }
    });

    ws.on('error', () => {
      // Handled by close event
    });

    ws.on('close', () => {
      if (this.ws !== ws) return;
      this.ws = null;
      this.clearTimers();
      if (this.stopped) return;

      if (!opened) {
        this.urlIndex = (this.urlIndex + 1) % this.config.signalingUrls.length;
      }
      this.setState('reconnecting', null);
      const delay = this.retryMs;
      this.retryMs = Math.min(Math.round(this.retryMs * 1.7), 8000);
      this.reconnectTimer = setTimeout(() => this.connect(), delay);
    });
  }

  private sendPing(): void {
    const ping: WsPingMessage = {
      type: 'ping',
      ts: Date.now(),
      ...(this.rttMs !== null ? { rttMs: this.rttMs } : {}),
    };
    this.send(ping);
  }

  private handleMessage(msg: IncomingWsMessage): void {
    switch (msg.type) {
      case 'pong': {
        this.rttMs = Math.max(1, Date.now() - msg.ts);
        this.emit('status', { state: this.state, route: this.route, rttMs: this.rttMs });
        break;
      }
      case 'devices': {
        this.devices = msg.devices;
        this.emit('devices', msg.devices);
        break;
      }
      case 'beam_prepare': {
        this.emit('beam_prepare', msg);
        break;
      }
      case 'beam_progress': {
        this.emit('beam_progress', msg);
        break;
      }
      case 'beam_complete': {
        this.emit('beam_complete', msg);
        break;
      }
      case 'beam_clipboard': {
        this.emit('beam_clipboard', msg);
        break;
      }
    }
  }
}
