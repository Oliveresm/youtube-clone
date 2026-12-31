import { currentUser, endSession, firebaseErrorCode, type SessionUser } from '../session/firebase';

/** `code` is null when there was no answer, or one without the format of docs/api-contract.md section 1. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string | null,
    readonly fieldErrors: Record<string, string> = {},
  ) {
    super(`API error ${status} ${code ?? 'without code'}`);
    this.name = 'ApiError';
  }
}

interface Options {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  signal?: AbortSignal;
}

// Firebase answers these when the session is no longer valid. Any other failure can be temporary
const SESSION_ENDED = [
  'auth/user-token-expired',
  'auth/user-disabled',
  'auth/user-not-found',
  'auth/invalid-user-token',
];

let notifySessionExpired = () => {};

export function onSessionExpired(listener: () => void): () => void {
  notifySessionExpired = listener;
  return () => {
    notifySessionExpired = () => {};
  };
}

/** Calls the API. `path` goes after /api, so the token cannot travel to any other place. */
export async function callApi<T = void>(path: `/${string}`, options: Options = {}): Promise<T> {
  const user = await currentUser();
  let response = await send(path, options, user && (await getToken(user, false)));
  if (response.status === 401 && user) {
    response = await send(path, options, await getToken(user, true));
    if (response.status === 401) {
      await expire(user);
    }
  }
  return read<T>(response);
}

async function getToken(user: SessionUser, refresh: boolean): Promise<string> {
  try {
    return await user.getIdToken(refresh);
  } catch (error) {
    if (SESSION_ENDED.includes(firebaseErrorCode(error) ?? '')) {
      await expire(user);
      throw new ApiError(401, 'UNAUTHENTICATED');
    }
    throw new ApiError(0, null);
  }
}

async function expire(user: SessionUser) {
  const current = await currentUser();
  // Another account may have signed in while this request was on its way
  if (current && current.uid !== user.uid) return;
  notifySessionExpired();
  await endSession();
}

async function send(path: string, { method = 'GET', body, signal }: Options, token: string | null) {
  const headers = new Headers();
  if (token) headers.set('Authorization', `Bearer ${token}`);
  if (body !== undefined) headers.set('Content-Type', 'application/json');
  try {
    return await fetch(`/api${path}`, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      signal,
    });
  } catch (error) {
    if (signal?.aborted) throw error;
    throw new ApiError(0, null);
  }
}

async function read<T>(response: Response): Promise<T> {
  if (response.status === 204) return undefined as T;
  let body;
  try {
    body = await response.json();
  } catch {
    // API Gateway and the development proxy can answer without JSON
    throw new ApiError(response.status, null);
  }
  if (!response.ok) {
    throw new ApiError(
      response.status,
      typeof body?.code === 'string' ? body.code : null,
      body?.fieldErrors ?? {},
    );
  }
  return body as T;
}
