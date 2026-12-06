# Optional local QA MCP server

`solips-qa` is an opt-in VS Code workspace server for two existing synthetic checks. It uses MCP over stdio only. It is not a Solips service or a deployment dependency.

## Install and start

1. Open the repository root in a **local** VS Code window. Use Node.js 24 or newer on VS Code's PATH and Python 3.10 or newer. The evaluator uses Python's standard library only. It checks the existing `face-service/.venv` Python first, then uses `python.exe` (Windows) or `python3` (macOS/Linux) from an absolute PATH directory. No service setup is needed.
2. From the repository root in PowerShell, review the pinned dependencies, then install and verify:

   ```powershell
   npm.cmd --prefix tools\qa-mcp ci --ignore-scripts --no-audit --no-fund
   npm.cmd --prefix tools\qa-mcp test
   ```

   On macOS/Linux use `npm` and `tools/qa-mcp`. Installation may download packages; starting or calling the server does not install anything.
3. Review `.vscode/mcp.json`, `tools/qa-mcp/server.mjs`, and the two runners in the tool table. If you trust this checkout, use **MCP: List Servers** in VS Code and start `solips-qa`. Approve only the stock Workspace Trust, server trust, and individual tool prompts you intend to accept; do not enable auto-approval or bypass blocked MCP policies. Stop or disable `solips-qa` when not needed.
4. In a local VS Code chat that exposes the editor's MCP servers, enable only the desired tool in the tool picker and call it with `{}`. The newer Copilot harness can use eligible editor definitions through [editor forwarding](https://code.visualstudio.com/docs/agents/reference/mcp-configuration#_editor-forwarding-to-copilot); it does not read `.vscode/mcp.json` directly. If the server is unavailable in that session, check the local session's forwarding support and organization policy. The terminal verification in step 2 does not require VS Code, forwarding, or chat approval changes.

| MCP tool | Fixed runner | Successful result |
| --- | --- | --- |
| `run_biometric_evaluator_tests` | `face-service/tests/test_evaluate.py`: standard-library unittest module using generated scores and self-cleaning synthetic files in `face-service` | `passed`, 7 tests passed |
| `run_five_kiosk_workflow` | `frontend/tests/kiosk-workflow.test.mjs`: one wave of five simulated clients against the existing in-memory HTTP fixture bound to `127.0.0.1` on a dynamically assigned port | `passed`, 1 workflow test passed |

## Scope and failure handling

- Both tools take no arguments. No resources, prompts, arbitrary command execution, target addresses, file reads, or uploads are exposed. The server never opens an MCP network listener; only the synthetic kiosk fixture opens a loopback socket. Neither suite loads `.env`, connects to production or a database, or uses credentials, a real image, or a camera. The browser suite is intentionally excluded: it depends on a locally installed browser and frontend toolchain.
- The server runs at most one suite at a time per process; an overlapping call returns `busy`. A run has a 20-second subprocess deadline and a combined 32 KiB output limit. A missing runner returns `unavailable`; a failing test returns `failed`. Output contains only a fixed suite name, status and, on success, a bounded pass count. It never relays subprocess logs, raw scores, synthetic keys, ports, request IDs, or local paths.
- There is no outbound transmission by this server. The MCP client receives the summary and may include it in hosted chat processing according to your client and organization settings. This is not a host sandbox: review the checked-out code and local executables before trusting the server. Do not use an untrusted checkout, remote agent, or real pilot inputs.
- The integration test uses the official MCP client across stdio to initialize, list, reject invalid tool calls, and execute both fixed suites. It does not validate recognition, camera behavior, real persistence, deployed authentication, or performance. See [biometric evaluation](biometric-evaluation.md) and [local kiosk validation](kiosk-validation.md) for the separate validation gates.
