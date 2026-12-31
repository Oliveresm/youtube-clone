import { Outlet } from 'react-router';
import { ApiError } from '../api/client';
import { ErrorMessage } from '../api/ErrorMessage';
import { useMe } from '../api/me';
import { NotFound } from '../pages/NotFound';
import { text } from '../text';
import { useSession } from './Session';

/** Hides the page from everyone else. The real protection is the API. */
export function RequireAdmin() {
  const { user } = useSession();
  const me = useMe();

  if (user === null) return <NotFound />;
  if (me.data) return me.data.isAdmin ? <Outlet /> : <NotFound />;
  if (me.error instanceof ApiError && me.error.code === 'EMAIL_NOT_VERIFIED') return <NotFound />;
  if (me.isError) return <ErrorMessage error={me.error} onRetry={me.refetch} />;
  return <p role="status">{text.loading}</p>;
}
