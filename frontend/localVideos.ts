import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { extname, join } from 'node:path';
import type { Plugin } from 'vite';

// Outside public/, which is published with the site
const SAMPLE = join(import.meta.dirname, 'sample-video');

// Only the names of docs/worker-contract.md section 5, so no other file of the computer can be read
const FILE =
  /^\/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\/(master\.m3u8|thumbnail\.jpg|(?:360p|720p)\/(?:index\.m3u8|seg_\d{5}\.ts))$/;

const CONTENT_TYPES: Record<string, string> = {
  '.m3u8': 'application/vnd.apple.mpegurl',
  '.ts': 'video/mp2t',
  '.jpg': 'image/jpeg',
};

/** Answers with the sample video for every id. Its URLs start after /videos. */
export async function serveSample(
  folder: string,
  request: Pick<IncomingMessage, 'url'>,
  response: ServerResponse,
): Promise<void> {
  const file = FILE.exec((request.url ?? '').split('?')[0] ?? '')?.[1];
  // A missing file is a 404. Without it, Vite would answer with index.html and 200
  const content = file === undefined ? null : await readFile(join(folder, file)).catch(() => null);
  if (file === undefined || content === null) {
    response.statusCode = 404;
    response.end();
    return;
  }
  response.setHeader('Content-Type', CONTENT_TYPES[extname(file)] ?? 'application/octet-stream');
  // The sample can be created again at any time
  response.setHeader('Cache-Control', 'no-store');
  response.end(content);
}

/** Local mode has no converted videos (docs/frontend-spec.md section 6). */
export function localVideos(): Plugin {
  return {
    name: 'local-videos',
    configureServer(server) {
      if (!existsSync(join(SAMPLE, 'master.m3u8'))) {
        server.config.logger.warn(
          'There is no sample video, so no video plays. To create it, run in worker/: ' +
            'docker compose run --rm --build sample (docs/setup.md, section 3).',
        );
      }
      server.middlewares.use('/videos', (request, response) => {
        void serveSample(SAMPLE, request, response);
      });
    },
  };
}
