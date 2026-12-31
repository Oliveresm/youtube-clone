import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { callApi, onSessionExpired } from '../src/api/client';
import { authError, fakeApi, fakeUser, json, problem, resetFirebase, signOut } from './fakes';

vi.mock('firebase/auth', async () => (await import('./fakes')).firebaseAuth);

beforeEach(() => resetFirebase());
afterEach(() => vi.unstubAllGlobals());

const tokens = (api: ReturnType<typeof fakeApi>) =>
  api.mock.calls.map(([, init]) => new Headers(init.headers).get('Authorization'));

test('sends the token only to /api, and asks Firebase for it in every call', async () => {
  resetFirebase(fakeUser());
  const api = fakeApi(() => json(200, { ok: true }));
  await callApi('/me');
  await callApi('/me');
  expect(api.mock.calls.map(([path]) => path)).toEqual(['/api/me', '/api/me']);
  expect(tokens(api)).toEqual(['Bearer ana-token-1', 'Bearer ana-token-2']);
});

test('a visitor calls without a token, and a 401 is not repeated', async () => {
  const api = fakeApi(() => problem(401, 'UNAUTHENTICATED'));
  await expect(callApi('/me')).rejects.toMatchObject({ status: 401, code: 'UNAUTHENTICATED' });
  expect(tokens(api)).toEqual([null]);
  expect(signOut).not.toHaveBeenCalled();
});

test('sends the body as JSON and accepts a 204', async () => {
  const api = fakeApi(() => new Response(null, { status: 204 }));
  await expect(callApi('/videos/1', { method: 'PATCH', body: { title: 'x' } })).resolves.toBeUndefined();
  const init = api.mock.calls[0]![1];
  expect(init).toMatchObject({ method: 'PATCH', body: '{"title":"x"}' });
  expect(new Headers(init.headers).get('Content-Type')).toBe('application/json');
});

test('a 401 refreshes the token once and repeats the call', async () => {
  const user = fakeUser();
  resetFirebase(user);
  const api = fakeApi((_path, token) =>
    token === 'Bearer ana-token-1' ? problem(401, 'UNAUTHENTICATED') : json(200, { ok: true }),
  );
  await expect(callApi('/me')).resolves.toEqual({ ok: true });
  expect(api).toHaveBeenCalledTimes(2);
  expect(user.getIdToken.mock.calls).toEqual([[false], [true]]);
  expect(signOut).not.toHaveBeenCalled();
});

test('a second 401 signs out', async () => {
  resetFirebase(fakeUser());
  const expired = vi.fn();
  const stop = onSessionExpired(expired);
  const api = fakeApi(() => problem(401, 'UNAUTHENTICATED'));
  await expect(callApi('/me')).rejects.toMatchObject({ code: 'UNAUTHENTICATED' });
  expect(api).toHaveBeenCalledTimes(2);
  expect(signOut).toHaveBeenCalledOnce();
  expect(expired).toHaveBeenCalledOnce();
  stop();
});

test('a late 401 does not sign out another account', async () => {
  resetFirebase(fakeUser('ana'));
  fakeApi(() => {
    resetFirebase(fakeUser('luis'));
    return problem(401, 'UNAUTHENTICATED');
  });
  await expect(callApi('/me')).rejects.toMatchObject({ status: 401 });
  expect(signOut).not.toHaveBeenCalled();
});

test('a network failure while refreshing the token does not sign out', async () => {
  const user = fakeUser();
  user.getIdToken.mockResolvedValueOnce('old').mockRejectedValueOnce(authError('auth/network-request-failed'));
  resetFirebase(user);
  fakeApi(() => problem(401, 'UNAUTHENTICATED'));
  await expect(callApi('/me')).rejects.toMatchObject({ status: 0, code: null });
  expect(signOut).not.toHaveBeenCalled();
});

test('a session that Firebase no longer accepts signs out', async () => {
  const user = fakeUser();
  user.getIdToken.mockRejectedValue(authError('auth/user-token-expired'));
  resetFirebase(user);
  const api = fakeApi(() => json(200, {}));
  await expect(callApi('/me')).rejects.toMatchObject({ code: 'UNAUTHENTICATED' });
  expect(signOut).toHaveBeenCalledOnce();
  expect(api).not.toHaveBeenCalled();
});

test('keeps the errors of each field', async () => {
  fakeApi(() => json(400, { code: 'VALIDATION_FAILED', fieldErrors: { title: 'wrong' } }));
  await expect(callApi('/videos')).rejects.toMatchObject({
    code: 'VALIDATION_FAILED',
    fieldErrors: { title: 'wrong' },
  });
});

test.each([
  ['an answer that is not JSON', () => new Response('<html>', { status: 503 }), 503],
  ['JSON without a code', () => json(429, { message: 'Too Many Requests' }), 429],
  ['a page instead of JSON', () => new Response('<html>', { status: 200 }), 200],
  ['no connection', () => Promise.reject(new TypeError('Failed to fetch')), 0],
])('%s is an error without a code', async (_name, answer, status) => {
  fakeApi(answer);
  await expect(callApi('/videos')).rejects.toMatchObject({ name: 'ApiError', status, code: null });
});
