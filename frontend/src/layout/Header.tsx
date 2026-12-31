import { Link } from 'react-router';
import { text } from '../text';
import styles from './Header.module.css';
import { ThemeButton } from './ThemeButton';

export function Header() {
  return (
    <header className={styles.header}>
      <Link to="/" className={styles.name}>
        {text.siteName}
      </Link>
      <ThemeButton />
    </header>
  );
}
