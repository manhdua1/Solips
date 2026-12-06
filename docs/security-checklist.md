# Weekly hardening security checklist

This is a repository checklist, not the organization's internal checklist or deployment sign-off. All boxes are pending until a reviewer records the environment, date and non-sensitive evidence. Test with synthetic accounts, images, embeddings and keys. Do not paste secrets, biometric data, tokens, or identifying request payloads into verification records.

## Repository verification (2026-12-06)

- Core Service: 141 focused test cases, 140 passed and one filesystem-dependent case skipped on Windows. The suite covered authentication, audit, request limits, embedded-vector protection, evidence expiry, and repository mappings. Redis and persistence boundaries were mocked or tested offline; this is not live verification.
- Face Service: 42 offline tests passed, including low light, multiple faces, inference failure, and policy cache recovery.
- Kiosk: 28 focused fake-camera and fetch tests passed, as did the frontend production build and lint. No real camera was used for this milestone.
- See [security controls](./security-controls.md) for audit and limiter rollout, and [face enrollment](./face-enrollment.md) for key provisioning, backfill and rotation. No live migrations, retention cleanup, or deployment changes were performed.

## Application and deployment gates

- [ ] **Audit:** Exercise accepted and rejected authentication, administrative actions, and attendance actions. Verify the intended actor/action/outcome and that credentials, tokens, PINs, frames and embeddings are absent from logs. Confirm access and retention rules for audit records.
- [ ] **Throttling and lockout:** Exercise limits, temporary lockout, recovery, and expiry with simultaneous requests; confirm trust boundaries for proxy headers and isolation between accounts/devices. Check dependency outage behavior and alerting without testing against production identities.
- [ ] **Embedding confidentiality:** Verify that persisted samples are encrypted, keys are supplied outside source control, invalid or missing keys fail safely, and failures do not replace existing enrollment or create attendance. Review the legacy-data, backup and key-rotation procedures before enabling writes.
- [ ] **Camera and Face Service:** Exercise permission denial/unavailable camera, poor lighting, multiple faces, Face Service outage and timeout. Confirm actionable messages, bounded retry and no attendance creation when verification is incomplete.
- [ ] **Configuration cache:** Verify scoped cache keys, expiry, invalidation/reload, and outage behavior. Confirm authorization, attendance gates and fail-closed defaults cannot be bypassed with stale or missing configuration.
- [ ] **Evidence retention:** Confirm no image persistence by default. If opt-in is approved, validate the dedicated-directory contract below and test expiry, batch limits, unrelated files, symlinks, access errors and aggregate-only telemetry on a disposable filesystem.
- [ ] **SQL index:** Review staging metadata and query plans with representative data, approve DDL and rollback, and record impact on reads, writes and locking. No live schema or workload validation is implied by repository tests.
- [ ] **Rollout:** Keep biometric and attendance writes gated until the controls and recovery plan are approved. Verify secrets are external, least privilege is enforced, and deployment monitoring can detect failures; collect internal checklist approval separately if required.

## Managed evidence retention (opt-in)

Solips does not write or persist raw evidence images by default; this job does not introduce a writer. Opt in only on a worker with a filesystem provider that supports Java's `SecureDirectoryStream` (for example, the default Linux provider; the default Windows provider is unsupported). Use a dedicated absolute, normalized, non-root directory with an empty regular file named `.solips-managed-evidence-v1`. Provision the directory and marker separately from the application. Do not use a shared uploads, database, log, backup, or project directory. Restrict writes to trusted operators and any separately approved evidence producer; do not permit another process to move, replace, or reuse entries while the job runs. Do not change or remount the root or its ancestors with cleanup enabled. Use one cleanup worker per root.

| Property | Value |
| --- | --- |
| `solips.evidence-retention.enabled` | `false` by default; set explicitly to `true` to enable |
| `solips.evidence-retention.root` | Required when enabled; no default |
| `solips.evidence-retention.max-age` | `7d` by default; accepted range `1h` through `365d` |
| `solips.evidence-retention.batch-size` | `100` by default; accepted range 1 through 1000 |

The first run waits one minute, then repeats one hour after each run. It inspects only direct entries matching `evidence-<32 lowercase hexadecimal characters>.jpg` or `.png`; it never recurses, follows symlinks, reads image contents or removes directories. Eligible files are regular files strictly older than the cutoff based on last-modified time; preserve that timestamp as the evidence age. Runs cap inspected entries at 4096 and deletion attempts at the configured batch size. Treat scan-limit warnings as a capacity or directory hygiene problem: keep the directory below the scan cap, since repeated scans start at the beginning and may not reach the rest of an oversized directory. Monitor `evidence_retention` status and scanned/deleted/error counts; paths, filenames and exception text are not logged. Disable the job before investigating persistent warnings or changing the storage target.

## MySQL index review (not a migration)

- `AttendanceLog`: no mapping change. The existing unique request ID and scan-time, assignment/time and device/time indexes cover receipt and common log lookup paths; InnoDB appends the primary key to secondary indexes. Do not add duplicate indexes merely to repeat the primary-key tie-breaker.
- `ShiftAssignment`: propose `ix_assignment_status_date (status, assignment_date)` for the unfiltered employee/admin daily history and export anchor scans, which always constrain status and assignment date. Existing employee-leading indexes still support the correlated employee/shift lookups and lock/expiry queries. The existing date-leading index is still useful for the schedule across statuses. Do not assume export avoids filesort (`employee_code` is part of its ordering) or that optional predicates always use the index.

Review current indexes (`SHOW INDEX`), duplicate or overlapping prefixes, and representative staging `EXPLAIN` plans for `findDailyAnchors` and report export with and without an employee filter. Compare the candidate to the baseline before applying it; consider status selectivity, rows examined, sorting, write overhead and deployment locking. If approved and not already present, proposed DDL and rollback are:

```sql
CREATE INDEX ix_assignment_status_date ON shift_assignments (status, assignment_date);
-- Rollback only if this rollout added it and rollback is approved:
DROP INDEX ix_assignment_status_date ON shift_assignments;
```

The entity mapping also declares the new index. Do not start the application against persistent environments with `ddl-auto: update` until DDL is reviewed and approved; use managed schema deployment and non-mutating Hibernate DDL settings there. No DDL is executed by this checklist.
