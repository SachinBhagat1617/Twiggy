import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

const backend = 'http://127.0.0.1:8000';

export default defineConfig({
  base: '/genie/',
  plugins: [react()],
  server: {
    host: '127.0.0.1',
    port: 5173,
    proxy: {
      '/genie/auth': backend,
      '/genie/cart': backend,
      '/genie/catalogue': backend,
      '/genie/chat': backend,
      '/genie/group-catalogue': backend,
      '/genie/group-orders': { target: backend, ws: true },
      '/genie/memory': backend,
      '/genie/mcp-token': backend,
      '/genie/orders': backend,
      '/genie/profile': backend,
      '/genie/recommendations': backend,
      '/genie/signup-options': backend,
      '/genie/weather': backend,
    },
  },
});
