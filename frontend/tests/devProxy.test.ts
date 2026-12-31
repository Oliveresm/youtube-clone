import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test } from 'vitest';
import { devProxy, parseSiteOrigin } from '../devProxy';

const example = readFileSync(resolve(import.meta.dirname, '../.env.example'), 'utf8');
const placeholder = /^DEV_SITE_ORIGIN=(.+)$/m.exec(example)?.[1];

test.each([undefined, '', '  '])('%j means local mode', (value) => {
  expect(parseSiteOrigin(value)).toBe('');
});

test('accepts a CloudFront address', () => {
  expect(parseSiteOrigin('https://abc123.cloudfront.net')).toBe('https://abc123.cloudfront.net');
});

test('rejects the placeholder of .env.example', () => {
  expect(placeholder).toBeDefined();
  expect(() => parseSiteOrigin(placeholder)).toThrow('DEV_SITE_ORIGIN is not valid');
});

test.each([
  'http://abc123.cloudfront.net',
  'https://example.com',
  'https://abc123.cloudfront.net.example.com',
  'https://example.com/abc123.cloudfront.net',
  'https://user@abc123.cloudfront.net',
  'https://abc123.cloudfront.net/',
  'https://abc123.cloudfront.net/api',
  'https://abc123.cloudfront.net:8443',
  'abc123.cloudfront.net',
])('rejects %s', (value) => {
  expect(() => parseSiteOrigin(value)).toThrow('DEV_SITE_ORIGIN is not valid');
});

test('/api and /videos go to the same site, and local mode has only the API', () => {
  const site = { target: 'https://abc123.cloudfront.net', changeOrigin: true };
  expect(devProxy('https://abc123.cloudfront.net')).toEqual({ '^/api/': site, '^/videos/': site });
  expect(devProxy('')).toEqual({ '^/api/': { target: 'http://localhost:8080' } });
});
