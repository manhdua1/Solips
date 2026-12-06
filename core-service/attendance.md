# Week 6 attendance backend

- `/api/admin/devices` is Admin-only. Issuance returns `rawKey` and `secret` once with `Cache-Control: no-store`. Use `rawKey` as the `X-Kiosk-Key` request header. Persist or transmit the key only through an approved secret channel. Do not log request headers or issuance bodies.
- Kiosk status and receipt routes require an active device key independently of Admin JWTs. Revocation preserves history and blocks both status/scan and receipt lookup. Receipt GET returns 404 for unknown or unowned IDs. Repeating an owned scan request replays the receipt from its committed log; a foreign request ID on POST returns 400.
- New biometric scans are disabled by default (HTTP 403/code 1031). When enabled, the Java writer requires an active kiosk, a pinned PAD policy, an eligible assignment, Redis deduplication, and a transactional database insert. Redis failures prevent writes. The recognition demo remains separate and does not record attendance.
- `/api/admin/attendance/daily` computes results on read; there is no scheduled or persisted aggregation (`app.attendance.aggregation-enabled` does not enable one). A day appears after Vietnam midnight and after all assigned windows for that day close. Its stable ID is the earliest active assignment's ID. `aggregatedAt` is the calculation timestamp. Worked minutes are elapsed first-to-last scan time; lateness and early departure are measured against the snapshotted schedule, with deviations at or within grace ignored. One valid scan marks missing checkout. Holidays waive absence but preserve recorded work.
- `/api/admin/attendance/logs` reads recorded scan metadata, never an image or embedding. Receipts expose only the accepted outcome, request ID, and recorded timestamp.

The new JPA mappings require `kiosk_devices` and `attendance_logs`, including unique scan request IDs and `attendance_logs.policy_fingerprint`. Review and provision the schema before deploying; do not start against a persistent database with Hibernate `ddl-auto: update` unless schema changes are intended. Offline validation compiles queries with the MySQL dialect without opening JDBC; it does not validate a live schema or transaction locking.

## Local runtime and biometric enablement

