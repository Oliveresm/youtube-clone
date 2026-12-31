import type { Plugin, ProxyOptions } from 'vite';

const LOCAL_API = 'http://localhost:8080';

/** Returns the address of the deployed site, or '' for local mode. */
export function parseSiteOrigin(value: string | undefined): string {
  const origin = (value ?? '').trim();
  // The sign-in token travels to this address, so only CloudFront over HTTPS is accepted
  if (origin !== '' && !/^https:\/\/[a-z0-9]+\.cloudfront\.net$/.test(origin)) {
    throw new Error(
      `DEV_SITE_ORIGIN is not valid: "${origin}". Leave it empty to use the local API, ` +
        'or write the address of your site, like https://abc123.cloudfront.net, with nothing after it ' +
        '(docs/setup.md, section 5).',
    );
  }
  return origin;
}

/** /api and /videos always go together: the videos of one database do not exist in the other. */
export function devProxy(siteOrigin: string): Record<string, ProxyOptions> {
  if (siteOrigin === '') {
    return { '^/api/': { target: LOCAL_API } };
  }
  // CloudFront needs its own name in the Host header
  const site = { target: siteOrigin, changeOrigin: true };
  return { '^/api/': site, '^/videos/': site };
}

/** Local mode has no videos yet. Without this, Vite would answer with index.html and 200. */
export function localVideos(): Plugin {
  return {
    name: 'local-videos',
    configureServer(server) {
      server.middlewares.use('/videos', (_request, response) => {
        response.statusCode = 404;
        response.end();
      });
    },
  };
}
