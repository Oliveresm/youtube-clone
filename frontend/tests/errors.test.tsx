import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { ApiError } from '../src/api/client';
import { ErrorMessage } from '../src/api/ErrorMessage';
import { useMe } from '../src/api/me';
import { SessionProvider } from '../src/session/Session';
import { fakeApi, fakeUser, json, me, resetFirebase } from './fakes';

vi.mock('firebase/auth', async () => (await import('./fakes')).firebaseAuth);

beforeEach(() => {
  resetFirebase(fakeUser());
  fakeApi(() => json(200, me()));
});
afterEach(() => vi.unstubAllGlobals());

const GENERAL = 'Algo salió mal. Intenta de nuevo';

/** Loads the limits, as the header does. */
function LoadMe() {
  useMe();
  return null;
}

function show(error: unknown, onRetry = () => {}) {
  render(
    <SessionProvider>
      <LoadMe />
      <MemoryRouter>
        <ErrorMessage error={error} onRetry={onRetry} />
      </MemoryRouter>
    </SessionProvider>,
  );
}

test.each([
  ['UNAUTHENTICATED', 'Tu sesión terminó. Vuelve a iniciar sesión'],
  ['EMAIL_NOT_VERIFIED', 'Tu cuenta de Google no tiene el correo verificado'],
  ['UPLOADS_DISABLED', 'Las subidas están desactivadas por ahora'],
  ['UPLOAD_NOT_ALLOWED', 'Tu cuenta no puede subir videos'],
  ['UPLOAD_IN_PROGRESS', 'Ya tienes una subida sin terminar'],
  ['UPLOAD_WINDOW_CLOSED', 'Se acabó el tiempo para reintentar esta subida'],
  ['UPLOAD_SLOTS_EXHAUSTED', 'Ya usaste todas tus subidas'],
  ['DEMO_LIMIT_REACHED', 'La demo llegó a su límite de videos. Intenta más tarde'],
  ['VIDEO_TOO_LONG', 'El video supera el límite de 15 minutos'],
  ['FILE_TOO_LARGE', 'El video supera el límite de 1 GB'],
  ['VIDEO_NOT_FINISHED', 'Espera a que el video termine de procesarse para borrarlo'],
  ['VIDEO_NOT_READY', 'Este video cambió de estado. Actualiza la página'],
  ['MODERATION_FINAL', 'Este video cambió de estado. Actualiza la página'],
])('%s shows its text', async (code, expected) => {
  show(new ApiError(400, code));
  expect(await screen.findByText(expected)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Reintentar' })).not.toBeInTheDocument();
});

test('an unfinished upload links to its page', () => {
  show(new ApiError(409, 'UPLOAD_IN_PROGRESS'));
  expect(screen.getByRole('link', { name: 'Mis videos' })).toHaveAttribute('href', '/my-videos');
});

test.each([
  ['an unknown code', new ApiError(500, 'SOMETHING_NEW')],
  ['the name of an object method', new ApiError(500, 'toString')],
  ['no code', new ApiError(503, null)],
  ['any other error', new Error('internal detail')],
])('%s shows the general text and retries', async (_name, error) => {
  const retry = vi.fn();
  show(error, retry);
  expect(screen.getByRole('alert')).toHaveTextContent(GENERAL);
  await userEvent.click(screen.getByRole('button', { name: 'Reintentar' }));
  expect(retry).toHaveBeenCalledOnce();
});
