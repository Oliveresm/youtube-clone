import type { RouteObject } from 'react-router';
import { Layout } from './layout/Layout';
import { Admin } from './pages/Admin';
import { Home } from './pages/Home';
import { MyVideos } from './pages/MyVideos';
import { NotFound } from './pages/NotFound';
import { Upload } from './pages/Upload';
import { Watch } from './pages/Watch';

// No route may start with /api or /videos: CloudFront sends those elsewhere
export const routes: RouteObject[] = [
  {
    element: <Layout />,
    children: [
      { path: '/', element: <Home /> },
      { path: '/watch', element: <Watch /> },
      { path: '/upload', element: <Upload /> },
      { path: '/my-videos', element: <MyVideos /> },
      { path: '/admin', element: <Admin /> },
      { path: '*', element: <NotFound /> },
    ],
  },
];
