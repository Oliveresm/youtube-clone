const NAMES = ['VITE_FIREBASE_API_KEY', 'VITE_FIREBASE_AUTH_DOMAIN'] as const;

/** Returns false if the sign-in is not configured. Half a configuration or a placeholder is an error. */
export function checkFirebaseEnv(env: Record<string, string | undefined>, required: boolean): boolean {
  const values = NAMES.map((name) => (env[name] ?? '').trim());
  if (!required && values.every((value) => value === '')) {
    return false;
  }
  const wrong = NAMES.filter((_, index) => !/^[^<>\s"',/:]+$/.test(values[index]!));
  if (wrong.length > 0) {
    throw new Error(
      `${wrong.join(' and ')}: missing or not valid. Write the values of your Firebase web app, ` +
        'without quotes or https:// (docs/setup.md, section 5).',
    );
  }
  return true;
}
