import { Outlet } from 'react-router';
import { SessionNotice } from '../session/SessionNotice';
import { Footer } from './Footer';
import { Header } from './Header';
import styles from './Layout.module.css';

export function Layout() {
  return (
    <div className={styles.layout}>
      <Header />
      <SessionNotice />
      <main className={styles.main}>
        <Outlet />
      </main>
      <Footer />
    </div>
  );
}
