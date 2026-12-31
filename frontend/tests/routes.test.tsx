import { screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { fakeApi, fakeUser, json, me, resetFirebase } from './fakes';
import { openSite } from './openSite';

vi.mock('firebase/auth', async () => (await import('./fakes')).firebaseAuth);

afterEach(() => vi.unstubAllGlobals());

test.each([
  ['/', 'Inicio'],
  ['/watch?v=1', 'Ver video'],
  ['/upload', 'Subir video'],
  ['/my-videos', 'Mis videos'],
  ['/admin', 'Administración'],
  ['/unknown', 'Página no encontrada'],
  ['/watch/unknown', 'Página no encontrada'],
])('%s shows "%s" with the header and the footer', async (path, title) => {
  // The admin can open every page
  resetFirebase(fakeUser());
  fakeApi(() => json(200, me({ isAdmin: true })));
  openSite(path);

  expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent(title);
  expect(screen.getByRole('link', { name: 'YouTube Clone' })).toHaveAttribute('href', '/');
  expect(screen.getByRole('contentinfo')).toHaveTextContent(
    'Proyecto escolar, sin relación con YouTube',
  );
});
