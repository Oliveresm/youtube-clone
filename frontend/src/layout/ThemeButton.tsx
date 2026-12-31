import { useState } from 'react';
import { text } from '../text';
import styles from './ThemeButton.module.css';

export function ThemeButton() {
  // public/theme.js has already applied the saved theme
  const [dark, setDark] = useState(() => document.documentElement.dataset.theme === 'dark');

  function toggle() {
    const theme = dark ? 'light' : 'dark';
    document.documentElement.dataset.theme = theme;
    try {
      localStorage.setItem('theme', theme);
    } catch {
      // The browser blocks localStorage: the choice lasts until a reload
    }
    setDark(!dark);
  }

  return (
    <button type="button" className={styles.button} onClick={toggle}>
      {dark ? text.useLightTheme : text.useDarkTheme}
    </button>
  );
}
