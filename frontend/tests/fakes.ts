import { FirebaseError } from 'firebase/app';
import { vi } from 'vitest';

// Replaces `firebase/auth`. It must not import the site, which imports `firebase/auth`:
// vi.mock('firebase/auth', async () => (await import('./fakes')).firebaseAuth)

interface FakeUser {
  uid: string;
  displayName: string | null;
  photoURL: string | null;
  getIdToken: ReturnType<typeof vi.fn<(refresh?: boolean) => Promise<string>>>;
}

let listeners: ((user: FakeUser | null) => void)[] = [];
const auth = {
  currentUser: null as FakeUser | null,
  authStateReady: () => Promise.resolve(),
};

function setUser(user: FakeUser | null) {
  auth.currentUser = user;
  listeners.forEach((listener) => listener(user));
}

export const signInWithPopup = vi.fn<() => Promise<void>>();
export const signOut = vi.fn(async () => setUser(null));

export const firebaseAuth = {
  getAuth: () => auth,
  GoogleAuthProvider: class {},
  onAuthStateChanged: (_auth: unknown, listener: (user: FakeUser | null) => void) => {
    listeners.push(listener);
    void Promise.resolve().then(() => listeners.includes(listener) && listener(auth.currentUser));
    return () => {
      listeners = listeners.filter((other) => other !== listener);
    };
  },
  signInWithPopup,
  signOut,
};

/** Every call returns a different token, so a stored copy would be noticed. */
export function fakeUser(uid = 'ana', displayName = 'Ana'): FakeUser {
  let count = 0;
  return { uid, displayName, photoURL: null, getIdToken: vi.fn(async () => `${uid}-token-${++count}`) };
}

export const authError = (code: string) => new FirebaseError(code, code);

export function resetFirebase(user: FakeUser | null = null) {
  auth.currentUser = user;
  signOut.mockClear();
  signInWithPopup.mockReset();
}

export function signsInAs(user: FakeUser) {
  signInWithPopup.mockImplementation(async () => setUser(user));
}

export const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });

export const problem = (status: number, code: string) => json(status, { status, code });

export const me = (changes = {}) => ({
  id: '1',
  displayName: 'Ana',
  avatarUrl: null,
  isAdmin: false,
  uploads: {
    allowed: true,
    slotsUsed: 0,
    slotsMax: 3,
    maxDurationSeconds: 900,
    maxFileBytes: 1073741824,
  },
  ...changes,
});

export function fakeApi(answer: (path: string, token: string | null) => Response | Promise<Response>) {
  const fetchFn = vi.fn(async (path: string, init: RequestInit) =>
    answer(path, new Headers(init.headers).get('Authorization')),
  );
  vi.stubGlobal('fetch', fetchFn);
  return fetchFn;
}
