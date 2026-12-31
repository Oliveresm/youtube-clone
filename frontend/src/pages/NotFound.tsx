import { Link } from 'react-router';
import { text } from '../text';
import styles from './NotFound.module.css';

export function NotFound() {
  return (
    <>
      <h1>{text.notFound}</h1>
      <Link to="/" className={styles.link}>
        {text.goHome}
      </Link>
    </>
  );
}
