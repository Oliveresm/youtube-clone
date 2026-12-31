import react from '@vitejs/plugin-react';
import { defineConfig, loadEnv } from 'vite';
import { devProxy, parseSiteOrigin } from './devProxy.ts';
import { checkFirebaseEnv } from './firebaseEnv.ts';
import { localVideos } from './localVideos.ts';

export default defineConfig(({ command, mode }) => {
  const env = loadEnv(mode, import.meta.dirname, ['DEV_SITE_ORIGIN', 'VITE_FIREBASE_']);
  if (command === 'build') {
    // A published site without sign-in would be useless, so the build stops
    checkFirebaseEnv(env, true);
    return { plugins: [react()] };
  }

  if (!checkFirebaseEnv(env, false)) {
    console.warn('The sign-in is not configured: the site works only for visitors (docs/setup.md, section 5).');
  }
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
