import buttons from '../buttons.module.css';
import { text } from '../text';
import { useSession } from './Session';
import styles from './SessionNotice.module.css';

/** Problems of the sign-in, on any page. */
export function SessionNotice() {
  const { notice, signIn, closeNotice } = useSession();
  if (!notice) return null;
  return (
    <div role="alert" className={styles.notice}>
      <span>{text.sessionNotices[notice]}</span>
      {notice === 'signInFailed' && (
        <button type="button" className={buttons.button} onClick={signIn}>
          {text.retry}
        </button>
      )}
      <button type="button" className={buttons.button} onClick={closeNotice}>
        {text.close}
      </button>
    </div>
  );
}
