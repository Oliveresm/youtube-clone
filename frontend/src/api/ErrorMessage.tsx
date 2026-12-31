import { Link } from 'react-router';
import buttons from '../buttons.module.css';
import { text } from '../text';
import { ApiError } from './client';
import styles from './ErrorMessage.module.css';
import { errorText } from './errorText';
import { useLoadedMe } from './me';

export function ErrorMessage({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  const known = errorText(error, useLoadedMe()?.uploads);
  return (
    <div role="alert" className={styles.message}>
      <p>{known ?? text.generalError}</p>
      {known === null && (
        <button type="button" className={buttons.button} onClick={onRetry}>
          {text.retry}
        </button>
      )}
      {error instanceof ApiError && error.code === 'UPLOAD_IN_PROGRESS' && (
        <Link to="/my-videos" className={styles.link}>
          {text.myVideos}
        </Link>
      )}
    </div>
  );
}
