# Security controls

## Login and face uploads

- Login: 20 POST requests per transport peer per fixed 60-second window. The limiter runs before JSON parsing or credential verification. Only the numeric servlet remote address is used; forwarded headers, cookies and caller-supplied device IDs are not trusted. A reverse proxy without a separately validated source mechanism shares its budget across callers. Do not enable forwarded-header or container remote-IP rewriting without a reviewed trust boundary.
- Account lock: five consecutive failures within a fixed 15-minute window beginning at the first failure lock the account for 15 minutes from the fifth failure. A successful check atomically resets failures only if a lock has not already won. Rejected attempts do not extend the lock. The key uses the database account UUID (including usernames that the database collation resolves to that account); unknown usernames do not create account keys. Existing tokens are not revoked by temporary login locks. Wrong credentials, unknown/disabled accounts and locks return the same `401` / `1001` envelope, without a lock-expiry hint.
- Face: 10 inference submissions per fixed 60-second window. Enrollment and quality share an authenticated account UUID budget across employee targets. Kiosk attendance uses the UUID of the active device authenticated by its credential; an owned committed receipt replays without quota or inference, even during an enforcement outage. Receipt polling, face status/delete, device status and PIN routes are not image inference and are not part of this quota. The anonymous recognition demo retains its existing interface and uses a peer quota; a JWT on the demo also consumes the shared actor quota.
- Login source or face quota exhaustion returns `429` (`1038`) and `Retry-After` (rounded-up seconds, CORS-exposed). Unavailable or indeterminate Redis enforcement returns `503` (`1039`) before token issue or face inference. Clients should respect the retry delay and back off on 503. Multipart admission and payload limits are separate: quota is applied before inference, not before servlet multipart processing.
- All Core Service replicas must use the same Redis primary/keyspace and consistent JWT signing key. Peer keys are HMAC pseudonyms using the existing signing key and a domain prefix; no address is written into Redis keys or audit. A coordinated signing-key rotation resets peer budgets but not UUID-keyed locks/quotas. Treat Redis state as security-critical: prevent eviction (`noeviction`), use persistence and monitor write rejection, latency, replication and loss; asynchronous failover or restoration can lose recent counters. Do not silently switch to another keyspace or local counters. Restrict Redis to the service network and least-privilege ACLs permitting the listed `solips:security:v1:*` namespace and Lua script execution. No new secret or YAML setting is required.

## Audit data and access

Account creation, role/status updates, password resets and employee-link changes, plus kiosk device creation, rename and revoke, insert an audit row in the same MySQL transaction. A failed audit insert rolls back the corresponding write. Repeated no-op writes are marked `NO_CHANGE`. Login outcomes (including lock creation, locked attempts, source throttling and enforcement outages), relevant security denials, failed admin transactions, and face request outcomes are structured JSON messages emitted to logger `solips.security.audit` outside failed transactions. A successful face request outcome means the service completed the API call; it does not disclose biometric match or quality results. No success audit is emitted for receipt replay.

Each event has a UTC instant, fixed action/outcome, optional actor/target UUID, and a server-generated correlation UUID. Unauthenticated events do not claim a verified actor; the face scan actor is the device UUID. The target is the resource addressed by the action (account, employee or device). Events never include names, raw IPs, passwords, credentials, request bodies, images, biometric scores or embeddings. No audit HTTP read API is provided. Restrict audit readers/exporters to authorized security operators and approved incident responders; grant the runtime service INSERT on the audit table, not UPDATE or DELETE, in production with schema management separated. Send the named logger to restricted durable central storage, parse the JSON message, alert on outages/rate incidents and bound ingestion with operational safeguards. A local log alone is not a durable incident record.

Default retention: 90 days for the audit table, central audit logs, and their exports/backups unless an approved incident hold or legal requirement applies. Operators should schedule daily bounded deletion by UTC `occurred_at` using a separate authorized account, and enforce the same expiry in the log sink and backups. No automatic purge is run by this application. Validate retention and access permissions before deployment.

## Deployment schema

Review and apply the table below under the normal migration process before rolling out the service. No migration or purge was executed against a database as part of implementation. When managing production schema explicitly, do not rely on the local Hibernate auto-update default. Hibernate's `Instant` uses a UTC JDBC mapping; keep DB and application clocks synchronized.

```sql
CREATE TABLE security_audit_event (
    id varchar(36) NOT NULL PRIMARY KEY,
    occurred_at datetime(6) NOT NULL,
    action varchar(32) NOT NULL,
    actor_id varchar(36) NULL,
    target_id varchar(36) NULL,
    correlation_id varchar(36) NOT NULL,
    outcome varchar(24) NOT NULL,
    INDEX idx_security_audit_occurred (occurred_at)
) ENGINE=InnoDB;
```

Before rollout on a disposable staging copy, check auth and scan throttling, fixed TTL expiry and shared limits across replicas; confirm a denied admin write rolls back and an audit-store failure also rolls back the mutation. Confirm receipt replay does not depend on Redis, operators can retrieve events by correlation, and the audit stream contains only the allowlisted fields. Do not use production credentials, live biometric data or live database changes for implementation verification.
