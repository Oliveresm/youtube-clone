import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { parseEnv } from 'node:util';
import { expect, test } from 'vitest';
import { checkFirebaseEnv } from '../firebaseEnv';

const valid = {
  VITE_FIREBASE_API_KEY: 'AIza-test_1',
  VITE_FIREBASE_AUTH_DOMAIN: 'test.firebaseapp.com',
};

test('accepts both values', () => {
  expect(checkFirebaseEnv(valid, true)).toBe(true);
  expect(checkFirebaseEnv(valid, false)).toBe(true);
});

test('without values, development continues and the build stops', () => {
  expect(checkFirebaseEnv({}, false)).toBe(false);
  expect(() => checkFirebaseEnv({}, true)).toThrow(
    'VITE_FIREBASE_API_KEY and VITE_FIREBASE_AUTH_DOMAIN: missing or not valid',
  );
});

test.each([true, false])('half a configuration is rejected (required: %s)', (required) => {
  expect(() => checkFirebaseEnv({ ...valid, VITE_FIREBASE_AUTH_DOMAIN: '' }, required)).toThrow(
    /^VITE_FIREBASE_AUTH_DOMAIN: missing/,
  );
});

test('rejects each placeholder of .env.example', () => {
  const example = parseEnv(readFileSync(resolve(import.meta.dirname, '../.env.example'), 'utf8'));
  for (const name of Object.keys(valid)) {
    expect(example[name]).toBeDefined();
    expect(() => checkFirebaseEnv({ ...valid, [name]: example[name] }, false)).toThrow(name);
  }
});

test('rejects an address with https://', () => {
  const env = { ...valid, VITE_FIREBASE_AUTH_DOMAIN: 'https://test.firebaseapp.com' };
  expect(() => checkFirebaseEnv(env, false)).toThrow('VITE_FIREBASE_AUTH_DOMAIN');
});
