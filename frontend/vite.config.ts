/// <reference types="vitest" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Backend address for the dev proxy (override with OME_BACKEND=http://host:port).
const backend = process.env.OME_BACKEND ?? 'http://localhost:8080';

// Proxies API + WebSocket calls to the Spring Boot backend during development, so the browser
// talks to one origin (no CORS) and the WebSocket Origin header is the dev server's.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': backend,
      '/actuator': backend,
      '/ws': { target: backend.replace(/^http/, 'ws'), ws: true },
    },
  },
  test: {
    environment: 'jsdom',
    globals: true,
    setupFiles: ['./src/test/setup.ts'],
    css: false,
    // `npm run coverage` enforces these minimums (set just below the measured values; only raise them).
    coverage: {
      provider: 'v8',
      include: ['src/**'],
      exclude: ['src/**/*.test.*', 'src/test/**', 'src/main.tsx'],
      reporter: ['text-summary', 'html'],
      thresholds: { statements: 95, branches: 90, functions: 90, lines: 95 },
    },
  },
});
