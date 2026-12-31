import { skipToken, useQuery } from '@tanstack/react-query';
import { useSession } from '../session/Session';
import { callApi } from './client';

/** docs/api-contract.md section 5. */
export interface Me {
  id: string;
  displayName: string;
  avatarUrl: string | null;
  isAdmin: boolean;
  uploads: {
    allowed: boolean;
    slotsUsed: number;
    slotsMax: number | null;
    maxDurationSeconds: number;
    maxFileBytes: number;
  };
}

export function useMe() {
  const { user } = useSession();
  return useQuery({
    queryKey: ['me'],
    queryFn: ({ signal }) => callApi<Me>('/me', { signal }),
    enabled: Boolean(user),
  });
}

/** What useMe already loaded. An error message must not ask again: it would replace itself in a loop. */
export function useLoadedMe(): Me | undefined {
  return useQuery<Me>({ queryKey: ['me'], queryFn: skipToken }).data;
}
