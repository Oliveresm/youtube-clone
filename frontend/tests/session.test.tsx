import { fireEvent, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  authError,
  fakeApi,
  fakeUser,
  json,
  me,
  problem,
  resetFirebase,
  signInWithPopup,
  signsInAs,
} from './fakes';
import { openSite } from './openSite';

vi.mock('firebase/auth', async () => (await import('./fakes')).firebaseAuth);

beforeEach(() => resetFirebase());
afterEach(() => vi.unstubAllGlobals());

const title = (name: string) => screen.findByRole('heading', { level: 1, name });
const signInButton = () => screen.findByRole('button', { name: 'Iniciar sesión' });
const menuButton = (name = 'Menú de Ana') => screen.findByRole('button', { name });
const GENERAL = 'Algo salió mal. Intenta de nuevo';

test('a private page asks for the sign-in and then continues', async () => {
  const api = fakeApi(() => json(200, me()));
  signsInAs(fakeUser());
  openSite('/my-videos');
  await title('Inicia sesión para ver esta página');
  expect(api).not.toHaveBeenCalled();

  await userEvent.click(screen.getAllByRole('button', { name: 'Iniciar sesión' })[1]!);
  await title('Mis videos');
  expect(await menuButton()).toBeInTheDocument();
});

test('a private page shows the error of the API and retries', async () => {
  resetFirebase(fakeUser());
  let on = false;
  const api = fakeApi(() => (on ? json(200, me()) : new Response('', { status: 502 })));
  openSite('/upload');
  expect(await screen.findByText(GENERAL)).toBeInTheDocument();
  // The header and the page share one request, and showing the error does not send another
  await new Promise((resolve) => setTimeout(resolve, 50));
  expect(api).toHaveBeenCalledTimes(1);
  // Signing out works with the API off
  expect(await menuButton()).toBeInTheDocument();

  on = true;
  await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
  await title('Subir video');
});

test('/admin does not exist for a visitor or a normal user', async () => {
  const api = fakeApi(() => json(200, me()));
  const page = openSite('/admin');
  await title('Página no encontrada');
  expect(api).not.toHaveBeenCalled();
  page.unmount();

  resetFirebase(fakeUser());
  openSite('/admin');
  await title('Página no encontrada');
  expect(api.mock.calls.map(([path]) => path)).toEqual(['/api/me']);
});

test('/admin does not exist for an account without a verified email', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => problem(403, 'EMAIL_NOT_VERIFIED'));
  openSite('/admin');
  await title('Página no encontrada');
});

test('/admin shows the general error when the API is off', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => new Response('', { status: 502 }));
  openSite('/admin');
  expect(await screen.findByText(GENERAL)).toBeInTheDocument();
});

test('the admin sees "Administración" in the menu, and it opens the page', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => json(200, me({ isAdmin: true })));
  openSite('/');
  await userEvent.click(await menuButton());
  await userEvent.click(await screen.findByRole('link', { name: 'Administración' }));
  await title('Administración');
  expect(screen.queryByRole('link', { name: 'Mis videos' })).not.toBeInTheDocument();
});

test('a normal user has the menu without "Administración"', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => json(200, me()));
  openSite('/my-videos');
  await title('Mis videos');
  await userEvent.click(await menuButton());
  expect(screen.getAllByRole('link').map((link) => link.textContent)).toEqual([
    'YouTube Clone',
    'Subir video',
    'Mis videos',
  ]);
});

test('the menu works with the keyboard and closes with Escape or a click outside', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => json(200, me()));
  openSite('/');
  const button = await menuButton();
  const user = userEvent.setup();
  button.focus();
  await user.keyboard('{Enter}');
  expect(button).toHaveAttribute('aria-expanded', 'true');
  await user.tab();
  expect(screen.getByRole('link', { name: 'Subir video' })).toHaveFocus();
  await user.keyboard('{Escape}');
  expect(button).toHaveAttribute('aria-expanded', 'false');
  expect(button).toHaveFocus();

  await user.click(button);
  await user.click(screen.getByRole('contentinfo'));
  expect(button).toHaveAttribute('aria-expanded', 'false');
});

