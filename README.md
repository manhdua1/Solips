# Solips

![Solips logo](frontend/public/solips.svg)

Solips is an internal attendance application with a Vietnamese-language interface. Employees clock in and out at kiosks, view their attendance, and request corrections. Managers review requests for the departments they oversee. Administrators manage employees, schedules, devices, and reports.

## Roles and Access

| Role | Responsibilities |
| --- | --- |
| `Admin` | Manage accounts, link accounts to employee records, and manage departments, shifts, assignments, holidays, and kiosk devices. Enroll faces and export CSV/XLSX reports. |
| `Manager` | Approve or reject correction requests from employees in the departments they manage. Managers cannot review their own requests. |
| `Employee` | View personal attendance and eligible shifts, and submit correction requests. Access to personal attendance depends on the linked employee record, not the username. |

Users sign in through `POST /api/auth/login` and use HS256-signed JWT bearer tokens for user APIs. Core Service checks account status, session validity, and role permissions. A password reset or a change to an account's role, status, or employee link invalidates existing sessions. Kiosk APIs for recording attendance, submitting PIN requests, and looking up receipts use an active device's key (`X-Kiosk-Key`), not a user JWT. The public recognition demo is an exception intended only for local testing.

## Face Recognition and Attendance

- **Face enrollment:** An Admin captures three samples that meet checks for face count, size, sharpness, and lighting, then reviews or retakes them before saving. MySQL stores AES-256-GCM-encrypted 512-dimensional embeddings and metadata. Raw images are not retained by default, although multipart parsers may temporarily buffer uploads to disk.
- **Recognition demo:** `POST /api/kiosk/recognize` returns only a recognition outcome or reason, never an identity. It does not run PAD or record attendance. It does not establish accuracy or readiness for deployment.
- **Live attendance:** Open the kiosk from the sign-in screen or through `#kiosk`. Biometric attendance writes are disabled by default. When enabled, a write requires an active device, a frame that passes quality checks and presentation attack detection (PAD), a successful identity match, matching policy fingerprint and frame hash, an eligible shift assignment, and Redis deduplication. A receipt scoped to the device and request ID lets the kiosk recover the outcome after an interrupted response. If any required check cannot be verified, no attendance record is written.
- **PIN fallback:** A separate flag controls PIN submissions and is off by default. A PIN submission creates a pending correction request, not an immediate attendance record. Core Service uses Redis to rate-limit sign-in and image processing and temporarily locks sign-in after repeated failures. It also audits sensitive administrative actions and security events.

## Local Development on Windows

### Prerequisites

- **Windows host:** JDK 21 (`JAVA_HOME`), Node.js 24 with npm, and Python 3.11 x64 (`python` on `PATH`). The repository includes Maven Wrapper. If ONNX Runtime cannot load its DLLs on Windows, install the Microsoft Visual C++ Redistributable x64. A webcam is only needed for live testing.
- **Docker Desktop (Linux containers):** Run only MySQL 8.4 and Redis 8 (`redis:8-alpine`) in Docker. Use dedicated volumes and publish ports as `127.0.0.1:3306:3306` and `127.0.0.1:6379:6379`, respectively. The repository has no Compose manifest. Provision an isolated development database, such as `solips`, and local credentials. Do not use real data.
- **Schema:** Provision a MySQL schema that matches the checked-out code using the schema sections in the linked documentation. Set `SPRING_JPA_HIBERNATE_DDL_AUTO=validate` before starting Core Service. This validates the schema; it does not create one in an empty database. The repository does not include a complete set of migrations for a fresh schema. Do not rely on the checked-in `ddl-auto: update` default for upgrades. The application seeds missing test accounts at startup, so use this setup only with an isolated development database.

### Configuration

Set environment variables before starting each process. Spring Boot and Face Service can also load a local `.env` from the repository root. Never commit secrets. Supply both embedding encryption settings directly to the Java process environment; **do not put them in `.env`**.

