import { useEffect, useRef, useState } from 'react';
import { Link, useLocation } from 'react-router';
import { useMe } from '../api/me';
import buttons from '../buttons.module.css';
import type { SessionUser } from '../session/firebase';
import { useSession } from '../session/Session';
import { text } from '../text';
import styles from './UserMenu.module.css';

export function UserMenu() {
  const { user, signIn } = useSession();
  if (user === undefined) return null;
  if (user === null) {
    return (
      <button type="button" className={buttons.primary} onClick={signIn}>
        {text.signIn}
      </button>
    );
  }
  return <Menu key={user.uid} user={user} />;
}

function Menu({ user }: { user: SessionUser }) {
  const { signOut } = useSession();
  const isAdmin = useMe().data?.isAdmin === true;
  const { key: page } = useLocation();
  // Open only on the page where it was opened, so any navigation closes it
  const [openOn, setOpenOn] = useState<string | null>(null);
  const open = openOn === page;
  const container = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) return;
    const close = () => setOpenOn(null);
    const onPointerDown = (event: PointerEvent) => {
      if (!container.current?.contains(event.target as Node)) close();
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      close();
      button.current?.focus();
    };
    document.addEventListener('pointerdown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('pointerdown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  return (
    <div ref={container} className={styles.container}>
      <button
        ref={button}
        type="button"
        className={styles.avatar}
        aria-label={text.userMenu(user.displayName ?? '')}
        aria-expanded={open}
        onClick={() => setOpenOn(open ? null : page)}
      >
        <Avatar user={user} />
      </button>
      {open && (
        <div className={styles.menu}>
          <Link to="/upload">{text.upload}</Link>
          <Link to="/my-videos">{text.myVideos}</Link>
          {isAdmin && <Link to="/admin">{text.admin}</Link>}
          <button type="button" onClick={signOut}>
            {text.signOut}
          </button>
        </div>
      )}
    </div>
  );
}

function Avatar({ user }: { user: SessionUser }) {
  const [failed, setFailed] = useState(false);
  if (!user.photoURL || failed) {
    return <span aria-hidden="true">{(user.displayName?.trim() || '?').charAt(0).toUpperCase()}</span>;
  }
  // Google can reject its avatars when the request says which site shows them
  return <img src={user.photoURL} alt="" referrerPolicy="no-referrer" onError={() => setFailed(true)} />;
}
