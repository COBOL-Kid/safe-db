# Changelog

## 1.2.2

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.2.2` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.2.2-all.jar`; npm packages are stamped 1.2.2 at assemble time.

- Db2 catalog visibility and `DISTINCT` risk scoring: hid Db2's `OBJECT_METRICS` internal `EXPLAIN` table alongside `EXPLAIN_*` and `ADVISE_*` across MCP catalog tools and the tables resource. Stabilized `DISTINCT` plan refinement and risk scoring on Db2 by resolving index-only scan names to their owning table alias when unambiguous (leaving self-joins unmapped), reading `EXPLAIN_ARGUMENT` (`ARGUMENT_TYPE = 'UNIQUE'`, `ARGUMENT_VALUE = 'TRUE'`) so `SORT` operators implementing `DISTINCT` map to `PlanOperationKind.Distinct`, and adding `RUNSTATS` for `CUSTOMERS` and `ORDERS` in `testdata_db2.sql`.
- MCP CLI and tool schemas: added `safe-db-mcp --version` / `-v` (rejecting `=value` and extra arguments), reported `Unknown option: <flag>` for unknown dash-prefixed top-level flags, sanitized `recipes import` serialization errors to omit internal `com.safedb.*` class names and raw JSON payloads while preserving the failing JSON path, and published structured nested `inputSchema` definitions (`items` and `properties`) for `pivot_result` (`row_dimensions`, `column_dimensions`, `measures`, `filters`, and `sort`).
- Documentation and metadata: updated `docs/mcp.md` for `OBJECT_METRICS`, `--version`, `search_catalog`'s `{query, match_count, truncated, matches}` envelope, and `limit` clamping; aligned setup examples and the `@safe-db/mcp` README with the CLI and website ([#141](https://github.com/COBOL-Kid/safe-db/pull/141), [#142](https://github.com/COBOL-Kid/safe-db/pull/142)); added the copyright holder to `LICENSE.txt` ([#143](https://github.com/COBOL-Kid/safe-db/pull/143)).

## 1.2.1

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.2.1` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.2.1-all.jar`; npm packages are stamped 1.2.1 at assemble time.

- Revamped interactive `safe-db-mcp setup` / `connections add` CLI on a TTY with guided numbered dialect and per-dialect TLS menus, no-echo connection-string paste, inline validation, unified review/edit flow, live connection test with edit-and-retry loop, zero-dependency ANSI styling respecting `NO_COLOR`/`CLICOLOR=0`/`FORCE_COLOR=0`/`TERM=dumb`, and consistent Ctrl-D (`Setup canceled; nothing was saved.`, exit `130`) vs. Ctrl-C (immediate exit `130` with terminal echo restored via `mcp/npm/cli.js` `SIGINT` forwarding). Preserved non-interactive flag behavior and rejected explicit blank `--host`, `--database`, `--username`, and `--oracle-wallet` values.
- Restricted saved JDBC `driver_properties` to a strict per-dialect allowlist with value validation (including hardened MySQL `sessionVariables`), canonicalized/filtered properties in `JdbcHelpers.createDataSourceConfig`, pinned read-only and safety defaults (`readOnlyMode=always` on PostgreSQL; `allowLoadLocalInfile`, `allowUrlInLocalInfile`, `allowMultiQueries`, and `autoDeserialize` disabled on MySQL), and surfaced supported parameters in the desktop Connection Form.
- Hardened connection-string sanitization and Oracle parsing with linear-time balanced TNS validation, delimited password scrubbing, right-to-left auth separator detection, IPv6 bracket formatting, shared per-dialect `TransportSecurityOptions`, and structured `ConnectionFailureKind` tips.
- Introduced `InvalidConnectionException` for connection, host, database, and driver-property validation, validated saved `ConnectionDef` entries up front in `SafeDbServiceImpl.getSchema` and `withQuerySession`, and surfaced validation errors cleanly in MCP tools (`connection` error code) and resources (`-32003` `connection_failed`) instead of generic `internal` errors.

