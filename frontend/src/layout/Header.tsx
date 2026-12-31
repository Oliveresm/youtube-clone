import { Link } from 'react-router';
import { text } from '../text';
import styles from './Header.module.css';
import { ThemeButton } from './ThemeButton';
import { UserMenu } from './UserMenu';

export function Header() {
  return (
    <header className={styles.header}>
      <Link to="/" className={styles.name}>
        {text.siteName}
      </Link>
      <div className={styles.actions}>
        <ThemeButton />
        <UserMenu />
      </div>
    </header>
  );
}
