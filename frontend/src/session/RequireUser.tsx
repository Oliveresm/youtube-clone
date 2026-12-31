import { Outlet } from 'react-router';
import { ErrorMessage } from '../api/ErrorMessage';
import { useMe } from '../api/me';
import buttons from '../buttons.module.css';
import { text } from '../text';
import { useSession } from './Session';

/** Asks for the sign-in in place, and then shows the page. */
export function RequireUser() {
  const { user, signIn } = useSession();
  const me = useMe();

  if (user === null) {
    return (
      <>
        <h1>{text.signInNeeded}</h1>
        <button type="button" className={buttons.primary} onClick={signIn}>
          {text.signIn}
        </button>
      </>
    );
  }
  // A later refresh that fails must not hide a page that is already open
  if (me.data) return <Outlet />;
  if (me.isError) return <ErrorMessage error={me.error} onRetry={me.refetch} />;
  return <p role="status">{text.loading}</p>;
}