test('signing out goes back to a visitor', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => json(200, me()));
  openSite('/my-videos');
  await title('Mis videos');
  await userEvent.click(await menuButton());
  await userEvent.click(screen.getByRole('button', { name: 'Cerrar sesión' }));
  await title('Inicia sesión para ver esta página');
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

test('another account does not see data of the previous one', async () => {
  resetFirebase(fakeUser());
  let finish = (_answer: Response) => {};
  fakeApi((_path, token) =>
    token!.includes('ana')
      ? json(200, me({ isAdmin: true }))
      : new Promise<Response>((resolve) => (finish = resolve)),
  );
  openSite('/admin');
  await title('Administración');
  await userEvent.click(await menuButton());
  await userEvent.click(screen.getByRole('button', { name: 'Cerrar sesión' }));

  signsInAs(fakeUser('luis', 'Luis'));
  await userEvent.click(await signInButton());
  await menuButton('Menú de Luis');
  expect(await screen.findByText('Cargando…')).toBeInTheDocument();
  expect(screen.queryByRole('heading', { name: 'Administración' })).not.toBeInTheDocument();
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
  finish(json(200, me()));
  await title('Página no encontrada');
});

test.each(['auth/popup-closed-by-user', 'auth/cancelled-popup-request', 'auth/user-cancelled'])(
  '%s shows no error',
  async (code) => {
    signInWithPopup.mockRejectedValue(authError(code));
    openSite('/');
    await userEvent.click(await signInButton());
    expect(signInWithPopup).toHaveBeenCalledOnce();
    expect(await signInButton()).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  },
);

test('a blocked window explains what to do, and the notice can be closed', async () => {
  signInWithPopup.mockRejectedValue(authError('auth/popup-blocked'));
  openSite('/');
  await userEvent.click(await signInButton());
  expect(await screen.findByRole('alert')).toHaveTextContent(
    'El navegador bloqueó la ventana de Google. Permite las ventanas emergentes e intenta de nuevo',
  );
  await userEvent.click(screen.getByRole('button', { name: 'Cerrar' }));
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

test('any other failure of the sign-in shows the general text and retries', async () => {
  fakeApi(() => json(200, me()));
  signInWithPopup.mockRejectedValue(authError('auth/network-request-failed'));
  openSite('/');
  await userEvent.click(await signInButton());
  expect(await screen.findByRole('alert')).toHaveTextContent(GENERAL);

  signsInAs(fakeUser());
  await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
  await menuButton();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

test('a session that the API rejects twice ends with a notice', async () => {
  resetFirebase(fakeUser());
  fakeApi(() => problem(401, 'UNAUTHENTICATED'));
  openSite('/my-videos');
  await title('Inicia sesión para ver esta página');
  expect(screen.getByRole('alert')).toHaveTextContent('Tu sesión terminó. Vuelve a iniciar sesión');
});

test('an avatar that does not load is replaced by the initial', async () => {
  resetFirebase({ ...fakeUser(), photoURL: 'https://example.com/ana.png' });
  fakeApi(() => json(200, me()));
  openSite('/');
  const button = await menuButton();
  const image = button.querySelector('img')!;
  expect(image).toHaveAttribute('referrerpolicy', 'no-referrer');
  fireEvent.error(image);
  expect(button).toHaveTextContent('A');
});

test('without the Firebase values, the button explains it', async () => {
  vi.stubEnv('VITE_FIREBASE_API_KEY', '');
  vi.stubEnv('VITE_FIREBASE_AUTH_DOMAIN', '');
  vi.resetModules();
  try {
    const { openSite: openSiteAgain } = await import('./openSite');
    openSiteAgain('/');
    await userEvent.click(await signInButton());
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'El inicio de sesión no está configurado en esta copia del sitio',
    );
  } finally {
    vi.unstubAllEnvs();
    vi.resetModules();
  }
});
