import { text } from '../text';
import { ApiError } from './client';
import type { Me } from './me';

const number = new Intl.NumberFormat('es', { maximumFractionDigits: 1 });

/**
 * Text of docs/frontend-spec.md section 4, or null for the general one. VALIDATION_FAILED has none:
 * each form shows `fieldErrors` next to its fields.
 */
export function errorText(error: unknown, uploads?: Me['uploads']): string | null {
  const code = error instanceof ApiError ? error.code : null;
  if (code === 'VIDEO_TOO_LONG' && uploads) {
    return text.overLimit(`${number.format(uploads.maxDurationSeconds / 60)} minutos`);
  }
  if (code === 'FILE_TOO_LARGE' && uploads) {
    return text.overLimit(`${number.format(uploads.maxFileBytes / 1024 ** 3)} GB`);
  }
  return code !== null && Object.hasOwn(text.errors, code)
    ? text.errors[code as keyof typeof text.errors]
    : null;
}
