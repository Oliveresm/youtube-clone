import type { RouteObject } from 'react-router';
import { Layout } from './layout/Layout';
import { Admin } from './pages/Admin';
import { Home } from './pages/Home';
import { MyVideos } from './pages/MyVideos';
import { NotFound } from './pages/NotFound';
import { Upload } from './pages/Upload';
import { Watch } from './pages/Watch';
import { RequireAdmin } from './session/RequireAdmin';
import { RequireUser } from './session/RequireUser';

// No route may start with /api or /videos: CloudFront sends those elsewhere
export const routes: RouteObject[] = [
  {
    element: <Layout />,
    children: [
      { path: '/', element: <Home /> },
      { path: '/watch', element: <Watch /> },
      {
        element: <RequireUser />,
        children: [
          { path: '/upload', element: <Upload /> },
          { path: '/my-videos', element: <MyVideos /> },
        ],
      },
      { element: <RequireAdmin />, children: [{ path: '/admin', element: <Admin /> }] },
      { path: '*', element: <NotFound /> },
    ],
  },
];
