# Solips frontend

Vietnamese frontend for the Solips facial attendance system, built with React, TypeScript, and Vite.

## Development

Use `npm install` then `npm run dev` from this directory. The backend must be configured and started separately; frontend commands do not start it.

Vite's development server forwards `/api` to `http://localhost:8080` (Spring Boot's default; no explicit server port is configured in the inspected backend). To override, set the server-side environment variable `API_PROXY_TARGET` before starting Vite, or put it in an ignored `frontend/.env.local`. Do not put secrets in that URL or use a `VITE_*` variable for it. Restart Vite after changing proxy settings.

**Deployment:** the Vite dev proxy is not part of the production build or `vite preview`. Serve `dist/` behind HTTPS and configure the production web server/reverse proxy to forward same-origin `/api` to the backend. Otherwise login will not work. No backend CORS changes are required for same-origin deployment.

Typography uses Be Vietnam Pro from Google Fonts, with a local fallback if unavailable. Production CSP/network policy must permit that stylesheet/font service, or the font should be self-hosted before deployment.

## API and session behavior

- POST `/api/auth/login`, JSON `{ username, password }`; credentials are sent unchanged, without cookies, and requests are not cached.
- Success must be HTTP 2xx with `{ code: 1000, result: { accessToken: string, tokenType: "Bearer", expiresIn: positive integer } }`.
- HTTP 401, rate limiting, network failures, a 15-second timeout, server errors, and malformed responses have sanitized Vietnamese feedback; raw response messages are never shown.
- The token is held in memory and is never rendered, logged, or persisted. The frontend reads its role and expiration to select the workspace and clear expired sessions; the backend authorizes every protected request. The login password is cleared on success.
- Protected requests use a bearer token. If a request returns 401, the session is cleared and the login page explains that sign-in is required.
- Logout clears the in-memory session and resets the form without revoking the server token. Reloading or unmounting also loses the session.
- Required fields, linked inline errors, keyboard focus, a named password toggle, loading/live feedback, and mobile layouts are included.

## Admin accounts

Open the Accounts (Tài khoản) section as an Admin to create enabled accounts, edit roles or status, reset passwords, and link or unlink an employee. There is no account deletion, and an Admin cannot edit their own role or status. Passwords are not persisted; a new password can be used immediately. The server revokes sessions on password reset and actual role, status, or link changes. Changing your own password or employee link returns you to login; revoked sessions elsewhere are cleared when a protected request receives 401. An employee must be unlinked before deletion.

The UI uses the existing same-origin API envelope for paginated accounts, account mutations, and employee links. Password reset uses HTTP 204. Optional employee links are omitted on creation or removed via the existing employee-link DELETE endpoint.

## Kiosk recovery

- If the camera is denied, missing, busy, or disconnected, follow the on-screen instructions and retry explicitly. Switching cameras or leaving the kiosk releases the old stream; frames from replaced or ended streams are discarded. Dim or overexposed lighting and multiple people have separate guidance.
- A confirmed Face Service outage or pre-write quota failure does not record an attendance scan. Wait as instructed, then retry explicitly; for rate limits, retry is disabled until `Retry-After` expires. PIN remains a separate pending request for a closed shift and requires manager approval.
- A timeout, lost connection, or unrecognized server response may mean attendance was already recorded. Keep the kiosk open and use **Kiểm tra lại kết quả** to look up the same request with the same device key. A missing receipt does not authorize another capture. If it remains unresolved, contact an administrator with the displayed request ID. The frontend does not persist frames, the device key, or the request ID.

## Validation

- `npm run build`: TypeScript and production asset build.
- `npm run lint`: Oxlint.
- `npm test`: dependency-free Node test runner (Node 22.18+ or Node 24 recommended for native TypeScript stripping). Tests mock fetch and never contact the backend/database.

For browser smoke checks, mock the login and Accounts endpoints. Check Admin-only navigation, keyboard traversal and dialog focus restoration, errors and conflicts, self-reset and self-link sign-in notices, and horizontal table scrolling on narrow screens. Do not use live credentials or call the database for smoke checks.
