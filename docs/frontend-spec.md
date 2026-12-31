# Frontend Specification (D3)

Pages and behavior of the site. Requests, responses and error codes are in `api-contract.md`; limits are in `limits-and-abuse.md`.

## 1. Stack

* React with TypeScript, built with Vite into static files (single-page application).
* React Router (routes), TanStack Query (API calls and polling), Firebase Auth SDK (login), hls.js (playback; Safari plays HLS natively).
* Plain CSS with CSS Modules and variables. No component library.
* Interface text in Spanish, all in one file. Code in English.
* Name: **YouTube Clone**. It does not use YouTube's logo, and the footer says "Proyecto escolar, sin relación con YouTube".

Configuration comes from `VITE_*` variables at build time (Firebase web config). These values are public by design; nothing secret goes in the frontend. Which values to provide: `setup.md`. Without them, the development server starts with a warning and the sign-in button explains that it is not configured; the build stops.

## 2. Pages

| Route | Access | Content |
|---|---|---|
| `/` | Public | Grid of public videos |
| `/watch?v={id}` | Public | Player, title, description, views, owner |
| `/upload` | Signed in | Upload form |
| `/my-videos` | Signed in | Own videos with their state; edit and delete |
| `/admin` | Admin | Moderation queue and the uploads switch |
| Any other | Public | "Página no encontrada" |

Opening a signed-in page without a session shows a sign-in prompt in place and then continues to that page. `/admin` shows "Página no encontrada" to everyone else.

**Header, on every page:** name (goes to `/`), theme button, and "Iniciar sesión" or the avatar with a menu: Subir video, Mis videos, Administración (admin only), Cerrar sesión.

### Home
Responsive grid: 1 column on phones, up to 4 on wide screens. Each card shows the thumbnail with its duration, title, owner, views and relative date. "Cargar más" requests the next page.

### Watch
* 16:9 player with native controls. Vertical videos are centered with bars. Quality is automatic.
* Calls `POST /videos/{id}/views` once, when playback starts.
* The description keeps its line breaks and is always rendered as text, never as HTML.
* The owner and the admin can open a video that is not public; a notice on the page shows its state.

### Upload
1. Shows the remaining uploads and the limits from `GET /me`. If `uploads.allowed` is false or no slots are left, it explains why and hides the form.
2. The user picks an MP4 file. The page reads its duration and size and rejects it here if it exceeds a limit or cannot be read, before using a slot.
3. Title (required) and description.
4. On submit: reserve, then upload straight to S3 with a progress bar (`XMLHttpRequest`, because `fetch` does not report upload progress). Leaving the page during the upload asks for confirmation.
5. When it finishes, goes to `/my-videos`.

If the upload is cut off, the page offers "Reintentar" with the same file. After a reload the browser no longer has the file, so `/my-videos` asks for it again.

### My videos
A list with thumbnail, title, state and actions, and "Cargar más" for the next page. While any video is `UPLOADING` or `PROCESSING`, it refreshes every 10 s, only with the tab visible.

| State | Text | Actions |
|---|---|---|
| `UPLOADING` | Subida sin terminar | Reintentar subida, until `uploadRetryUntil` |
| `UPLOADING`, just sent from this tab | Subida recibida. Esperando confirmación | None |
| `PROCESSING` | Procesando. Puede tardar si hay otros videos en fila | Edit |
| `READY` + `PENDING` | En revisión | Watch, edit, delete |
| `READY` + `APPROVED` | Publicado | Watch, edit, delete |
| `READY` + `REJECTED` | Rechazado por el administrador | Delete |
| `FAILED` | The reason, below | Delete |

| `failureReason` | Text |
|---|---|
| `UPLOAD_EXPIRED` | La subida no se completó. No se usó tu cupo |
| `TOO_LONG` | El video supera la duración máxima |
| `INVALID_VIDEO` | El archivo no es un video válido |
| `TRANSCODE_FAILED`, `STUCK` | No se pudo procesar el video |

"Subida recibida" appears after S3 accepts the file and until the state changes, because the API takes a moment to learn it. A reload forgets it and shows the normal text; sending the same file again is harmless (`worker-contract.md` §4).

Deleting asks for confirmation and warns that the upload slot is not returned.

### Admin
* One tab per moderation status:

| Tab | Actions on each video |
|---|---|
| Pendientes | Play on the spot, approve, reject, delete |
| Aprobados | Play on the spot, reject, delete |
| Rechazados | Delete (its files no longer exist) |

