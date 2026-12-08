import type { VelaApi } from '../shared/ipc';

declare global {
  interface Window {
    vela: VelaApi;
  }
}

export {};