## 1.2.0

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.2.0` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.2.0-all.jar`; npm packages are stamped 1.2.0 at assemble time.

- Redesigned the desktop Home screen into a split workbench with a guardrail status strip (active connection reachability, read-only status, query timeout, active risk gate, and quick link to Settings), a Connections pane with inline selection and `Builder` / `SQL` / `Map` launch actions, and an Activity pane with Saved Queries and Recent Runs (click-to-restore into Builder and a `View all` link to History), stacking cleanly on narrower viewports.
- Unified connection badges and idle status across desktop screens: both Home and Connections now use standardized two-letter dialect codes (`PG`, `MY`, `MS`, `OR`, `DB`) and an accented `Active` status chip (replacing `Selected`); the sidebar shows a muted `No connection` status instead of `Not connected` when no connection is active; Settings explains that a default schema must be selected to save a newly chosen default connection.
- MCP server and CLI: trimmed `--default-schema` in `safe-db-mcp settings default-connection` and rejected explicit blank values; normalized `limit = 0` to `DEFAULT_LIMIT` in `sample_capped` warnings for saved queries; aligned `docs/mcp.md` `run_saved_query` blocked/system schema error documentation with actual `validation` errors.
- Test stability: waited for async query runs to settle in `AppShellTransitionTest` and drove `ImageComposeScene` tests on the AWT event thread ([#132](https://github.com/COBOL-Kid/safe-db/pull/132), [#133](https://github.com/COBOL-Kid/safe-db/pull/133)).

## 1.1.7

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.7` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.7-all.jar`; npm packages are stamped 1.1.7 at assemble time.

- MCP server, resources, and CLI: wrapped MCP resources in structured error handling so missing connections/results return `-32002` and connection/credential failures return `-32003` (`connection_failed`) without leaking secrets or stack traces; mapped `PasswordNotFoundException` in MCP tools to the `connection` error code; updated `apply_recipe` worksheet mode to project visible columns in recipe `columnLayout` order, prepend a `group` column on grouped worksheets, scope calculation-error warnings to visible columns, and deduplicate duplicate output column names (`<name>_2`, …) consistently across receipt `columns` and `rows` in `apply_recipe` and `pivot_result`; hardened `safe-db-mcp` CLI flags and lifecycle (`-p=...` and explicit blank `--name` rejected, dash-prefixed values accepted for value-taking flags, connection name uniqueness checked before live connection tests, and `default_connection_id`/`default_schema`/`last_selected_schemas` cleared on connection delete via CLI or `delete_connection`).
- Database adapters, connection strings, and query engine: added outer connect-timeout headroom and guaranteed `HikariDataSource` cleanup on timeout or error, surfaced schema introspection timeouts as `ConnectionFailedException`, traversed `SQLException.nextException` chains for timeout/TLS/plan diagnostics, expanded TLS failure detection (including MySQL `3159`, Oracle `17957`/`28759`/`29024`, `SSLException`/`CertificateException`, and Db2 JCC TLS-on-plain-TCP stalls), and reported Db2 server version info from connection tests instead of `"1"`; improved connection string parsing and validation (underscore hostnames, IPv6 literals with normalized credential fingerprints and bracketed JDBC authorities, RFC 3986 percent-decoding preserving `+`, SQL Server `encrypt=strict` and explicit `trustServerCertificate=false`, multi-byte UTF-8 Oracle wallet path encoding, and stricter host/database validation); normalized MySQL `UNSIGNED` types (`BIGINT UNSIGNED` preserved as lossless text; smaller unsigned integer types decoded as integers) and PostgreSQL `int2`/`int4`/`int8`/`serial*` aliases, rejected `N'...'` national string literals across all five dialects, added case-insensitive schema filter fallback in catalog search, and trimmed duplicate trailing periods in `plan_unavailable` confirmation messages.
- Explore engine and exports: fixed Pivot and Visualization value filters (evaluating pivot axis value filters directly on row/column trees before slicing, applying visualization value filters prior to aggregation, excluding null aggregates, rejecting blank/unparseable bounds, and ignoring dangling measure references), sorted numeric dimensions, categories, and series numerically, skipped non-finite chart values with warnings, and cleaned up dangling sorts, filters, and axes when removing measures or worksheet calculations; fixed Worksheet group calculation sorting and chained/multi-level window calculations (topological ordering, cycle guards, and per-grain group partitioning), added pivot formula validation for syntax, self-references, and cycles, enabled case-insensitive cross-dialect recipe auto-matching and display-label remapping in row formulas, synthesized missing parent group headers in multi-level Pivot HTML exports, applied worksheet number formatting to HTML and CSV exports, and added overwrite confirmation with normalized extensions to Save dialogs.
- Query Builder, Canvas, Filters, and SQL Editor: fixed `IN`-list filter chips (trimming non-text whitespace while preserving internal spaces in `DateTime` values and accurate caret offsets, reusing adjacent blank chips on comma split, auto-focusing newly added chips, widening `Text` and `DateTime` chips, resetting unfocused selection to the start of long values, and auto-scrolling the filter strip when adding filters or groups); validated Query Builder row limits (`>= 1` unless `All`) with inline error styling and `"Row limit must be at least 1"` feedback; fixed join-drag world-coordinate tracking across zoom/scroll, HiDPI table-card resize scaling, stale gesture/join cancellation on table removal, canvas footer/zoom-control overlap, table-card scrollbar overlap, results-pane resizing from Maximized mode, and automatic unmaximize when results clear; added vertical scrolling and scroll-clamped autocomplete positioning to the SQL Editor, dismissed autocomplete on outside clicks without blocking first-click toolbar actions, and allowed `Enter` to insert a newline when the highlighted completion already matches the current token.
- Explore UI: added active worksheet filter chips (click-to-edit, per-chip removal, `"Clear filters"`, and column header filter icons), guarded `WorksheetFilterDialog` against missing columns and incomplete inputs, preserved `NumberBin.start` and existing calculation formatting/blank fields when editing, constrained window calculation source choices by grain and cycle checks, hid underlying cell text on `"View rows"` pivot hover, auto-updated untouched measure labels when changing aggregation, made drill-down, settings, and recipe dialogs responsive/scrollable, showed `"All N sample values selected"` in unfiltered slicers instead of `"Clear selection"`, fixed Recipe Library availability checks and formatted `updatedAt` timestamps, and prevented long export messages from wrapping Export bar buttons.
- Connections, Settings, Schema Map, Home, and History: loaded target schemas before switching connections or navigating when restoring saved queries, history entries, or query-backed recipes (keeping the current workspace intact and showing a dismissible error banner on failure), and cleared Builder state, cached schema, and pending restores when editing or deleting the active connection; preserved explicit/edited transport settings and Oracle wallet paths on host edits, prompted before changing or clearing the default query location in Settings when a Builder draft is active, and validated `Query timeout` drafts before closing Settings; fixed Schema Map singular/plural labels, showed all matching search results in a scrollable list, padded `Fit` for floating overlays, and improved responsive layout and truncation in Home Saved Queries and History.
- Updated PostgreSQL JDBC to `42.7.15`, SQL Server JDBC (`mssql-jdbc`) to `13.6.3.jre11`, Gradle wrapper to `9.9.3`, Qodana plugin to `2026.3.1`, and `actions/setup-go` to `7.1.0` ([#129](https://github.com/COBOL-Kid/safe-db/pull/129), [#130](https://github.com/COBOL-Kid/safe-db/pull/130)).

## 1.1.6

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.6` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.6-all.jar`; npm packages are stamped 1.1.6 at assemble time.

- Removed the Command Palette (`Ctrl/Cmd+K`) and its sidebar search button and shortcut trigger from the desktop app.
- Removed the hover tooltip popup from the sidebar connection status indicator; the expanded sidebar footer continues to show the connection status label alongside its indicator dot.
- Fixed the Windows MSIX `--smoke-check` step in the Conveyor release workflow and updated MCP, query engine, and testing documentation ([#126](https://github.com/COBOL-Kid/safe-db/pull/126), [#127](https://github.com/COBOL-Kid/safe-db/pull/127)).

## 1.1.5

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.5` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.5-all.jar`; npm packages are stamped 1.1.5 at assemble time.

- MCP `pivot_result` and `apply_recipe`: validated positive `bin_size` and numeric `bin_start` for numeric bin grouping, required non-empty `included_keys` on `members` filters and `count >= 1` on `top`/`bottom` filters, rejected duplicate or unresolved measure aliases in sorts (including dimension value sorts) and value filters as well as non-finite value-filter bounds (`invalid_arguments` in `pivot_result`, `validation` in `apply_recipe`), allowed omitting `fn` when `formula` is set (referencing `[alias]` in square brackets), skipped non-finite inputs with a warning in decimal pivot measures, and reported summarized worksheet calculation errors in `apply_recipe` `warnings`.
- MCP `filter_result_rows`, `export_result`, and `summarize_result`: enforced per-operator filter fields on `filter_result_rows` (such as non-empty `included_keys` without `value` on `members`, `value` and `second_value` on `between`, and no value fields on `is_null`/`is_not_null`) and compared numeric-typed text columns numerically including infinity; trimmed `export_result` filenames, rejected leading or trailing dots, and clarified that it exports the original stored sample; ordered `-Infinity`/`Infinity` numerically in `summarize_result` min/max bounds while excluding `NaN` and unparseable numeric text.
- Connections: added `sqlserver://` and `mssql://` URI parsing and Db2 JDBC `user`/`password` extraction, improved unrecognized connection-string error guidance, hardened best-effort password scrubbing in connection-string input, enforced case-insensitive unique connection names (trimmed) in the Connection Form and service, and kept connection card height consistent whether or not status chips are displayed.
- Query execution timeouts and desktop lifecycle: unified query execution timeout handling across dialects (PostgreSQL, MySQL, SQL Server, Oracle `ORA-01013`, Db2 `-952`, and JDBC timeouts) to surface an actionable timeout message in seconds; closing the main window now cleanly closes any open Explore window, locks credentials, and exits the app; opening the Command Palette focuses the search input immediately and accepts `NumPadEnter`; schema loading fallback prefers the connection's database name before falling back to the first schema option.
- Query Builder: placed newly added table cards in an open grid layout instead of stacking them diagonally, added a vertical scrollbar to the filter strip when filters overflow, replaced internal table aliases (`t1.`) with table names in validation notices, showed `"Enter filter value to run"` for incomplete filters, and supported comma-separated `IN`-list entry while fixing a fast-typing race on numeric `IN`-list filter inputs.
- Explore: added cycle and forward-reference checks to Worksheet formulas so row and group formulas only reference preceding calculations, used table-aware (and table-qualified on collision) labels in Worksheet formula tokens, selectors, and summaries, applied numeric-aware comparison (including infinities) to Worksheet filtering, sorting, and `Minimum`/`Maximum` aggregates, preserved and restored compatible Visualization X/value/series/size slots across chart-type switches with transition notices, tightened positive bin-size validation in Dimension Settings, and showed `"No matching values"` in empty slicer search results.

## 1.1.4

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.4` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.4-all.jar`; npm packages are stamped 1.1.4 at assemble time.

- Refreshed the app icon and added a Liquid Glass icon (`Assets.car` / `CFBundleIconName = SafeDB`) for macOS 26+ ([#120](https://github.com/COBOL-Kid/safe-db/pull/120)).
- The sidebar footer title now shows the connection status label to match its indicator dot ([#119](https://github.com/COBOL-Kid/safe-db/pull/119)).
- Explore Visualization: added an opt-in secondary value axis (`Right axis` / `Top axis`) for multi-measure non-stacked Bar and Line charts, with `(left)`/`(right)` or `(bottom)`/`(top)` legend labels, a scale-difference warning when measures differ by 20x or more, automatic normalization back to a single primary axis when the primary measure is removed, and recipe persistence.
- Explore Visualization and HTML/PNG/CSV export: aligned dark-mode bar value-label contrast between in-app charts and HTML exports, stepped bar value-label font size down uniformly (`12sp` -> `11sp` -> `10sp`) on narrower grouped bars, grouped Auto number formatting, improved histogram bin sizing and bucket ordering for date/binned series, filled contiguous empty histogram bins (up to 500 bins, with a warning if wider) and used a uniform stride for evenly spaced horizontal category axis labels, and shared chart layout, label, and legend policy between in-app charts and HTML reports.
- Explore window and drill-down: tracked sample runs so the stale-sample banner appears and refreshes reliably after new Builder or SQL runs, brought an already-open or minimized Explore window to the front when re-opened, hid Pinned filter state in Visualization mode, and moved sample-truncation context into the `Source rows` drill-down subtitle instead of showing a `Truncated` badge on drill-down subsets.
- Save and open file choosers for HTML, CSV, PNG, and Explore recipes now remember the last chosen directory, sanitize suggested filenames, and apply matching file-extension filters.
- Connections and Command Palette: added `Edit connection: <name>` actions to the Command Palette, anchored Connection Form status banners above the footer, updated missing-password guidance to direct users to edit the connection (and testing a connection with a missing password switches Edit Connection directly into focused password entry), and updated connection reachability immediately after a successful query run.
- SQL Editor: autocomplete popup closes when the editor loses focus or runs via `Ctrl/Cmd+Enter`, and stays non-focusable so toolbar buttons such as Run fire on the first click.

## 1.1.3

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.3` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.3-all.jar`; npm packages are stamped 1.1.3 at assemble time.

- SQL Server `SET SHOWPLAN_XML ON` is restored to `OFF` even when enabling SHOWPLAN fails. If that restore fails, the pooled connection is evicted instead of being returned with SHOWPLAN left on.
- SQL Server lock timeout (error 1222) is still reported as "Query timed out after …ms", but it no longer closes the whole connection pool. The pool is recycled only for a dead connection (a JDBC driver timeout, a socket timeout, or a closed connection).
- MCP `list_connections`, `list_saved_queries`, and `list_recipes` now return objects (`{connections|saved_queries|recipes: [...], total_count, truncated, next_offset?}`) instead of top-level arrays, and publish `outputSchema` (19 object tools; `list_query_history` stays a text-only array). The `safedb://connections` resource changed the same way, to `{connections, total_count, truncated}`. Clients that read these results as arrays must read the named field instead.
- MCP `list_connections`, `list_tables`, `find_join_paths` (without `to_table`), `list_saved_queries`, and `list_recipes` accept optional `offset` and `limit` (default 100, cap 200) and report `total_count`, `truncated`, and `next_offset`. The `safedb://connections` and `safedb://connections/{connection_id}/tables` resources return at most 200 entries with `total_count` and `truncated`.
- MCP `find_join_paths` ignores `offset` and `limit` when `to_table` is set, including invalid values, and still returns `{from_table, to_table, paths}`. Those arguments still page neighbors and reject invalid values when `to_table` is omitted.
- MCP `apply_recipe` rejects a `field_mapping` key that is not a recipe required field, or a value that is not a result column, with `invalid_arguments` instead of silently falling back to auto-matching. A type-incompatible mapping still falls back, and Oracle/Db2 recipes saved from lowercase columns need `field_mapping` because auto-matching compares column names case-sensitively.
- MCP `assess_query` reports `readOnlyHint: false` and says so in its description: unless the risk gate is `Disabled`, Oracle and Db2 `EXPLAIN` write and delete plan-table rows.
- Unexpected MCP tool failures return a generic `<tool> failed` message (for example `run_query failed`) with no internal details; the error class is logged on stderr.
- A result whose JSONL cache file fails to write still counts toward the result store's 32 MiB cap, using an estimated in-memory size.
- Saved connections, saved queries, query history, and recipes are guarded by cross-process file locks (`*.lock` files in the data directory), not just in-process locks, so separate processes sharing a store serialize their reads and writes.
- `safe-db-mcp connections delete` says when the saved queries and query history it removed live in the shared store used by the desktop app.
- SQL Server queries run with JDBC `autoCommit = false` at `READ_UNCOMMITTED`, restore `LOCK_TIMEOUT` to `-1` afterward, and discard the pooled connection when that restore fails. JDBC query, socket, and lock timeouts (error 1222) are reported as "Query timed out after …ms".
- The desktop sidebar shows "Checking connection…" while it probes a newly selected connection instead of flashing Not connected, and skips reachability probes only while no Safe-DB window (main or Explore) is active.
- Query Builder says "Running query · Run unavailable" while a run is in progress with Risk gate Off, instead of "Assessing query risk · Run unavailable".
- Editing a query, switching connections, or otherwise discarding an in-flight desktop run no longer writes that run to Query History. MCP runs and ordinary completed or failed runs still record as before.
- Editing a query while a desktop run is in progress shows "Query edited while a run was in progress; the in-flight result will be discarded."
- Loading a query whose filters are all dropped shows "all filters were dropped (query is now unfiltered)" instead of "some filters were dropped".
- Escape cancels an armed click-to-join on the Query Builder canvas.
- MCP `run_query` and `assess_query` read the schema once per call instead of twice.

## 1.1.2

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.2` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.2-all.jar`; npm packages are stamped 1.1.2 at assemble time.

- SQL Server queries with bound parameters read their optimizer cost from the `SELECT` statement, not the leading `DECLARE` assignment, so they no longer always require confirmation with "The query plan did not provide a valid optimizer cost".
- SQL Server query timeouts surface as "Query timed out after …ms" instead of "Connection is closed".
- `summarize_result` min/max compares integer, decimal, and numeric-typed text columns (including Oracle `NUMBER`, `float`, and `money`) numerically instead of lexicographically; values that are not numbers are skipped, like float `NaN`.
- MCP `delete_connection` and `safe-db-mcp connections delete` also delete the connection's saved queries and query history. The tool's confirmation reasons say so. The desktop app is unchanged.
- Connection failures caused by a TLS handshake error now hint to check the transport setting.
- Expected `-32002` resource-not-found errors no longer print SDK stack traces on stderr.

## 1.1.1

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.1` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.1-all.jar`; npm packages are stamped 1.1.1 at assemble time.

- Settings query timeout is configurable from 1 to 120 seconds, default 10; it applies to the next desktop or MCP query run and its plan check; connect and schema introspection stay fixed. `safe-db-mcp settings` prints `query_timeout_seconds`; `safe-db-mcp settings timeout <seconds>` writes it.
- The sidebar shows a reachability indicator (Connected / Not connected) for the selected connection, and the Connections screen labels that connection Selected instead of Active.
- Updated the bundled Temurin 25 jlink runtime for `@safe-db/mcp` to `jdk-25.0.5+8` and updated runtime dependencies (`mssql-jdbc` 13.6.2, `kotlinx-serialization-json` 1.13.0) ([#112](https://github.com/COBOL-Kid/safe-db/pull/112)).
- Refreshed README and documentation links to `safe-db.dev` and trimmed `"single SELECT"` wording from MCP tool descriptions and CTE error copy ([#110](https://github.com/COBOL-Kid/safe-db/pull/110)).

## 1.1.0

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.1.0` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.1.0-all.jar`; npm packages are stamped 1.1.0 at assemble time.

- Schema discovery and join guidance: `describe_table` includes `join_eligible` on columns and `incoming_foreign_keys`. Added `search_catalog` for case-insensitive matching across tables, columns, indexes, and foreign keys, and `find_join_paths` for direct neighbors or multi-hop foreign-key and indexed-column paths.
- Dry-run query assessment: added `assess_query` (`SafeDbService.assessQuery` / `assessQueryCore`) to parse, validate, compile, run `EXPLAIN`, and evaluate the risk gate and confirmation requirements without executing the `SELECT` or writing query history.
- In-memory sample analysis: added `pivot_result` and `filter_result_rows` on `result_id`, backed by the `:shared` Explore pivot and worksheet engines, plus `export_result` to write owner-only CSV exports under `{dataDir}/exports/`.
- Workspace tools: added `list_saved_queries`, `run_saved_query`, `save_query`, `delete_saved_query` (two-step confirmation), `list_recipes`, `apply_recipe`, and `list_query_history`, all backed by the shared `specToSql` compiler.
- MCP resources and prompts: added `safedb://connections`, `safedb://connections/{connection_id}/tables`, and `safedb://results/{result_id}/summary` resources plus `explore-database` and `analyze-result` prompts.
- CLI enhancements: added `safe-db-mcp connections test [<id>]` and `safe-db-mcp settings` (`show`, `risk-gate`, `default-connection`, `clear-default-connection`, `block-schema`, `unblock-schema`); added `safe-db-mcp recipes list`, `recipes import <absolute path>`, and `recipes export <recipe_id>`.
- Case-insensitive catalog lookup for `describe_table` and `find_join_paths`, with up to 5 suggested tables when a name is unknown and `invalid_arguments` listing both names when a reference is ambiguous.
- Db2 internal catalog tables (`EXPLAIN_*`, `ADVISE_*`) are hidden from `list_tables`, `search_catalog`, `describe_table`, `find_join_paths`, and the tables resource.
- `find_join_paths` accepts `foreign_key_only` to exclude indexed-column candidates.
- Unknown-column errors on `filter_result_rows`, `pivot_result`, and `sorts` list known result columns.
- `run_query`, `run_saved_query`, and `assess_query` receipts include `dialect`; capped samples report `sample_cap_reason` (`sql_limit` or `byte_budget`) and unbounded SQL sets `sample_unbounded`.
- Additive `structuredContent` for object tools and published `outputSchema` for all 16 object tools: `list_tables`, `describe_table`, `search_catalog`, `find_join_paths`, `run_query`, `assess_query`, `get_result_rows`, `summarize_result`, `pivot_result`, `filter_result_rows`, `apply_recipe`, `run_saved_query`, `save_query`, `delete_connection`, `delete_saved_query`, and `export_result`.
- Intentional MCP contract changes: a visualization-only `apply_recipe` (no pivot and no worksheet) is a `validation` error; worksheet receipt column names are source columns, not display labels; `analyze-result` `result_id` is optional.
- Unknown-table suggestions rank visible tables by spelling similarity (edit distance / prefix) instead of alphabetical order.
- `run_query` / `assess_query` risk `reasons` include the same scoring evidence on allowed queries as on blocked queries.
- Empty `run_query` samples keep JDBC column types (instead of `"unknown"`) and omit `sample_unbounded` plus the large-limit warning when the result is known empty.
- Pivot dimension names use table-aware display labels for default, explicit, and recipe pivots (strip `{alias}__`; qualify collisions as `table.column`).
- Pivot measure names use the same table-aware display labels (`Sum amount`, `Max orders.id` on collision).
- Multi-dimension pivots emit one output column per row dimension; totals stay in the totaled dimension instead of collapsing into a single header.
- `filter_result_rows` `members` / `included_keys` matches actual cell values (`view`, `1`) as well as internal `TextCell:view` keys.
- Failure to parse a MySQL JSON plan, including Impossible WHERE / no matching const-table plans, no longer forces `confirmation_required` on ordinary gated SELECTs.
- `setup` / `connections add` refuse to save a connection when `SAFEDB_KEYCHAIN_BACKEND=disabled`; `connections test` then says to unset that override rather than add the connection again.
- Empty `run_query` samples drop the leftover material-payload risk score/reason.
- Duplicate “joins an additional relation” risk reasons collapse to one signal.
- Duplicate “high-row scan of a large table” risk reasons from a self-join collapse to one reason; both sides still count toward the score.
- Multi-dimension pivots no longer emit empty parent-group header rows with a null child and null measures, including when `show_subtotals` is false.
- A mismatched destructive confirmation no longer replaces a still-valid outstanding token.
- `filter_result_rows` documents that `members` takes `included_keys`, not `value`.
- `runQueryCore` fails closed with `QueryError.RiskGate` (`risk_gate`) when risk assessment is still pending (`AssessmentPending`).
- `LIKE` / `ILIKE` / `NOT LIKE ... ESCAPE '!'` round-trips through SQL parsing, `FilterSpec`, and `specToSql` / saved queries (and clears `likeEscape` when changing columns or operators in the Query Builder).

## 1.0.1

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.0.1` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.0.1-all.jar`; npm packages are stamped 1.0.1 at assemble time.

- History lists queries as they complete in this session, without restarting the app.
- Individual History entries can be deleted without clearing the rest of the list.
- New installs and settings with a missing or unrecognized theme value default to light mode; an explicitly saved dark theme still opens in dark mode.
- The SQL tab no longer shows instructional copy when no connection is selected.
- Query Builder timestamp filter values stay readable, and table-card column names are no longer squeezed by type labels at the default canvas width.
- Query Builder toolbar stays readable at the 960×600 minimum with the sidebar expanded: connection name and Run wrap as groups instead of stacking character-by-character.
- SQL workspace header Run stays readable at the 960×600 minimum: title, connection/schema pickers, and Run wrap as groups instead of stacking the Run label character-by-character.
- Filter chips stay fully visible at the default window width with the sidebar expanded, including IN-list wrapping and timestamp values.
- BETWEEN timestamp fields use the same readable width as single timestamps and keep from/and/to grouped when they wrap.
- Query Builder Query Options and Joins stay reachable at the 960×600 minimum with the sidebar expanded instead of being squeezed out of the canvas.
- Query Builder filters occupy a height-bounded scrolling strip above the canvas so IN chips cannot paint over table cards; Query Options stays on a non-scrolling button that opens a dialog.
- Filter operator dropdowns keep BETWEEN and the arrow readable instead of truncating to "BETW...".
- Table cards reveal column types once the card is wide enough, and the type label is no longer truncated at the reveal width.
- Wrapped filter values keep their remove buttons on the same line, and BETWEEN inputs stay together.
- Table-card column rows expose one accessible label per column toggle.

## 1.0.0

Desktop app, MCP server (`safe-db-mcp` / `@safe-db/mcp`), and shared query engine. Version is `1.0.0` in `build.gradle.kts`; the MCP fat JAR is `safe-db-mcp-1.0.0-all.jar`; npm packages are stamped 1.0.0 at assemble time.

- Connect timeout of ~10s via driver connect/login/socket properties plus an interruptible deadline. Auth failure and unreachable hosts are MCP error `connection`.
- Every MCP tool failure is JSON `{error, message, warnings}` with `isError=true`. Unknown extra arguments are `invalid_arguments`.
- `run_query` previews and `get_result_rows` pages stop around 32 KiB. Long cells end with `…[truncated]`. `page_truncated` plus `next_offset` when more sample rows remain.
- Risk gate: severity decides (High blocks at Standard, VeryHigh at Flexible). Postgres and MySQL cap EXPLAIN rows under LIMIT. Large join-side lookups score High. FK-without-index is ignored when a Limit keeps examined rows in the Low band. Disabled skips EXPLAIN. Plan-check timeout is a short `execution` error, not confirm.
- Checked-in fixtures include bulk `scan_events` (1M), `wide_rows`, `payload_rows`, and `event_notes`. Load and reload: [docs/testing.md](docs/testing.md).