* Each tab loads more videos with "Cargar más".
* Every row shows the owner and a switch to block or unblock their uploads (`ownerCanUpload`).
* Rejecting asks for confirmation, because it deletes the files and cannot be undone.
* Switch "Permitir subidas" (`uploadsEnabled`).

## 3. Session

* Google sign-in with `signInWithPopup`. Firebase keeps the session and refreshes the token.
* Every API call asks the SDK for the current token (`getIdToken()`), never for a stored copy. On a 401, refresh the token once and retry; if it fails again, sign out.
* The token is sent only to `/api`, never to S3.
* When the account changes, the page starts again with no data of the previous one.

## 4. API errors

The text depends on `code`. Unknown codes and network failures show "Algo salió mal. Intenta de nuevo" with a retry button.

| Code | Text |
|---|---|
| `UNAUTHENTICATED`, after the retry of section 3 | Tu sesión terminó. Vuelve a iniciar sesión |
| `EMAIL_NOT_VERIFIED` | Tu cuenta de Google no tiene el correo verificado |
| `UPLOADS_DISABLED` | Las subidas están desactivadas por ahora |
| `UPLOAD_NOT_ALLOWED` | Tu cuenta no puede subir videos |
| `UPLOAD_IN_PROGRESS` | Ya tienes una subida sin terminar (link to `/my-videos`) |
| `UPLOAD_WINDOW_CLOSED` | Se acabó el tiempo para reintentar esta subida |
| `UPLOAD_SLOTS_EXHAUSTED` | Ya usaste todas tus subidas |
| `DEMO_LIMIT_REACHED` | La demo llegó a su límite de videos. Intenta más tarde |
| `VIDEO_TOO_LONG`, `FILE_TOO_LARGE` | El video supera el límite de {limit} (from `GET /me`) |
| `VALIDATION_FAILED` | Each message of `fieldErrors` next to its field |
| `VIDEO_NOT_FINISHED` | Espera a que el video termine de procesarse para borrarlo |
| `VIDEO_NOT_READY`, `MODERATION_FINAL` | Este video cambió de estado. Actualiza la página |

If the browser blocks the sign-in window: "El navegador bloqueó la ventana de Google. Permite las ventanas emergentes e intenta de nuevo". If the user closes it, nothing is shown. Any other failure of the sign-in shows the general text.

Every list has a loading, an empty and an error state.

## 5. Theme

Light by default, with a button in the header to switch to dark. The choice is saved in `localStorage` and applied before the first paint, so the page does not flash.

| Variable | Light | Dark |
|---|---|---|
| `--bg` | `#ffffff` | `#121212` |
| `--surface` | `#f5f5f7` | `#1e1e1e` |
| `--text` | `#18181b` | `#f4f4f5` |
| `--text-muted` | `#5b5b66` | `#a1a1aa` |
| `--border` | `#dcdce1` | `#3a3a3f` |
| `--accent` | `#4f46e5` | `#a5b4fc` |
| `--on-accent` | `#ffffff` | `#1e1b4b` |
| `--danger` | `#b91c1c` | `#fca5a5` |

Components use only these variables, never fixed colors.

**Accessibility:** everything works with the keyboard and shows focus, inputs have labels, and progress and state changes are announced (`aria-live`).

## 6. Hosting

* CloudFront serves the build from the frontend bucket. The CloudFront Function on the default behavior rewrites any path whose last segment has no file extension to `/index.html`, so routes work when reloaded. `/api/*` and `/videos/*` have their own behaviors and are not affected; for that reason no page route may start with `/api` or `/videos`.
* `index.html` and `theme.js`, the script that applies the saved theme before the first paint, are served with `no-cache`, because their names never change. Files in `assets/` have a hash in their name and are cached for a year.
* Local development: Vite runs always on port 5173, with two modes. `/api` and `/videos` go together to the same place, because the videos of one database do not exist in the other. The local variable `DEV_SITE_ORIGIN` (`setup.md`) chooses the mode:
  * **Empty, local mode:** `/api` goes to `localhost:8080`, and `/videos` answers with a sample video for every id. The sample is outside git and outside `public/`, which is published with the site.
  * **With the address of the deployed site:** both go there. It is the way to test real uploads.

## 7. Phase 8 (later)

On the watch page: like and dislike buttons with totals, and comments below the description (form, list with "Cargar más", delete). The author can delete their own comments, and the admin any of them, on this same page. A video that is not public shows neither reactions nor comments. Without a session, using them opens the sign-in. `COMMENT_RATE_LIMITED` shows the seconds left from `Retry-After`.
