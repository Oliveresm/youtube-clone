import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { createServer, get } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterAll, beforeAll, expect, test } from 'vitest';
import { serveSample } from '../localVideos';

const ID = '7d0f6a52-6f0c-4c57-9d39-2f1f0c1f7a11';
const OTHER_ID = '5eed0000-0000-4000-8000-000000000001';

const root = mkdtempSync(join(tmpdir(), 'sample-'));
const folder = join(root, 'sample-video');
const server = createServer((request, response) => void serveSample(folder, request, response));

beforeAll(async () => {
  mkdirSync(join(folder, '360p'), { recursive: true });
  writeFileSync(join(folder, 'master.m3u8'), 'master');
  writeFileSync(join(folder, 'thumbnail.jpg'), 'image');
  writeFileSync(join(folder, '360p/index.m3u8'), 'playlist');
  writeFileSync(join(folder, '360p/seg_00000.ts'), 'segment');
  writeFileSync(join(folder, 'notes.txt'), 'private');
  writeFileSync(join(root, 'master.m3u8'), 'private');
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
});

afterAll(() => {
  server.close();
  rmSync(root, { recursive: true });
});

/** node:http sends the path as it is; fetch would resolve the ".." first. */
function read(path: string): Promise<{ status?: number; type?: string; body: string }> {
  return new Promise((resolve, reject) => {
    const { port } = server.address() as AddressInfo;
    get({ host: '127.0.0.1', port, path, agent: false }, (response) => {
      let body = '';
      response.on('data', (chunk) => (body += chunk));
      response.on('end', () => resolve({ status: response.statusCode, type: response.headers['content-type'], body }));
    }).on('error', reject);
  });
}

test.each([
  ['master.m3u8', 'application/vnd.apple.mpegurl', 'master'],
  ['thumbnail.jpg', 'image/jpeg', 'image'],
  ['360p/index.m3u8', 'application/vnd.apple.mpegurl', 'playlist'],
  ['360p/seg_00000.ts', 'video/mp2t', 'segment'],
])('every id has the same %s', async (file, type, body) => {
  expect(await read(`/${ID}/${file}`)).toEqual({ status: 200, type, body });
  expect(await read(`/${OTHER_ID}/${file}?t=1`)).toEqual({ status: 200, type, body });
});

test.each([
  `/${ID}/360p/seg_00001.ts`,
  `/${ID}/720p/index.m3u8`,
  `/${ID}/notes.txt`,
  `/${ID}/../master.m3u8`,
  `/${ID}/../../master.m3u8`,
  `/${ID}/%2e%2e/master.m3u8`,
  `/${ID}/..\\master.m3u8`,
  `/${ID}/`,
  '/not-an-id/master.m3u8',
  '/',
])('404 for %s', async (path) => {
  expect(await read(path)).toMatchObject({ status: 404, body: '' });
});