| Component | Environment Variables |
| --- | --- |
| Core Service to MySQL | `SPRING_DATASOURCE_URL` (for example, `jdbc:mysql://127.0.0.1:3306/solips`), `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_JPA_HIBERNATE_DDL_AUTO=validate`. |
| Core Service to Redis | `SPRING_DATA_REDIS_HOST=127.0.0.1`, `SPRING_DATA_REDIS_PORT=6379`, and `SPRING_DATA_REDIS_PASSWORD` if Redis requires a password. |
| Authentication and Face Service | For Java, set `JWT_SIGNING_KEY` to a Base64-encoded key that decodes to at least 32 bytes. Java and Python share `FACE_SERVICE_SECRET` for internal authentication. Set `FACE_SERVICE_URL=http://127.0.0.1:8001` for Java. |
| Face data | Set `FACE_EMBEDDING_ACTIVE_KEY_ID` and `FACE_EMBEDDING_KEYS` for Java before using enrollment or matching. Review [key provisioning and rotation](docs/face-enrollment.md) before accessing legacy data. |
| PAD and attendance writes | Python uses `ATTENDANCE_PAD_PROFILE`, `ATTENDANCE_PAD_PROFILE_SHA256`, and `ATTENDANCE_PAD_ONNX`. Java verifies the policy fingerprint against `APP_ATTENDANCE_EXPECTED_POLICY_FINGERPRINT`. Keep `APP_ATTENDANCE_WRITE_ENABLED=false` and `APP_ATTENDANCE_PIN_ENABLED=false` during onboarding. Enable each workflow only after verifying it. |

### Startup

Run each block in a separate PowerShell window, starting from the repository root. The repository does not include a Python dependency lockfile; install dependencies in a virtual environment. Provision the InsightFace `buffalo_l` model weights in advance for live recognition and check the model's usage terms. The offline tests below do not require model weights.

```powershell
# Face Service: FastAPI, OpenCV, InsightFace, and ONNX Runtime (CPU)
Set-Location face-service
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install fastapi uvicorn python-multipart numpy opencv-python onnxruntime insightface httpx
.\.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8001
```

```powershell
# Core Service: Java 21, Spring Boot, Spring Security, and JPA
Set-Location core-service
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SPRING_JPA_HIBERNATE_DDL_AUTO = 'validate'
$env:APP_ATTENDANCE_WRITE_ENABLED = 'false'
$env:APP_ATTENDANCE_PIN_ENABLED = 'false'
.\mvnw.cmd spring-boot:run
```

```powershell
# Frontend: React, TypeScript, and Vite
Set-Location frontend
npm.cmd ci
$env:API_PROXY_TARGET = 'http://127.0.0.1:8080'
npm.cmd run dev -- --host 127.0.0.1 --port 5173 --strictPort
```

Open `http://127.0.0.1:5173`. Vite proxies `/api` to Core Service on port `8080`; the browser does not call the Python service directly. `API_PROXY_TARGET` is a server-side Vite setting. When deploying the built frontend, configure an HTTPS reverse proxy to route same-origin `/api` requests to Core Service.

## Testing and Release Gates

Run these commands from the repository root after installing the relevant tools and dependencies. They do not require a MySQL or Redis connection:

```powershell
.\core-service\mvnw.cmd -f core-service\pom.xml '-Dsurefire.useManifestOnlyJar=false' '-Dtest=FaceConfigurationTest,KioskControllerSecurityMvcTest,RepositoryContractTest' test
Push-Location face-service
.\.venv\Scripts\python.exe -B -m unittest discover -s tests -v
Pop-Location
npm.cmd --prefix frontend test
```

- [Kiosk validation](docs/kiosk-validation.md): Five simulated clients run concurrently against an in-memory HTTP fixture on loopback. A separate Edge/Chrome test uses a simulated camera. These results do not establish capacity, exactly-once persistence, or field accuracy.
- [QA MCP for VS Code](docs/qa-mcp.md): An optional stdio server exposes only the evaluator tests with synthetic scores and the simulated five-kiosk workflow. It uses no camera, secrets, database, or live services.
- **Pending before release:** Run a consented pilot with 20 to 30 volunteers, keeping calibration and holdout participants separate. Measure FAR and FRR, report APCER by attack type, and lock thresholds before evaluating the holdout set. On staging, verify the camera and effective policy, schema and audit behavior, Redis failure handling, idempotency when retrying the same request ID, and concurrent load. Do not select deployment thresholds using synthetic data.

## Documentation

| Topic | Guide |
| --- | --- |
| Accounts and sessions | [Account management, API, and schema](docs/account-management.md) |
| Shifts, kiosks, corrections, and reports | [Attendance workflows, PAD configuration, and schema requirements](core-service/attendance.md) |
| Face enrollment | [Enrollment workflow, schema, and encryption keys](docs/face-enrollment.md) / [Image quality and Face Service](docs/face-quality.md) |
| Security and deployment | [Rate limits, temporary lockouts, and auditing](docs/security-controls.md) / [Deployment checklist](docs/security-checklist.md) |
| Biometric evaluation | [Pilot protocol and offline metrics](docs/biometric-evaluation.md) |
