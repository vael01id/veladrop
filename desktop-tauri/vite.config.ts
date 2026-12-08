import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  base: './',
  clearScreen: false,
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    target: 'chrome132',
    sourcemap: false,
  },
  server: {
    port: 5173,
    strictPort: true,
  },
});
