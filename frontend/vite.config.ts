import react from '@vitejs/plugin-react';
import { defineConfig, loadEnv } from 'vite';
import { devProxy, localVideos, parseSiteOrigin } from './devProxy.ts';

export default defineConfig(({ command, mode }) => {
  if (command === 'build') {
    return { plugins: [react()] };
  }

  const env = loadEnv(mode, import.meta.dirname, 'DEV_SITE_ORIGIN');
  const siteOrigin = parseSiteOrigin(env.DEV_SITE_ORIGIN);
  return {
    plugins: siteOrigin === '' ? [react(), localVideos()] : [react()],
    server: {
      // The raw bucket accepts uploads only from this port, so never choose another one
      port: 5173,
      strictPort: true,
      proxy: devProxy(siteOrigin),
    },
  };
});
