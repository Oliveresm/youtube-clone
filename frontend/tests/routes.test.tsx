import { render, screen } from '@testing-library/react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { expect, test } from 'vitest';
import { routes } from '../src/routes';

test.each([
  ['/', 'Inicio'],
  ['/watch?v=1', 'Ver video'],
  ['/upload', 'Subir video'],
  ['/my-videos', 'Mis videos'],
  ['/admin', 'Administración'],
  ['/unknown', 'Página no encontrada'],
  ['/watch/unknown', 'Página no encontrada'],
])('%s shows "%s" with the header and the footer', async (path, title) => {
  render(<RouterProvider router={createMemoryRouter(routes, { initialEntries: [path] })} />);

  expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent(title);
  expect(screen.getByRole('link', { name: 'YouTube Clone' })).toHaveAttribute('href', '/');
  expect(screen.getByRole('contentinfo')).toHaveTextContent(
    'Proyecto escolar, sin relación con YouTube',
  );
});
