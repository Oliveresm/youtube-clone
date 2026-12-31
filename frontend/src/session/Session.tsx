import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createContext, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { onSessionExpired } from '../api/client';
import {
  endSession,
  firebaseErrorCode,
  signInConfigured,
  signInWithGoogle,
  watchUser,
  type SessionUser,
} from './firebase';

export type Notice = 'notConfigured' | 'popupBlocked' | 'sessionEnded' | 'signInFailed';

interface Session {
  /** Undefined until Firebase has recovered the saved session; null for a visitor. */
  user: SessionUser | null | undefined;
  notice: Notice | null;
  signIn: () => Promise<void>;
  signOut: () => Promise<void>;
  closeNotice: () => void;
}

const SessionContext = createContext<Session | null>(null);

// The user closed the window, or opened a second one: nothing to say
const CANCELLED = ['auth/popup-closed-by-user', 'auth/cancelled-popup-request', 'auth/user-cancelled'];

function newQueryClient() {
  return new QueryClient({
    defaultOptions: {
      // Errors appear at once with their retry button, also without a connection
      queries: { retry: false, networkMode: 'always' },
      mutations: { networkMode: 'always' },
    },
  });
}

export function SessionProvider({ children }: { children: ReactNode }) {
  const [{ user, account, queryClient }, setState] = useState<{
    user: SessionUser | null | undefined;
    account: number;
    queryClient: QueryClient;
  }>(() => ({ user: undefined, account: 0, queryClient: newQueryClient() }));
  const [notice, setNotice] = useState<Notice | null>(null);

  useEffect(() => onSessionExpired(() => setNotice('sessionEnded')), []);

  useEffect(
    () =>
      watchUser((next) => {
        if (next) setNotice(null);
        setState((previous) =>
          previous.user === undefined || previous.user?.uid === next?.uid
            ? { ...previous, user: next }
            : // Another account starts with an empty cache, so it never sees data of the previous one
              { user: next, account: previous.account + 1, queryClient: newQueryClient() },
        );
      }),
    [],
  );

  const session = useMemo<Session>(
    () => ({
      user,
      notice,
      closeNotice: () => setNotice(null),
      signIn: async () => {
        setNotice(signInConfigured ? null : 'notConfigured');
        try {
          await signInWithGoogle();
        } catch (error) {
          const code = firebaseErrorCode(error) ?? '';
          if (CANCELLED.includes(code)) return;
          setNotice(code === 'auth/popup-blocked' ? 'popupBlocked' : 'signInFailed');
        }
      },
      signOut: endSession,
    }),
    [user, notice],
  );

  return (
    <SessionContext value={session}>
      {/* The key mounts the page again: open queries would keep using the previous cache */}
      <QueryClientProvider key={account} client={queryClient}>
        {children}
      </QueryClientProvider>
    </SessionContext>
  );
}

export function useSession(): Session {
  const session = useContext(SessionContext);
  if (!session) throw new Error('useSession needs SessionProvider');
  return session;
}
