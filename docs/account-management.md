# Admin account management

All routes require an enabled Admin account and a current bearer JWT. Accounts cannot be permanently deleted. An Admin cannot disable their own account or change their own role away from Admin.

| Method and path | Request | Success |
| --- | --- | --- |
| `GET /api/admin/users` | Optional `page` (default 0), `size` (default 20, range 1-100) | `200` with `{ "code": 1000, "result": { "content": [Account], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0 } }`; ordered by ID |
| `POST /api/admin/users` | `{username,password,role,employeeId?}` | `201` with `{ "code": 1000, "result": Account }`; initially enabled |
| `PATCH /api/admin/users/{id}` | `{role?,enabled?}`; at least one non-null field | `200` with `{ "code": 1000, "result": Account }` |
| `PUT /api/admin/users/{id}/password` | `{newPassword}` | `204` with no body |
| `GET`, `PUT`, `DELETE /api/admin/users/{id}/employee-link` | PUT requires `{employeeId}` | Existing `200` link envelope: `{ "code": 1000, "result": { "userId": "<uuid>", "employeeId": "<uuid> or null" } }` |

`Account` is `{id,username,role,enabled,employeeId,isSelf}`. `employeeId` is a UUID or explicit JSON `null`; roles are exactly `Admin`, `Manager`, or `Employee`. Usernames are stripped of surrounding whitespace, required, and limited to 255 Java string units; uniqueness follows the database collation. Passwords are not trimmed: use at least eight Unicode code points, at most 72 UTF-8 bytes (BCrypt's limit), and no NUL, unpaired surrogate, or all-whitespace value. Only the BCrypt hash is stored; do not log request bodies. After reset, the new password is used directly at login.

Errors use `{ "code": ..., "message": ... }`. Invalid requests return `400`; missing, invalid, disabled, or stale bearer sessions return `401`; valid non-Admin sessions and forbidden self-edits return `403`; unknown accounts or missing/soft-deleted employees for new links return `404`; username or employee-link collisions return `409`. An employee linked to any account, even a disabled account, cannot be soft-deleted until explicitly unlinked (`409`, code `1037`). Historical links to already deleted employees remain visible to Admins and can be removed.

## Schema and rollout

1. With writes quiesced and a backup in place, verify `users.username` is unique and `users.employee_id` is nullable, unique, and references `employees.id`. If the existing attendance schema is missing the link column/constraint, provision it using the same UUID type as `employees.id`; review orphaned/duplicate values before enforcing constraints.
2. Add/backfill the account session version on the target MySQL schema before deploying this backend. For an existing `users` table without the column, the reviewed migration can use `ALTER TABLE users ADD COLUMN session_version BIGINT NOT NULL DEFAULT 0;` (initializes existing rows at `0`). If a nullable partial column already exists, backfill only `NULL` values to `0`, then make it `BIGINT NOT NULL DEFAULT 0`. Do not reset populated versions.
3. Deploy all backend instances together so old instances cannot keep accepting versionless tokens. Existing access tokens are rejected; users must sign in again. Actual role, status, and link updates, and every password reset, revoke the affected account's older tokens when the transaction commits. No-op role/status/link requests do not revoke. Requests authenticated before commit may already be in flight; account mutations recheck the acting Admin under lock before writing. No refresh flow is added.

DDL is documentation only. Do not start the app against a persistent database with `ddl-auto: update` unless schema changes are intended. Offline tests do not validate MySQL lock scheduling or a live migration.
