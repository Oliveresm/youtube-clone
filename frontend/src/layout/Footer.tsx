import { text } from '../text';
import styles from './Footer.module.css';

export function Footer() {
  return <footer className={styles.footer}>{text.footer}</footer>;
}
