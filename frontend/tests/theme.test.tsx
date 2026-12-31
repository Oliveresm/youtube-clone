import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, expect, test, vi } from 'vitest';
import { ThemeButton } from '../src/layout/ThemeButton';

const themeScript = readFileSync(resolve(import.meta.dirname, '../public/theme.js'), 'utf8');

/** What the browser does when it opens the page. */
function loadPage() {
  delete document.documentElement.dataset.theme;
  new Function(themeScript)();
  return render(<ThemeButton />);
}

const currentTheme = () => document.documentElement.dataset.theme;

afterEach(() => vi.restoreAllMocks());

test('starts light', () => {
  loadPage();
  expect(currentTheme()).toBe('light');
});

test('changes with the button and is remembered after a reload', async () => {
  const user = userEvent.setup();
  const page = loadPage();
  await user.click(screen.getByRole('button', { name: 'Usar tema oscuro' }));
  expect(currentTheme()).toBe('dark');

  page.unmount();
  loadPage();
  expect(currentTheme()).toBe('dark');

  await user.click(screen.getByRole('button', { name: 'Usar tema claro' }));
  expect(currentTheme()).toBe('light');
});

test('an unknown saved value means light', () => {
  localStorage.setItem('theme', 'blue');
  loadPage();
  expect(currentTheme()).toBe('light');
});

test('works when the browser blocks localStorage', async () => {
  const blocked = () => {
    throw new DOMException('blocked', 'SecurityError');
  };
  vi.spyOn(Storage.prototype, 'getItem').mockImplementation(blocked);
  const save = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(blocked);
  loadPage();
  expect(currentTheme()).toBe('light');

  await userEvent.click(screen.getByRole('button', { name: 'Usar tema oscuro' }));
  expect(save).toHaveBeenCalled();
  expect(currentTheme()).toBe('dark');
});
