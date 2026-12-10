interface Window {
  vela: import('../shared/ipc').VelaApi;
}

declare module '*.wav' {
  const src: string;
  export default src;
}
