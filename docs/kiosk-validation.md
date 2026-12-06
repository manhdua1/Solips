# Local kiosk validation

These checks use the actual frontend against an in-memory HTTP fixture, not the live backend. The fixture always binds `127.0.0.1` on an OS-assigned port and accepts no target URL. It uses synthetic device keys and image payloads, does not read `.env`, and never contacts Java, Face Service, MySQL, or Redis. No real camera, credentials, images, or attendance records are used.

## Run from the repository root (PowerShell)

```powershell
node --test frontend\tests\kiosk-workflow.test.mjs frontend\tests\kiosk-scan.test.mjs frontend\tests\kiosk.test.mjs
node --test frontend\tests\kiosk-browser.mjs
```

Node 24 runs the TypeScript client directly. The workflow test also runs under the existing frontend `npm.cmd test`. The browser check uses installed frontend dependencies and an already-installed Edge or Chrome in standard Windows locations. It reports a skip if neither is found. It builds the real app in memory with the project Vite config, proxy, and env-file loading disabled for this build, and drives the kiosk in a disposable browser profile with Chromium's synthetic video stream. External page resources are blocked. No browser driver or package install is required.

## Simulated results

The five-client check sends one wave, with a fixture barrier that verifies five overlapping scan requests. The clients exercise direct confirmation, dropped response after the mock write, dropped response with an initially missing receipt, a multiple-face rejection, and a quota rejection with `Retry-After`. An extra invalid-key attempt checks that a rejected status does not permit a scan. Each kiosk submits at most one POST; the pending kiosk can only recover with the original UUID. The fixture publishes the delayed receipt when the second lookup arrives to make the test deterministic; that is not a model of backend commit timing.

| Check | Status GETs | Scan POSTs | Receipt GETs | Simulated writes | Peak concurrent scans | Observed elapsed |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| Five-client Node workflow | 6 | 5 | 3 | 3 | 5 | 76.3 ms wave; 62.0-73.9 ms per kiosk |
| One Edge 158 kiosk page | 2 | 1 | 2 | 1 | 1 | 342 ms scan click through receipt confirmation |

The browser verifies that an invalid key keeps video closed, valid status allows camera capture, an uncertain result shows the request ID but no success or new scan action, and receipt recovery shows confirmation. Browser elapsed time includes UI polling and excludes browser start, authentication, and camera setup. The browser fixture truncates a response after headers: an exploratory Edge run that dropped the connection before headers observed a transport-level resend of the same multipart POST. The test does not claim at-most-once HTTP delivery; verifying backend idempotency for the same device/request ID remains a separate release gate.

The figures are a single synthetic run on one Windows host, not a throughput estimate, service latency target, or capacity claim. They do not validate production authentication, real persistence/deduplication, Redis or DB locking, recognition/liveness or camera accuracy, or contention across five physical kiosks. Validate those separately in an approved non-production environment.
