import { FirebaseError, initializeApp } from 'firebase/app';
import {
  getAuth,
  GoogleAuthProvider,
  onAuthStateChanged,
  signInWithPopup,
  signOut,
  type Auth,
  type User,
} from 'firebase/auth';

export type SessionUser = Pick<User, 'uid' | 'displayName' | 'photoURL' | 'getIdToken'>;

const apiKey = import.meta.env.VITE_FIREBASE_API_KEY;
const authDomain = import.meta.env.VITE_FIREBASE_AUTH_DOMAIN;

/** Null when the sign-in is not configured, which only happens in development (vite.config.ts). */
const auth: Auth | null = apiKey && authDomain ? getAuth(initializeApp({ apiKey, authDomain })) : null;

export const signInConfigured = auth !== null;

export function watchUser(onChange: (user: SessionUser | null) => void): () => void {
  if (!auth) {
    onChange(null);
    return () => {};
  }
  return onAuthStateChanged(auth, onChange);
}

/** Waits until Firebase has recovered the saved session. */
export async function currentUser(): Promise<SessionUser | null> {
  await auth?.authStateReady();
  return auth?.currentUser ?? null;
}

export async function signInWithGoogle(): Promise<void> {
  if (auth) await signInWithPopup(auth, new GoogleAuthProvider());
}

export async function endSession(): Promise<void> {
  if (auth) await signOut(auth);
}

export function firebaseErrorCode(error: unknown): string | null {
  return error instanceof FirebaseError ? error.code : null;
}
