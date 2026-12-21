import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// npm run dev: the screens on http://localhost:5173, the API forwarded to the wallet service.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { '/api': 'http://localhost:18084' },
  },
  test: {
    environment: 'jsdom',
    globals: true,
  },
});
