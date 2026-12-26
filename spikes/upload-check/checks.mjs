// The cases sent to S3 and how each answer is read. No page code here, so it can be tested without AWS.

export const DEADLINE = 'x-amz-meta-upload-deadline';
export const MAX_DURATION = 'x-amz-meta-max-duration-seconds';

const SECRET_FIELDS = ['policy', 'x-amz-signature', 'x-amz-credential', 'x-amz-security-token'];

/** One change per case, so a rejection can only come from that change. The valid upload goes last. */
export function buildCases(fields, video) {
  for (const name of ['key', DEADLINE, MAX_DURATION]) {
    if (!fields[name]) {
      throw new Error(`El permiso no incluye el campo ${name}.`);
    }
  }
  const small = new Blob([new Uint8Array(1024)], { type: 'video/mp4' });
  const change = (name, value) => ({ ...fields, [name]: value });
  const omit = (name) => Object.fromEntries(Object.entries(fields).filter(([field]) => field !== name));
  const byPolicy = (title, field, changed) => ({
    title,
    fields: changed,
    file: small,
    field,
    expected: `403 AccessDenied por ${field}`,
  });

  return [
    byPolicy(`${DEADLINE} cambiado`, DEADLINE, change(DEADLINE, String(Number(fields[DEADLINE]) + 3600))),
    byPolicy(`${DEADLINE} omitido`, DEADLINE, omit(DEADLINE)),
    byPolicy(
      `${MAX_DURATION} cambiado`,
      MAX_DURATION,
      change(MAX_DURATION, String(Number(fields[MAX_DURATION]) + 1)),
    ),
    byPolicy(`${MAX_DURATION} omitido`, MAX_DURATION, omit(MAX_DURATION)),
    // Still inside raw/, where the role of the API can write: only the policy can reject it
    byPolicy('Otra key', 'key', change('key', `raw/${crypto.randomUUID()}.mp4`)),
    {
      title: 'Archivo vacío',
      fields,
      file: new Blob([], { type: 'video/mp4' }),
      code: 'EntityTooSmall',
      expected: '400 EntityTooSmall',
    },
    { title: 'Subida válida', fields, file: video, valid: true, expected: '201 con la misma key' },
  ];
}

/** Returns { outcome, detail }. Outcomes: ok, unexpected, accepted, network, cors. */
export async function runCase(testCase, url, signedFields, fetchFn = fetch) {
  const form = new FormData();
  for (const [name, value] of Object.entries(testCase.fields)) {
    form.append(name, value);
  }
  form.append('file', testCase.file, 'video.mp4'); // S3 ignores every field after the file

  let status;
  let body;
  try {
    const response = await fetchFn(url, { method: 'POST', body: form });
    status = response.status;
    body = await response.text();
  } catch {
    return noAnswer(url, fetchFn);
  }
  return classify(testCase, status, body, signedFields);
}

function classify(testCase, status, body, signedFields) {
  const code = tag(body, 'Code');
  const message = redact(tag(body, 'Message'), signedFields);
  const detail = [`HTTP ${status}`, code, message].filter(Boolean).join(' · ');

  if (status >= 200 && status < 300) {
    if (!testCase.valid) {
      return { outcome: 'accepted', detail: `${detail} · guardado en ${testCase.fields.key}` };
    }
    const key = tag(body, 'Key');
    const correct = status === 201 && key === testCase.fields.key;
    return { outcome: correct ? 'ok' : 'unexpected', detail: `${detail} · key ${key || 'desconocida'}` };
  }

  let expected = false;
  if (testCase.field) {
    // A 403 alone is not enough: an expired permission or a role without access give one too
    expected =
      status === 403 &&
      code === 'AccessDenied' &&
      message.includes('Policy Condition failed') &&
      message.toLowerCase().includes(`"$${testCase.field}"`);
  } else if (testCase.code) {
    expected = status === 400 && code === testCase.code;
  }
  return { outcome: expected ? 'ok' : 'unexpected', detail };
}

/** The browser reports a network failure and a CORS block with the same error. This request uploads nothing. */
async function noAnswer(url, fetchFn) {
  try {
    await fetchFn(url, { method: 'GET', mode: 'no-cors', cache: 'no-store' });
    return {
      outcome: 'cors',
      detail: 'S3 está accesible, pero el navegador no pudo leer su respuesta. No se sabe si aceptó el archivo.',
    };
  } catch {
    return { outcome: 'network', detail: 'No se pudo conectar con S3.' };
  }
}

function tag(xml, name) {
  const text = xml.match(new RegExp(`<${name}>([\\s\\S]*?)</${name}>`))?.[1] ?? '';
  return text
    .replaceAll('&quot;', '"')
    .replaceAll('&#34;', '"')
    .replaceAll('&apos;', "'")
    .replaceAll('&lt;', '<')
    .replaceAll('&gt;', '>')
    .replaceAll('&amp;', '&');
}

function redact(text, signedFields) {
  const accessKeyId = signedFields['x-amz-credential']?.split('/')[0];
  return [...SECRET_FIELDS.map((name) => signedFields[name]), accessKeyId]
    .filter(Boolean)
    .reduce((clean, secret) => clean.replaceAll(secret, '[oculto]'), text);
}
