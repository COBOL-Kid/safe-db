# safe-db — Agent Notes

## Project

`src/` is the desktop UI; `:shared` owns domain models, JDBC adapters, query/risk logic, persistence, credentials, and services; `mcp/` is the stdio MCP server CLI.

## Implementation style

Prefer the simplest change that is correct and maintainable. Extend existing types, flows, and helpers before inventing parallel abstractions or new layers.

Stay inside the requested scope. Do not expand into nearby cleanups, refactors, or “while we’re here” features unless asked. A few focused files beats a new subsystem.

If a fix or feature seems to need a large redesign, many new types, or a lot of branching, stop and ask instead of shipping a sprawling solution. Asking for a preference, a smaller scope, or help is encouraged.

Comments: use sparingly, prefer inline `//`, and only where behavior is non-obvious or easy to break (quirks, order dependencies, safety edges). Do not narrate what the code already says.

## Existing behavior

Before extending functionality, consider what existing behavior your change might break. New features are cool but not if they break a bunch of things along the way.

## Testing

Add or update tests for behavior that matters, especially regressions. Prefer a few focused, high-signal tests over many thin or overlapping ones. Extend an existing test when that covers the change; do not add suites, fixtures, or permutations that mostly restate the same path.

## Working conventions

Inspect `git status --short` first and preserve unrelated work. Never print or commit credentials, tokens, or user state. Keep changes focused and use the relevant render task for visual changes. For build, test, harness, and related how-to details, look in [docs/](docs/). If you alter a documented command, environment variable, packaging path, or safety guarantee, update the corresponding docs in the same change.

## Commands, Docker, and Environment Guide

Always use the Gradle wrapper (`./gradlew`), never system Gradle, and avoid running `./gradlew run` alongside daemon-less builds. Full details live in [docs/testing.md](docs/testing.md), [docs/agent-gui.md](docs/agent-gui.md), and [docs/packaging.md](docs/packaging.md).

### Gradle & Verification

- `scripts/verify.sh [fast|live|packaged|gui|all] [--up] [--skip-gui] [--qodana]` — Tiered verification runner (default `fast` runs `./gradlew check jar`).
- `./gradlew check` — Fast PR gate: unit tests (root, `:shared`, `:mcp`), `compileRenderKotlin`, `compileIntegrationTestKotlin`, `ktfmtCheck`, `verifyUnitTestDiscovery`, script harness tests (`testDockerDatabaseHarness`, `testAssertConveyorSite`, `testVerifyScript`, `testAgentGuiReset` on Linux), `:mcp:npmCliTest` (when `node` is on `PATH`), and Kover line-coverage ratchets (95% desktop, 92% `:shared`, 94% `:mcp`).
- `./gradlew ktfmtFormat` — Auto-format Kotlin sources (`ktfmtCheck` verifies formatting).
- `./gradlew integrationTest` — Sequentially runs `:shared:integrationTest`, `:desktopIntegrationTest`, `:mcp:integrationTest`, and `verifyIntegrationTestDiscovery`.
- `./gradlew koverXmlReport koverVerify --rerun-tasks --no-build-cache` — Fresh unit-coverage verification across desktop and `:shared` (`:mcp:koverXmlReportUnit verifyMcpCoverageRatchet` for MCP).
- `./gradlew qodanaScan` — Local static analysis via Qodana (`qodana.yaml`).
- `./gradlew run` — Launch the desktop app (macOS/Windows only; Linux rejects production launch).
- Visual render tasks (`render` source set, headless PNG/HTML output under `/tmp/safedb-preview/`): `./gradlew renderPreview --rerun-tasks`, `renderHeroFrames`, `renderThemeGallery`, `renderReportExport`.
- MCP & packaging tasks:
  - `./gradlew :mcp:run` — Run stdio MCP server (or pass `--args='connections list'`, etc. for CLI subcommands).
  - `./gradlew :mcp:shadowJar` — Build fat JAR (`mcp/build/libs/safe-db-mcp-<version>-all.jar`).
  - `./gradlew :mcp:assembleNpm` / `:mcp:assembleNpmAllPlatforms` — Build jlink-bundled `@safe-db/mcp` npm package (`assembleNpmAllPlatforms` requires Linux x64).
  - `./gradlew :mcp:npmCliTest` / `:mcp:verifyNpmPackagedTest` — Test the npm CLI shim and packaged MCP bundle.
  - `./gradlew jar` — Build desktop JAR and extract `libskiko-macos-arm64.dylib` before running Conveyor (`./scripts/assert-conveyor-site.sh ./output` validates built site artifacts).

