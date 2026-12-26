// Local server for the signed POST check of T4.5. How to use it: docs/setup.md section 5.
//
// The API has no CORS, so the page calls /api here and this server forwards it to API Gateway.
// Uploads go straight from the browser to S3. Nothing that passes through here is logged.
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { parseEnv } from 'node:util';

const PORT = 5173; // The only local origin that the CORS of the raw bucket allows
const HOST = `localhost:${PORT}`;
const API_TIMEOUT_MS = 35_000;

function fail(message) {
  console.error(message);
  process.exit(1);
}

function readApiUrl(value) {
  const url = (value ?? '').trim().replace(/\/$/, '');
  // Strict on purpose: the Firebase token is sent to this address
  if (!/^https:\/\/[a-z0-9]+\.execute-api\.us-east-1\.amazonaws\.com$/.test(url)) {
    fail(
      'Usage: node server.mjs <api_base_url>\n' +
        'The address must look like https://<id>.execute-api.us-east-1.amazonaws.com, without /api.',
    );
  }
  return url;
}

function readFirebaseConfig() {
  let env;
  try {
    env = parseEnv(readFileSync(new URL('.env', import.meta.url), 'utf8'));
  } catch {
    fail('Cannot read spikes/upload-check/.env. Copy .env.example to .env and fill it in.');
  }
  const read = (name) => {
    const value = (env[name] ?? '').trim();
    if (!value || /[<>\s",]/.test(value)) {
      fail(`${name} is missing or not valid in spikes/upload-check/.env.`);
    }
    return value;
  };
  return { apiKey: read('FIREBASE_API_KEY'), authDomain: read('FIREBASE_AUTH_DOMAIN') };
}

const apiUrl = readApiUrl(process.argv[2]);
const firebaseConfig = readFirebaseConfig();

// Only these paths are served, never the whole folder
const pages = {
  '/': ['text/html; charset=utf-8', readFileSync(new URL('index.html', import.meta.url))],
  '/checks.mjs': ['text/javascript; charset=utf-8', readFileSync(new URL('checks.mjs', import.meta.url))],
  '/firebase-config.json': ['application/json', JSON.stringify(firebaseConfig)],
};

function send(response, status, contentType, body) {
  response.writeHead(status, { 'Content-Type': contentType, 'Cache-Control': 'no-store' });
  response.end(body);
}

async function forward(request, response) {
  const chunks = [];
  for await (const chunk of request) {
    chunks.push(chunk);
  }
  const headers = {};
  for (const name of ['authorization', 'content-type', 'accept']) {
    if (request.headers[name]) {
      headers[name] = request.headers[name];
    }
  }
  try {
    const answer = await fetch(apiUrl + request.url, {
      method: request.method,
      headers,
      body: chunks.length > 0 ? Buffer.concat(chunks) : undefined,
      redirect: 'manual',
      signal: AbortSignal.timeout(API_TIMEOUT_MS),
    });
    const body = Buffer.from(await answer.arrayBuffer());
    send(response, answer.status, answer.headers.get('content-type') ?? 'text/plain', body);
  } catch {
    send(response, 502, 'application/json', JSON.stringify({ detail: 'El servidor local no obtuvo respuesta de la API.' }));
  }
}

const server = createServer((request, response) => {
  // Rejects other sites that point their own domain at this computer
  if (request.headers.host !== HOST) {
    return send(response, 403, 'text/plain', `Open http://${HOST}`);
  }
  const path = request.url.split('?')[0];
  if (path === '/api' || path.startsWith('/api/')) {
    return forward(request, response).catch(() => response.destroy());
  }
  if (request.method === 'GET' && Object.hasOwn(pages, path)) {
    return send(response, 200, ...pages[path]);
  }
  return send(response, 404, 'text/plain', 'Not found');
});

server.on('error', (error) =>
  fail(error.code === 'EADDRINUSE' ? `Port ${PORT} is in use. Close the other program.` : error.message),
);
server.listen(PORT, 'localhost', () => console.log(`Open http://${HOST} (Ctrl+C to stop)`));
