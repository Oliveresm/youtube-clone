import { render } from '@testing-library/react';
import { createMemoryRouter } from 'react-router';
import { RouterProvider } from 'react-router/dom';
import { routes } from '../src/routes';
import { SessionProvider } from '../src/session/Session';

export function openSite(path: string) {
  return render(
    <SessionProvider>
      <RouterProvider router={createMemoryRouter(routes, { initialEntries: [path] })} />
    </SessionProvider>,
  );
}