- Run MySQL and Redis in Docker and keep the Java, Python, and frontend processes on Windows. Configure Spring with `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, and `SPRING_DATA_REDIS_HOST`, `SPRING_DATA_REDIS_PORT`, `SPRING_DATA_REDIS_PASSWORD` for the local containers. Keep real credentials out of tracked files.
- The protected Python inference endpoint uses `ATTENDANCE_PAD_PROFILE`, `ATTENDANCE_PAD_PROFILE_SHA256`, and `ATTENDANCE_PAD_ONNX`. The reviewed profile pins the model hash and defines the input, output, preprocessing, and acceptance rules. The returned policy fingerprint is derived from the profile, quality policy, embedding configuration, and limits. Java validates it against `APP_ATTENDANCE_EXPECTED_POLICY_FINGERPRINT` and checks the returned frame hash against the uploaded bytes.
- Leave `APP_ATTENDANCE_WRITE_ENABLED` off until the exact profile and model have been reviewed, the Java/Python policy pair has been verified, and real-camera testing confirms acceptable recognition and rejection of presentation attacks. `writeEnabled` indicates Java configuration, not health of Redis, inference, or the camera.

### Local Open Model Zoo PAD trial (not approved for production)

The ignored trial files are under `face-service/data/pad-trial/`. The [official manifest](https://raw.githubusercontent.com/openvinotoolkit/open_model_zoo/master/models/public/anti-spoof-mn3/model.yml) pins the [original ONNX artifact](https://storage.openvinotoolkit.org/repositories/open_model_zoo/public/2022.1/anti-spoof-mn3/anti-spoof-mn3.onnx) at 12,270,179 bytes. Pins for this trial:

| File | Algorithm | Digest |
| --- | --- | --- |
| `anti-spoof-mn3.onnx` | SHA-384 (upstream) | `6de4534964b723397b3e8c995cadcf43bc007cc2f9930b95ae25f76adccece5d1d4d058d0b15117b9e4a9f758424f92a` |
| `anti-spoof-mn3.onnx` | SHA-256 | `c4c99af04603b62d7e44f6f4daeb33e0daeccc696008c0b1d62f6f5cebbb3262` |
| `anti-spoof-mn3.trial.json` | SHA-256 | `18b0e24fcf0398f976e886452c8d350f669281b2ac119efcaeddc45b4d495dbb` |

- The [model card](https://github.com/openvinotoolkit/open_model_zoo/tree/master/models/public/anti-spoof-mn3) describes RGB float32 `actual_input_1` (`1 x 3 x 128 x 128`) with raw 0-255 channels normalized by `(pixel - mean) / std`. `output1` is float32 `1 x 2` with graph Softmax, real at index 0 and spoof at index 1. Do not apply another Softmax or use the BGR preprocessing intended for converted IR. The manifest links Apache-2.0, whereas the card links MIT for the original model; both notices are kept beside the trial. Confirm model and training-data usage rights, and any separate InsightFace weights terms, before redistribution or production use.
- The [C++ demo](https://github.com/openvinotoolkit/open_model_zoo/tree/master/demos/interactive_face_detection_demo/cpp) squares and enlarges detector boxes by 1.2 by default, clips them to the frame, and resizes with OpenCV's default linear interpolation. Solips schema 1 instead clips and resizes the raw InsightFace box, with no squaring or padding; keep this difference in mind when validating. The local cutoff of `0.50` (inclusive) is provisional, not calibrated; the demo UI uses strictly greater than `0.50`.
- From the repository root, run the pinned synthetic smoke test, without opening a camera or loading service configuration:

  ```powershell
  $env:ORT_DISABLE_TELEMETRY = '1'
  & .\face-service\.venv\Scripts\python.exe -I -B .\face-service\data\pad-trial\verify_pad_trial.py
  ```

  This checks the official SHA-384, both SHA-256 pins through `load_pad`, ONNX graph/CPU I/O, and agreement with independent preprocessing on three synthetic images. Verified on Windows using Python 3.11.18, ONNX Runtime 1.32.0 CPU, ONNX 1.23.2, OpenCV 5.1.0 and NumPy 2.4.6. It does not measure PAD accuracy or verify the deployed policy fingerprint.
- For the separate real-camera trial, keep attendance writes **off**. Add `--camera 0 --condition live` to the same command (change the index if needed). Press Space to sample and Q/Esc to quit. Repeat with `print`, `screen`, `replay`, `empty`, and `multiple`; the condition only labels output. This uses the existing local `buffalo_l` detector and Solips quality/PAD code, approximates the kiosk JPEG encoding, and prints scores/outcomes only. It does not run the service or check identity match. Use consenting participants and their own authorized media; don't save or transmit images.
- To compare crops on the same camera sample, run from the repository root:

  ```powershell
  $env:ORT_DISABLE_TELEMETRY = '1'
  & .\face-service\.venv\Scripts\python.exe -I -B .\face-service\data\pad-trial\verify_pad_trial.py --camera 0 --condition live --compare-crops
  ```

  Each sample reports `tight` and `demo_square` side by side. Both use one JPEG decode, one InsightFace detection, the same quality gate on the original box, and the same pinned model and inclusive `0.50` threshold. Only crop bounds change: the comparison applies the OMZ demo's integer rectangle, square enlargement, and frame clipping to the InsightFace detection. It does not substitute the demo detector. Frames stay in memory. The offline smoke command also checks rounding, clipping, and both input tensors against independently prepared crops.
- The initial genuine tight-crop scores (`0.003194`-`0.012763`) were below the trial cutoff. A higher square-crop score on the same frame suggests crop sensitivity, not a production fix. Repeat the comparison across genuine and presentation-attack samples; if both crops score low on genuine faces, the comparison does not support changing crops. Do not lower the threshold or enable writes based on these samples.
- Test multiple participants and independent attempts at kiosk distances, poses, and lighting. Sample both sides of normal operating conditions; record aggregate counts and score ranges separately for genuine, print, still screen, and video replay. A presentation blocked by quality/no-face isn't a PAD rejection; include quality-passing examples of each attack. No spoof should pass and genuine rejection must meet the agreed acceptance limit on a separate holdout set. Any overlap or untested attack class keeps writes off. If preprocessing or threshold changes, re-pin and repeat validation. Separately verify real recognition and Java/Python policy fingerprint parity without attendance writes before any production enablement.

#### Independent OMZ reference

The paired Solips trial rejected 8/8 genuine samples with either crop; square-crop scores were `0.004253`-`0.051980`. The separate ignored runner `face-service/data/pad-trial/omz-reference/reference_demo.py` checks whether the documented OMZ pipeline behaves differently. It uses OpenVINO 2026.0.0 CPU (FP32 inference), the [official ADAS detector FP32 IR and manifest SHA-384 pins](https://github.com/openvinotoolkit/open_model_zoo/tree/master/models/intel/face-detection-adas-0001), and the original pinned `anti-spoof-mn3.onnx`. The wheel is installed only in the ignored `omz-reference/runtime` directory; the application environment is unchanged.

This is a Python reference, not the official C++ executable (the native demo and MSVC/CMake build tools were not available). It follows the demo's BGR detector resize, strict detector confidence `> 0.50`, default integer 1.2x square crop and clipping. For PAD it reconstructs the manifest's BGR-to-RGB and per-channel normalization in OpenVINO, then reads class 0 as real and class 1 as spoof (real only if `> 0.50`). It processes raw capture frames one at a time rather than using the demo's capture settings and async scheduling. It deliberately does not use Solips JPEG, detector, or quality rules; a difference cannot isolate which factor matters. Nothing is saved or sent.

From the repository root, run without `--camera` first; the CPU smoke checks the real detector on a blank frame, crop geometry on synthetic detector rows, and both PAD probabilities against ONNX Runtime on three synthetic crops. Then close other camera apps and run the same command with `--camera 0` (adjust index if needed). Space scores one frame; Q/Esc quits.

```powershell
$env:ORT_DISABLE_TELEMETRY = '1'
& .\face-service\.venv\Scripts\python.exe -I -B .\face-service\data\pad-trial\omz-reference\reference_demo.py --camera 0
```

Compare scores under the same camera, framing, and lighting. Higher genuine reference scores warrant investigating pipeline differences; low genuine scores in both paths do not support deploying this model in that setup. Keep attendance writes off regardless of this diagnostic result.

#### MiniFASNetV2 single-model trial

The independent OMZ reference rejected 11/11 genuine samples (`0.001957`-`0.063358` real score); do not integrate `anti-spoof-mn3`. This separate no-write trial uses Minivision's official [`2.7_80x80_MiniFASNetV2.pth`](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/blob/b6d5f04ad78778917853b25c778acef6d5626d15/resources/anti_spoof_models/2.7_80x80_MiniFASNetV2.pth) at revision `b6d5f04ad78778917853b25c778acef6d5626d15`. The official sample averages this model with MiniFASNetV1SE; the local runner uses **only MiniFASNetV2**, not that ensemble or the private model reported in the README.

- The checkpoint's git blob is `47c4af2023fb072c0f5b0e0ade4824053a0558e1`; SHA-256 is `a5eb02e1843f19b5386b953cc4c9f011c3f985d0ee2bb9819eea9a142099bec0`. The runner also pins SHA-256 and sizes for the reviewed architecture source and both bundled RetinaFace detector files, checked against Git blob IDs at the same revision. It verifies bytes before use, loads with `torch.load(..., weights_only=True, map_location="cpu")`, and requires a strict tensor-only state dictionary. The repo's Apache-2.0 `LICENSE` is retained locally; confirm separate detector, weight, and training-data terms before redistribution or deployment.
- The runner uses the bundled RetinaFace detector, the [upstream preprocessing](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/blob/b6d5f04ad78778917853b25c778acef6d5626d15/src/anti_spoof_predict.py), and an integer box expanded 2.7x, capped to frame size and shifted inward at edges. Linear resize produces `80 x 80`; the classifier receives BGR float32 NCHW (`1 x 3 x 80 x 80`) with raw `0-255` values, not RGB or `/255`. This runner adds a detector confidence floor of `0.60` (the upstream sample takes the top result without applying one) and accepts native camera aspect ratios (the upstream sample requires portrait `3:4`). It does not use Solips JPEG or quality rules.
- Upstream [inference](https://github.com/minivision-ai/Silent-Face-Anti-Spoofing/blob/b6d5f04ad78778917853b25c778acef6d5626d15/test.py) applies softmax to each model's three logits and treats class 1 as real and classes 0/2 as non-live, without identifying their attack subtypes. The local score is class 1's softmax value, not a calibrated probability of liveness. `TRIAL_LIVE` requires class 1 to win and score `>= 0.50`, a provisional cutoff for diagnosis only. Synthetic noise scored `0.950691` when fed directly to the classifier; a high score alone is not proof of liveness.

From the repository root, run the first command for synthetic CPU smoke; run the separate camera commands only on the intended local kiosk. Space samples; Q/Esc quits. `--condition` only labels output. The runner uses local PyTorch `2.12.0+cpu` and OpenCV `4.13.0.92` wheel installs under the ignored trial directory (OpenCV 5 lacks the Caffe importer); the face-service environment is unchanged.

```powershell
$python = '.\face-service\.venv\Scripts\python.exe'
$trial = '.\face-service\data\pad-trial\minifas-v2\trial.py'
& $python -I -B $trial
& $python -I -B $trial --camera 0 --condition live
& $python -I -B $trial --camera 0 --condition print
& $python -I -B $trial --camera 0 --condition screen
& $python -I -B $trial --camera 0 --condition replay
```

Use consenting participants and authorized media; frames stay in memory and are not sent or saved. Compare genuine and attack scores under the same conditions. Report detector misses separately from classifier rejections. Keep attendance writes off; this diagnostic does not establish production suitability.

#### MiniFASNetV2 integration, writes still disabled

The user reported genuine acceptance and print, still-screen and replay rejection in the standalone trial. That is not integrated kiosk validation. The opt-in PAD schema 2 pins the MiniFASNetV2 crop, raw BGR tensor format, three-class probability contract, and decision rule. Its exact 2.7x crop translates inward at edges; the lowest output index wins ties, and class 1 must win with score `>= 0.50`. The local ONNX includes one terminal Softmax, so Python does not apply another. Schema 1 policies retain their existing behavior. No model or profile is selected by default.

The ignored local export comes from the pinned checkpoint and reviewed architecture described above. `export_verify_onnx.py` uses PyTorch `2.12.0+cpu` to export a self-contained ONNX opset 17 graph from the weights-only load. The artifact SHA-256 is `f3e67f17f54ba2ba4603729587829ab172cdbd7d8b8f5e538d9c127abe8cd08f`. These local artifacts are for verification, not redistribution or release. Review licensing for the published checkpoint, detector/recognition weights, and training data before deployment.

**Local validation settings only** (do not apply to a running instance through these examples). From the repository root:

```powershell
$pad = (Resolve-Path '.\face-service\data\pad-trial\minifas-v2').Path
$env:ATTENDANCE_PAD_PROFILE = Join-Path $pad 'minifasnetv2-2.7.profile.json'
$env:ATTENDANCE_PAD_PROFILE_SHA256 = '11912d0af809e92aba3184bc9ebe6f8ac07afff53ca67cab265c9e217aa58319'
$env:ATTENDANCE_PAD_ONNX = Join-Path $pad 'minifasnetv2-2.7.onnx'
$env:APP_ATTENDANCE_WRITE_ENABLED = 'false'
```

The Java `APP_ATTENDANCE_EXPECTED_POLICY_FINGERPRINT` is **not** the profile SHA-256. Leave it unset for this offline trial. Before enabling writes, provision the fingerprint reported by the approved, effective Python configuration and independently confirm its profile, model, detector/recognizer, quality settings, and input limits match the validated pair. Do not reuse a synthetic fingerprint or automatically trust one from a running service.

Offline checks from the repository root (no dotenv load, running service, or camera):

```powershell
$py = '.\face-service\.venv\Scripts\python.exe'
& $py -I -B (Join-Path $pad 'export_verify_onnx.py')
& $py -I -B (Join-Path $pad 'smoke_attendance.py')
```

For the real-camera test, keep the Java writer disabled. The local script uses the production Python attendance handler, installed detector and recognizer, quality policy, and pinned PAD. It does not start a server, load dotenv files, access Java/DB, or use multipart disk spooling. No frames are saved or transmitted. It approximates the browser kiosk JPEG with OpenCV's encoder and the same quality ladder; it does not prove byte-for-byte browser fidelity or identity matching. From the repository root:

```powershell
$py = '.\face-service\.venv\Scripts\python.exe'
$test = '.\face-service\data\pad-trial\minifas-v2\camera_attendance.py'
& $py -I -B $test --smoke
foreach ($condition in 'live','print','screen','replay') {
    & $py -I -B $test --camera 0 --condition $condition --samples 10 --seconds 60
    if ($LASTEXITCODE -ne 0) { break }
}
```

The smoke should report `NO_FACE: 1` plus the local policy fingerprint. Prepare each presentation before its round (or run the commands individually). Space samples; Q/Esc stops a round. Camera rounds stop after their sample limit or deadline between reads/inferences. For an already configured deployment, use `--inherit-policy` on all invocations to take only the existing quality/input-limit overrides from the process environment; otherwise defaults apply. Neither mode takes a real service key or reads dotenv files. Counts and fingerprint are the only report. Expect `PAD_AND_EMBEDDING_PASS` for genuine faces and `LIVENESS_REJECTED` for quality-passing attacks. Treat quality/no-face outcomes as inconclusive for PAD and missing samples, infrastructure errors, or fingerprint mismatches as blockers. A passing embedding is not identity recognition. Verify browser JPEG fidelity, read-only identity matching, effective Java/Python fingerprint parity, and Java/Redis fail-closed gates separately before any enablement.

## Week 7 account history and corrections

- Admin: `GET`, `PUT {"employeeId":"<uuid>"}`, and `DELETE /api/admin/users/{userId}/employee-link` read, set/replace, and remove the nullable one-to-one link. No link is inferred from an email, username, or role. Linked employees cannot be soft-deleted until unlinked. Historical links to already deleted employees remain visible to admins but grant no access. See [Admin account management](../docs/account-management.md) for session revocation and schema rollout.
- Any authenticated, enabled account linked to a non-deleted employee can `GET /api/attendance/me/daily` with the same page and date filters as the admin daily query, but no employee selector. The JWT subject is the user ID.
- Employee: `GET /api/attendance/me/assignments` lists own closed assigned shifts and their scan windows. `GET /api/attendance/me/corrections` lists own correction history. `POST` to the corrections route submits `{assignmentId, checkIn, checkOut, reason}` and returns 201. Times are ISO instants (up to microsecond precision), strictly ordered and inside the closed assignment window; `reason` is required and limited to 500 characters.
- Manager: `GET /api/manager/attendance/corrections` lists corrections for employees in non-deleted departments the manager's linked employee currently manages. `POST /api/manager/attendance/corrections/{id}/decision` takes `{outcome, reason}` with `APPROVED` or `REJECTED` and a required reason (up to 500 characters). Managers cannot review their own submissions or assignments. Foreign assignments and out-of-scope reviews return 404. Employee and manager correction operations check the current account role as well as the JWT authority.
- A pending or approved request prevents another submission for that assignment (409); rejection permits resubmission. Each request and its one optional final decision are separate immutable rows. The audit records user IDs, server timestamps, reasons, proposed times, outcome, and the department at review time. Only approval replaces the assignment's effective check-in and check-out in daily calculations. Raw logs, receipts, and kiosk write restrictions are unchanged.
- Before deployment, provision nullable unique `users.employee_id` (foreign key to `employees.id`), `attendance_corrections` (foreign key and index on `assignment_id`), and `attendance_correction_decisions` (primary key `correction_id`, also a foreign key to the correction). Existing accounts remain unlinked until configured. No schema changes are applied by the offline tests.

## Week 7 kiosk PIN fallback

- `PUT /api/admin/attendance/pins/{employeeId}` (Admin bearer): set or replace an employee's PIN with `{"pin":"012345"}`. Supply 6–12 ASCII digits as a string. Returns `204` and no body. Only a salted BCrypt hash is stored. Use HTTPS and do not log PIN bodies or device headers.
- `POST /api/kiosk/attendance/pin` (`X-Kiosk-Key`): takes `employeeCode`, `pin`, `workDate` (`YYYY-MM-DD`), `period` (`MORNING` or `AFTERNOON`), and `checkIn`/`checkOut` (ISO instant, at most six fractional digits). The assignment must be assigned and its scan window closed. Proposed times must be ordered and inside the assignment window. Returns `202` with `result: {receiptId, status: "PENDING"}`. A pending or approved correction for the assignment blocks another submission.
- `GET /api/kiosk/attendance/pin/result/{id}` (`X-Kiosk-Key`): returns only the opaque receipt ID and `PENDING`, `APPROVED`, or `REJECTED`. Unknown and other-device receipts return `404`; revoked devices cannot read receipts. Existing receipts remain readable even when new PIN submissions are disabled.
- New submissions default off (`app.attendance.pin-enabled`, environment variable `APP_ATTENDANCE_PIN_ENABLED`). This switch does not enable the biometric write path. After input validation, each authenticated enabled submission consumes one device attempt (30 per 15 minutes); credential checks for an eligible employee are capped at 5 per 15 minutes across all devices. Windows start on the first attempt and survive restarts. Unknown codes consume the device budget; unknown, inactive, unconfigured, capped employees and wrong PINs share the same `403` credential error. Device exhaustion returns `429`.
- The existing managed-department correction queue and decision endpoint handle these pending requests. Correction views identify kiosk submissions by `submittedDeviceId` instead of `submittedBy`. Only approval replaces effective shift times; PIN submissions and decisions never create biometric logs.
- Before deployment, provision `employees.attendance_pin_hash` as nullable `varchar(60)`; add `attendance_pin_attempts` (`integer not null default 0`) and `attendance_pin_window` (nullable `bigint`, UTC epoch seconds) on both `employees` and `kiosk_devices`. Make `attendance_corrections.submitted_by` nullable and add nullable `submitted_device_id` with a foreign key to `kiosk_devices.id`; retain all existing records. Apply schema changes through a reviewed migration before starting the service.

## Week 7 attendance reports

All endpoints use an Admin bearer and optionally accept `employeeId` to narrow the report.

| Route | Result |
| --- | --- |
| `GET /api/admin/attendance/reports/day?date=2026-11-24` | Daily dashboard totals and employee-day rows |
| `GET /api/admin/attendance/reports/day.csv?date=2026-11-24` | Daily UTF-8 CSV attachment |
| `GET /api/admin/attendance/reports/day.xlsx?date=2026-11-24` | Daily Excel workbook |
| `GET /api/admin/attendance/reports/month?month=2026-11` | Monthly totals and employee-day table |
| `GET /api/admin/attendance/reports/month.csv?month=2026-11` | UTF-8 CSV attachment with formula-like text neutralized |
| `GET /api/admin/attendance/reports/month.xlsx?month=2026-11` | Excel workbook with text, date, numeric and boolean cells |

Reports share Admin and employee history's effective calculations: one row per employee and closed assigned business day, including approved corrections only. Today, future days, and days with a scan window still open are omitted. Rows sort by date, employee code and stable assignment ID. Totals sum the rows (absence counts are per shift, missing-out and holiday counts are per employee-day). Exports use the same query and row order as JSON, with the business columns only. Separate requests can differ if new decisions arrive between them. Reports cap results at 10,000 rows and return `422` rather than silently truncating.