### Docker Test Databases

Managed via [compose.yaml](compose.yaml) and `scripts/docker_test_databases.sh`:

- `scripts/docker_test_databases.sh up` — Generate disposable CA/server certs and PKCS12 trust stores under `.docker/safedb-ssl`, start all 5 engines (`mysql-connectivity` `:3306`, TLS `mysql` `:3307`, TLS `postgres` `:5433`, TLS `mssql` `:14333`, `oracle` `:1522`, `db2` `:50000` [linux/amd64, privileged, slow boot]), and seed fixtures.
- `scripts/docker_test_databases.sh seed` — Reload SQL Server, Oracle, and Db2 fixtures only.
- `scripts/docker_test_databases.sh down` / `reset` / `certs` — Tear down containers and volumes, rotate certs and recreate the stack, or regenerate certs offline.
- `scripts/docker_test_databases.sh verify` — Run required 5-engine `integrationTest` plus SSL compatibility checks (`scripts/verify_ssl_compat.sh`).
- Per-engine seeders: `scripts/seed_{mysql,postgres,mssql,oracle,db2}.sh --static` (loads `testdata_*.sql`) or `./gradlew seed{Mysql,Postgres,Mssql,Oracle,Db2}` (synthetic data).

### Linux Headless GUI Harness (Dev-Only)

`scripts/agent_gui.sh` drives the real Compose UI on Linux/WSL via `Xvfb`, `openbox`, `xdotool`, and ImageMagick `import` (`./gradlew --no-daemon runAgentGui` with 1:1 pixel scaling):

- Lifecycle: `scripts/agent_gui.sh up [--vnc] [--foreground]`, `down`, `reset`, `status`, `logs [N]`.
- Interaction: `screenshot [name] [--window]`, `windows`, `focus <title>`, `click X Y [left|right|double]`, `drag X1 Y1 X2 Y2`, `scroll up|down [N [X Y]]`, `type "<text>"`, `key <combo>...`, `resize W H [title]`.
- Smoke check: `scripts/agent_gui.sh smoke [--require-db]` runs an isolated end-to-end sidebar smoke test.

### Environment Variables

- **Integration test gates & targets**: `SAFEDB_TEST_REQUIRE_{MYSQL,POSTGRES,MSSQL,ORACLE,DB2}=true` (fail instead of skipping when an engine is missing), `SAFEDB_TEST_REQUIRE_SSL`, `SAFEDB_TEST_ORACLE_TCPS`, and per-engine `SAFEDB_TEST_<ENGINE>_{HOST,PORT,USER,PASSWORD,DATABASE}` (plus `_SSL_*`, `_MYSQL_DOCKER`, `_ORACLE_WALLET`).
- **TLS fixtures**: `SAFEDB_SSL_ROOT` (defaults to `.docker/safedb-ssl` in `docker_test_databases.sh`, `/tmp/safedb-ssl` in `verify_ssl_compat.sh`), `SAFEDB_SSL_REPORT_DIR`, `SAFEDB_TEST_SSL_LAUNCH_PROFILE`, `SAFEDB_TEST_SSL_WRONG_LAUNCH_PROFILE`.
- **Keychain override**: `SAFEDB_KEYCHAIN_BACKEND=disabled` disables OS keychain persistence for headless/CI tests (do not use when running `mcp setup`, which requires persistent storage).
- **Agent GUI overrides**: `AGENT_GUI_DISPLAY` (default `:99`), `AGENT_GUI_SCREEN` (default `1600x1000`), `SAFEDB_AGENT_GUI_DATA_DIR` (default `build/agent-gui/data`), `SAFEDB_AGENT_GUI_CREDENTIALS` (`memory` by default, or `file`).
