# MCP server

Stdio MCP server so agents can inspect schema and run SELECT queries through the same parser, validator, compiler, risk gate, and row/time caps as the desktop app. It maps tools onto [`SafeDbService`](../shared/src/main/kotlin/com/safedb/service/SafeDbService.kt). It does not reimplement JDBC, validation, or gating.

Install with npm. The package bundles a Temurin 25 jlink runtime, so the machine does not need Java:

```bash
# Interactive setup wizard (guided prompts or paste a connection string)
npx -y @safe-db/mcp setup

# Non-interactive setup
npx -y @safe-db/mcp setup --dialect mysql --database app --username readonly --password-file /absolute/path
```

MCP client config:

```json
{
  "mcpServers": {
    "safe-db": {
      "command": "npx",
      "args": ["-y", "@safe-db/mcp"]
    }
  }
}
```

Developer Gradle commands (`:mcp:run`, `:mcp:shadowJar`, `:mcp:assembleNpm`) stay in [testing.md](testing.md). Query-engine contracts stay in [query-engine.md](query-engine.md).

## Platforms

macOS arm64 (not x64), Windows x64, and glibc Linux (x64 and arm64). Alpine/musl is not supported. `@safe-db/mcp` bundles a jlink image of Eclipse Temurin 25, so Java does not need to be installed. The desktop app still rejects Linux in [`Main.kt`](../src/main/kotlin/com/safedb/Main.kt) before Compose.

MCP does not load a desktop `--launch-profile`. Transport is per connection (`--transport` on setup). Oracle TCPS still needs `--oracle-wallet`.

## Data directory and credentials

Non-secrets live in `connections.json` via [`ConfigStore`](../shared/src/main/kotlin/com/safedb/store/ConfigStore.kt). Passwords never go in that file, in MCP client config, in tool arguments, or in environment variables.

[`McpDataDirectory`](../mcp/src/main/kotlin/com/safedb/mcp/McpDataDirectory.kt) chooses the store:

| Platform | Data directory | Passwords |
| --- | --- | --- |
| Windows | `%APPDATA%\com.safedb.app` (shared with unpackaged desktop runs; the MSIX-packaged desktop app virtualizes `%APPDATA%` writes to `%LOCALAPPDATA%\Packages\Safedb_q22pzpqsf8v86\LocalCache\Roaming\com.safedb.app\`) | Windows Credential Manager, same fingerprint as the app |
| macOS | `~/Library/Application Support/com.safedb.mcp` | Owner-only files under `{dataDir}/credentials/`. Does not open Keychain and does not reuse desktop-app passwords. |
| Linux | `$XDG_DATA_HOME/com.safedb.mcp`, or `~/.local/share/com.safedb.mcp` | Same file store as macOS |

On Windows, Credential Manager is shared with the desktop app and unpackaged desktop runs share `%APPDATA%\com.safedb.app` (MSIX-packaged desktop writes are virtualized by Windows into the package's `LocalCache\Roaming` folder). On macOS, MCP connections are a separate store; do not assume the agent can use app Keychain items.

`SAFEDB_KEYCHAIN_BACKEND` remains a store-selection switch (including `disabled` for in-process tests). It is not how users pass connection details. `setup` / `connections add` refuse to save a connection when it is `disabled`, because passwords would exist only in that process's memory. If `connections test` then fails because that override is set, unset `SAFEDB_KEYCHAIN_BACKEND` so the saved password can be read; do not add the connection again.

`query_risk_gate`, `query_timeout_seconds`, `default_connection_id`, `default_schema`, and `blocked_schemas` come from `settings.json` in that same data directory (default gate `Standard`; default query timeout 10 seconds). All of them are configurable via `safe-db-mcp settings` (or by editing `settings.json`); on Windows (unpackaged desktop runs), `query_risk_gate`, `query_timeout_seconds`, `default_connection_id`, and `default_schema` are also configurable in the desktop Settings screen (`blocked_schemas` has no desktop UI control), and there is still no MCP tool to change them. `blocked_schemas` hides those schemas from the catalog tools and resources, and also makes `run_query`, `run_saved_query`, `assess_query`, and `save_query` reject SQL that names one (`validation`, `Schema 'x' is blocked`). On Windows, unpackaged desktop runs share that `settings.json` file; on macOS and Linux, MCP has its own `settings.json`.

## CLI

The binary is `safe-db-mcp`. With no arguments it speaks MCP JSON-RPC on stdin/stdout (stdout is reserved for protocol; logs go to stderr). Stdout is authoritative protocol output. Expected resource-not-found (`-32002`) and resource connection/credential failures (`-32003`) are answered on the wire without leaking secrets or SDK stack traces.

Add connections with the human CLI, not with tools. Passwords are never flags.

```text
safe-db-mcp
safe-db-mcp setup [options]
safe-db-mcp connections add [options]
safe-db-mcp connections list
safe-db-mcp connections delete <id>
safe-db-mcp connections test [<id>]
safe-db-mcp settings [show]
safe-db-mcp settings risk-gate <cautious|standard|flexible|disabled>
safe-db-mcp settings timeout <seconds>
safe-db-mcp settings default-connection <id> [--default-schema <schema>]
safe-db-mcp settings clear-default-connection
safe-db-mcp settings block-schema <schema>
safe-db-mcp settings unblock-schema <schema>
safe-db-mcp recipes list
safe-db-mcp recipes import /absolute/path/recipe.json
safe-db-mcp recipes export <recipe_id>
safe-db-mcp --version
```

Examples:

```text
safe-db-mcp setup
safe-db-mcp setup --dialect mysql --database app --username readonly --password-file /absolute/path
```

`setup` and `connections add` are the same command and share one flag-resolution and defaults model:

- **Full wizard on a TTY (no connection target flags `--dialect`, `--host`, `--port`, `--database`, `--username`, `--transport`, `--oracle-wallet`; `--name` and `--password-file` optional):** opens an interactive wizard with numbered dialect and per-dialect TLS transport menus or hidden connection-string paste (preserving only Safe DB's per-dialect allowlist of read-only driver parameters and warning when dropping secret-bearing, Safe DB–managed, or unsupported options), inline field validation, a review/edit step before testing, and an edit/retry loop if the live connection test fails (respecting `NO_COLOR`, `CLICOLOR=0`, `FORCE_COLOR=0`/`false`, and `TERM=dumb`).
- **Partial flags on a TTY:** pre-fills provided flags, applies standard defaults for omitted optional fields (`localhost`, dialect default port, `name = database` or a unique variant, host-inferred TLS), prompts only for missing required fields (`--dialect`, `--database`, `--username`, `--oracle-wallet` when Oracle TCPS is active, and password), and always shows the review screen before testing and saving.
- **Non-interactive (off a TTY, or on a TTY when all required fields plus `--password-file` are supplied):** applies defaults without prompting and exits `2` immediately on missing or invalid flags.

Both `--dialect` and `--transport` accept common aliases (such as `pg`, `postgresql`, `sqlserver`, `off`, `require`, or `verify-full`) in both flags and interactive prompts, and transport modes unsupported by a dialect are normalized to that dialect's equivalent mode. Canceling interactive setup with `Ctrl-D`, answering `n` at the review prompt, or choosing `Cancel without saving` prints `Setup canceled; nothing was saved.` and exits `130`; pressing `Ctrl-C` exits `130` immediately without printing that message (nothing is saved and terminal echo is restored). Both modes verify that the trimmed connection name is unique (ignoring case) before testing the connection (same ~10s driver connect timeout as the desktop app), then call `createConnection` (save failures after a successful test exit `1` directly without entering the connection-test retry loop). They refuse when `SAFEDB_KEYCHAIN_BACKEND=disabled` so a connection that cannot authenticate after the process exits is not saved. Connection IDs remain the keys for CLI commands and tools.

| Flag | Notes |
| --- | --- |
| `--name` | Defaults to the database name when omitted (interactive mode suggests a unique variant if already taken); an explicit blank `--name` is rejected |
| `--dialect` | `postgres`, `mysql`, `mssql`, `oracle`, or `db2` (also accepts aliases such as `pg`, `postgresql`, `sqlserver`, `oracledb`, `ibm db2`) |
| `--host` | Defaults to `localhost`; an explicit blank `--host` is rejected |
| `--port` | Dialect default when omitted |
| `--database` | Required (Oracle Easy Connect service name for Oracle); an explicit blank `--database` is rejected |
| `--username` | Required; an explicit blank `--username` is rejected |
| `--password-file` | Absolute path; one UTF-8 line; owner-only (`0600`). Setup copies the secret into the credential store. |
| `--transport` | `disabled`, `encrypt-only`, `verify-ca`, or `verify-identity` (also accepts aliases such as `off`, `require`, `verify-full`). Defaults from host location (`disabled` on local hosts, `verify-identity` remotely) and is normalized per dialect: SQL Server maps `verify-ca` to `verify-identity`, Oracle maps `encrypt-only` to `verify-ca`, and Db2 maps all TLS modes to `verify-identity` (`sslConnection=true` with JCC BASIC hostname checks). |
| `--oracle-wallet` | Absolute path; required for Oracle when transport is not `disabled` (an explicit blank `--oracle-wallet` is rejected). Db2 uses JVM trust and needs no wallet |

`--password`, `--password=...`, `-p`, and `-p=...` are rejected. Value-taking flags accept values starting with `-` (such as `--name -test` or `--default-schema -reporting`) unless the token is a known flag name. Do not put host, user, database, or password in environment variables.

`connections test [<id>]` tests one saved connection, or every saved connection when `<id>` is omitted, with the same ~10s driver connect timeout as `setup`. It prints `OK` or `FAIL` per connection and never prints a password. If `SAFEDB_KEYCHAIN_BACKEND=disabled` is overriding the persisted store, the `FAIL` message says to unset that variable rather than add the connection again.

`connections delete <id>` runs without a confirmation prompt, removes the connection along with its saved queries and query history from the store (on Windows, this deletes that connection's data from the shared safe-db store used by the desktop app as well), clears `default_connection_id` and `default_schema` in `settings.json` when it was the default, and removes it from `last_selected_schemas`.

`safe-db-mcp settings` with no subcommand is `settings show`. It prints `query_risk_gate`, `query_timeout_seconds`, `default_connection_id`, `default_schema`, and `blocked_schemas`. `risk-gate` writes the stored gate. `timeout` writes `query_timeout_seconds` as a whole number from 1 to 120; connect and schema introspection stay on their fixed limits. `default-connection` also stores the optional `--default-schema` (an explicit blank `--default-schema` is rejected); `clear-default-connection` clears both. `block-schema` appends a schema and `unblock-schema` removes it.

`recipes list` prints `id  name  defaultMode  N fields  updatedAt` per recipe, or `No recipes.` `recipes import` requires an absolute regular file (UTF-8, at most 1 MiB); the store validates and versions it, renames duplicates, and assigns a new id. `recipes export <recipe_id>` prints the recipe JSON to stdout. Recipes contain no credentials.

## Tools

Progressive catalog, then a gated query. Do not expect the full [`Schema`](../shared/src/main/kotlin/com/safedb/model/Schema.kt) or full [`QueryResult`](../shared/src/main/kotlin/com/safedb/model/Ir.kt) as a tool payload. No tool accepts a password or a URL with embedded credentials.

| Tool | Behavior |
| --- | --- |
| `list_connections` | Object `{connections: [...], total_count, truncated, next_offset?}` with `id`, `name`, `dialect`, `database`. Supports optional `offset` (default 0) and `limit` (default `LIST_DEFAULT_LIMIT` (100), cap `LIST_MAX_LIMIT` (200)). No secrets. `readOnlyHint`. |
| `delete_connection` | Delete a saved connection by `connection_id`, along with its saved queries and query history (on Windows, from the shared safe-db store used by the desktop app as well). First call returns `confirmation_required` with reasons and a confirmation object; show the user, then retry with that object. Do not auto-confirm or invent the object. Clears `default_connection_id` and `default_schema` in `settings.json` when it was the default, removes it from `last_selected_schemas`, and invalidates the schema cache for that id. `destructiveHint`. |
| `list_tables` | Object `{tables: [...], total_count, truncated, next_offset?}`; each table has `schema`, `name`, `qualified_name`, `size_class`, `column_count`. Supports optional `offset` (default 0) and `limit` (default `LIST_DEFAULT_LIMIT` (100), cap `LIST_MAX_LIMIT` (200)). The same object is returned as `structuredContent`; the payload is not a top-level array. Cached `getSchema` (5 min TTL, optional `refresh=true`). Honors `blocked_schemas` and built-in system catalogs; on Db2 also hides `EXPLAIN_*`, `ADVISE_*`, and `OBJECT_METRICS` internal catalog tables. Db2 `size_class` is `Unknown` when the catalog has no row statistics. `readOnlyHint`. |
| `describe_table` | `connection_id` + `schema` + `table` from `list_tables`. Exact match first, then case-insensitive; Oracle/Db2 catalog names are often uppercase. Columns (`name`, `data_type`, `nullable`, `join_eligible`), indexes, `foreign_keys`, and `incoming_foreign_keys` (source table and columns, cardinality, optionality). Same cache. Unknown → `not_found` with up to 5 suggested tables similar to the requested name (edit distance / prefix); a case-only ambiguity → `invalid_arguments` listing both names. Blocked/system schemas stay `not_found`. `readOnlyHint`. |
| `search_catalog` | Case-insensitive substring search of the cached catalog across table and schema names, column names and types, index names and key columns, and foreign-key names, columns, and referenced tables. `limit` defaults to `SEARCH_CATALOG_DEFAULT_LIMIT` (25) and caps at `SEARCH_CATALOG_MAX_LIMIT` (50). Returns `{query, match_count, truncated, matches: [...]}` where `match_count` is before the limit and each match includes `matched_columns`, `matched_indexes`, and `matched_foreign_keys`. Honors `blocked_schemas`; same cache and `refresh`. `readOnlyHint`. |
| `find_join_paths` | Without `to_table`, returns `{from_table, neighbors, total_count, truncated, next_offset?}`: direct neighbors of `from_table` with `foreign_key` or `indexed_columns` edges, column pairs, an `on_clause`, and FK cardinality and optionality, paged with optional `offset` (default 0) and `limit` (default `LIST_DEFAULT_LIMIT` (100), cap `LIST_MAX_LIMIT` (200)). `offset` and `limit` apply only when `to_table` is omitted. With `to_table`, they are ignored, including invalid values, and the result is `{from_table, to_table, paths}`: up to 10 paths of at most `max_hops` (default `FIND_JOIN_PATHS_DEFAULT_HOPS` (2), max `FIND_JOIN_PATHS_MAX_HOPS` (3)). Optional `foreign_key_only` (default false) excludes `indexed_columns` candidates. Tables accept `schema.table` or `table`; unqualified names follow `default_schema` precedence (explicit argument, then `settings.json` when `default_connection_id` matches, then a unique visible table). Honors `blocked_schemas`; same cache and `refresh`. `readOnlyHint`. |
| `assess_query` | Dry-run a `SELECT` on a saved connection via `SafeDbService.assessQueryWithSchema` (single fresh schema introspection): parse, validate, compile, run `EXPLAIN`, and evaluate the risk gate and confirmation requirements without executing the `SELECT` or writing query history. Returns `dialect`, `columns`, `compiled_sql`, `parameter_count`, `warnings`, a slim `risk` summary, and `confirmation_required` with reasons when confirmation would be required. Rejects tables in `blocked_schemas` schemas with `validation` (`Schema 'x' is blocked`); a system/catalog schema is not in the introspected catalog and fails `parse` (`Schema 'x' not found.`). Unless the risk gate is `Disabled`, Oracle and Db2 `EXPLAIN` write and delete plan-table rows during assessment (`readOnlyHint` is `false`). |
| `run_query` | `connection_id` and `sql`. Optional `default_schema`: schema used when a table name has no prefix. Copy `list_tables.tables[].schema` for this connection (MySQL: usually the database name). Omit when every table is already `schema.table`. Not filled from `connection.database`. If the argument is omitted, [`settingsDefaultSchema`](../mcp/src/main/kotlin/com/safedb/mcp/QueryToolSupport.kt) uses `default_schema` from `settings.json` only when `default_connection_id` is this connection; any other connection does not inherit it. An explicit `default_schema` argument always wins. Accepted SQL matches the desktop app ([query-engine.md](query-engine.md)); compiled columns are `table__column`. Tables in `blocked_schemas` schemas fail `validation` (`Schema 'x' is blocked`), not just the catalog tools; system/catalog schemas (`information_schema`, `sys`, `SYSCAT`) are not in the introspected catalog and fail `parse` (`Schema 'x' not found.`). Runs via `SafeDbService.runQueryWithSchema` (single fresh schema introspection to parse SQL to `QuerySpec` and execute). Receipt, not the grid, including `dialect` and the sample-cap fields. No tool annotations. |
| `get_result_rows` | Page the in-memory sample for a `result_id`. `offset` default 0 (negative clamps to 0). `limit` default 50, hard cap 50; 0 or negative is `invalid_arguments`. Pages also stop around 32 KiB; long cell values are truncated with `…[truncated]`. `page_truncated` plus `next_offset` when more sample rows remain. Unknown or expired → `not_found`. `readOnlyHint`. |
| `summarize_result` | Per-column stats on that same sample. Echoes `sample_capped` when the original fetch was capped. Unknown or expired → `not_found`. `readOnlyHint`. |
| `pivot_result` | Pivot the in-memory sample by `result_id` with `row_dimensions`, `column_dimensions`, `measures`, `filters`, and `sort`; the same `:shared` Explore pivot engine as the desktop app. With no dimensions or measures it uses a default row count pivot, which adds a `Total` row; its measure column keeps the default `Count` name. Dimension and measure output names are table-aware display labels (see below). Each row dimension is its own output column. A measure's `label` names the output column (defaults to the function label); `alias` is for formulas and `sort.measure_alias`. Formula expressions reference measure aliases in square brackets (`[alias]`, e.g. `"[sum_total] / [row_count]"`); `fn` may be omitted when `formula` is provided. Numeric bin `grouping` requires a positive `bin_size` and numeric `bin_start`; `members` filters require non-empty `included_keys`; `top`/`bottom` filters require `count >= 1`. Use receipt column names verbatim (dialect casing) as inputs. Returns pivoted columns (deduplicating duplicate output column names as `<name>_2`, `<name>_3`, etc. across `columns` and `rows`), `row_count`, `pivot_truncated`, warnings, and at most 50 rows / 32 KiB. Unknown or expired → `not_found`. `readOnlyHint`. |
| `filter_result_rows` | Filter, sort, project, and page the in-memory sample by `result_id` using the `:shared` worksheet engine. Per-op filter keys and required fields are enforced: `members` requires non-empty `included_keys` (and rejects `value`) using actual cell values (`"view"`, `"1"`; internal keys such as `TextCell:view` still match), `between` requires `value` and `second_value`, `is_null`/`is_not_null` reject value fields, and comparison ops require `value`. `sorts` accept `column` and `asc`/`desc`; `columns` limits the projection. Use receipt column names verbatim (dialect casing); an unknown column reports the known columns. `offset` defaults to 0 and `limit` defaults to and caps at 50. `matched_row_count` is after filtering; `sample_row_count` is the stored sample size. Unknown or expired → `not_found`. `readOnlyHint`. |
| `export_result` | Write the original stored sample from `run_query` or `run_saved_query` to an owner-only CSV under `{dataDir}/exports/`. A `result_id` echoed by another tool still exports the source sample, not filtered, projected, or pivoted output. Optional `filename`: after trimming, use only ASCII letters, digits, dots, underscores, and dashes, with no leading or trailing dot. A `.csv` suffix is appended unless already present (case-insensitive); omitted or blank defaults to `<result_id>.csv`. Returns `result_id`, `file_path`, `row_count`, `bytes`, and `sample_capped` when capped. Unknown or expired → `not_found`. |
| `list_saved_queries` | Object `{saved_queries: [...], total_count, truncated, next_offset?}` from the store (on Windows, the shared store also used by the desktop app) as `id`, `name`, `connection_id`, `sql`, `tables`, and `created_at`. Optional `connection_id` filter, plus `offset` (default 0) and `limit` (default `LIST_DEFAULT_LIMIT` (100), cap `LIST_MAX_LIMIT` (200)). `readOnlyHint`. |
| `run_saved_query` | Run a saved query by `query_id` on its saved connection. Accepts the same confirmation object as `run_query` and returns a `run_query`-style receipt (including `dialect` and the sample-cap fields) with `result_id`. Tables in `blocked_schemas` or system/catalog schemas fail `validation` (`Schema 'x' is blocked` / `Schema 'x' is blocked (system/catalog schema)`). Unknown `query_id` → `not_found`. |
| `save_query` | Validate and save a `SELECT` for a connection with `name`, `sql`, and optional `default_schema`. Rejects the same SQL as `run_query`. Returns the saved query summary. |
| `delete_saved_query` | Delete a saved query by `query_id` (on Windows, from the shared safe-db store used by the desktop app as well). First call returns `confirmation_required`; show the reasons, then retry with the returned confirmation object. Do not auto-confirm or invent the object. `destructiveHint`. |
| `list_recipes` | Object `{recipes: [...], total_count, truncated, next_offset?}` of Explore recipes from the store (on Windows, the shared store also used by the desktop app) as `id`, `name`, `description`, `default_mode`, `required_fields`, and `updated_at`. Supports optional `offset` (default 0) and `limit` (default `LIST_DEFAULT_LIMIT` (100), cap `LIST_MAX_LIMIT` (200)). `readOnlyHint`. |
| `apply_recipe` | Apply a saved Explore recipe (`recipe_id` from `list_recipes`) to the in-memory sample for a `result_id`. `mode` is `pivot` or `worksheet`; when omitted it follows the recipe, and a visualization recipe uses its pivot config if present, otherwise its worksheet config, otherwise `validation`. Requesting an unconfigured `mode` (e.g. `worksheet` on a pivot-only recipe) returns `validation`. `field_mapping` maps required recipe columns to result columns; a key that is not a recipe required field, or a value that is not a result column, is `invalid_arguments`. A mapping to a column of an incompatible type (e.g. a `bool` recipe field and Oracle `NUMBER` or Db2 `SMALLINT`) is not rejected as such; it falls back to auto-matching, and the field is reported as unresolved in the `validation` error. Auto-matching matches exact column names case-sensitively first, then falls back to unique case-insensitive label and `source_table` matching (with compatible data types), so recipes saved against lowercase columns can auto-match Oracle/Db2 uppercase columns (`ORDERS__STATUS`) when types are compatible; pass `field_mapping` when type families differ (e.g. `bool` vs Oracle `NUMBER` / Db2 `SMALLINT`) or labels are ambiguous. Worksheet mode projects through the recipe's `columnLayout` (omitting hidden columns and preserving configured column order), prepends a `group` column containing group/total labels on grouped worksheets, and summarizes calculation errors only for visible columns. Returns the pivoted or worksheet columns (deduplicating duplicate output column names as `<name>_2`, `<name>_3`, etc. across `columns` and `rows`), `row_count`, truncation flag, warnings, and rows. Receipt column `name` in worksheet mode is the source column, or the layout id when there is no source column (calculations); display labels are not the receipt name. Unknown `result_id` or `recipe_id` → `not_found`. `readOnlyHint`. |
| `list_query_history` | Recent query history from the store (on Windows, the shared store also used by the desktop app) as `id`, `connection_id`, `connection_name`, `sql`, `row_count`, `warnings`, optional `error`, `timestamp`, and optional risk fields. Optional `connection_id` filter. `limit` defaults to `HISTORY_DEFAULT_LIMIT` (20) and caps at `HISTORY_MAX_LIMIT` (50); 0 or negative is `invalid_arguments`. `readOnlyHint`. |

`default_schema` selection across tools: an explicit `default_schema` argument always wins; otherwise `settings.json` `default_schema` is used only when `default_connection_id` equals this `connection_id`; `find_join_paths` then falls back to a unique visible table of that name. No tool fills `default_schema` from `connection.database`.

Initialize includes a short `instructions` string: add connections with the CLI; start with `list_connections`; pass `id` as `connection_id`; pass `default_schema` from `list_tables.tables[].schema` for unqualified SQL; page with `result_id`; two-step `confirmation_required` applies to gated/destructive tools (`run_query`, `run_saved_query`, `delete_connection`, `delete_saved_query`); never send passwords. Tool list capability is `listChanged: false`.

Page with `get_result_rows`, summarize with `summarize_result`, pivot with `pivot_result`, filter with `filter_result_rows`, or export with `export_result`. Results expire after 30 minutes (16 entries, 32 MiB).

`pivot_result` returns `invalid_arguments` for duplicate measure aliases, unresolved measure aliases used in measure sorts (including dimension value sorts) or value filters, and comparison bounds in value filters that are not finite decimals. `apply_recipe` in pivot mode runs the same validation and returns `validation` for these errors. Pivot measures that use decimal arithmetic (such as `sum`) skip non-finite inputs with a warning.

Worksheet filtering and sorting compare text in numeric-typed columns numerically, including infinity. `apply_recipe` in worksheet mode includes summarized calculation errors in `warnings`.

### Casing, catalog resolution, and envelopes

Oracle and Db2 return uppercase catalog names. Copy `list_tables` values exactly; lookups are exact-match first, then case-insensitive. Two quoted identifiers that differ only by case make a reference ambiguous: `invalid_arguments` with both names (`Table reference is ambiguous: public.Foo, public.FOO`). An unknown table is `not_found` with up to 5 visible suggestions similar to the typed name (`Table not found. Suggested tables: public.customers` for `custmers`); unrelated catalog names are not listed. Blocked and system schemas stay `not_found` and are not suggested.

Result columns use dialect casing (`customers__id` vs `CUSTOMERS__ID`). The compiled alias is `{alias}__{column}`; `alias` defaults to the table name, so `FROM orders o` yields `o__id`. Pass receipt names verbatim to `filter_result_rows`, `pivot_result`, and `sorts`. Unknown-column errors list the known columns, sorted and capped at 8 (`Unknown column 'customers__id'. Known columns: CUSTOMERS__EMAIL, CUSTOMERS__ID`).

Pivot and recipe dimension and measure *output* names are table-aware display labels of those receipt columns, for default, explicit, and recipe pivots alike: the `{alias}__` prefix is stripped (`big_events__event_name` → `event_name`, `o__id` → `id`). When two result columns would share a label, they are qualified as `table.column` (`customers.id`, `orders.id`). An explicit dimension or measure `label` still wins. Measure columns keep their function label with that display name (`Count`, `Sum amount`, `Sum big_events.amount` on collision, `Max orders.id`). Each row dimension is its own output column; totals rows keep a totals label in the totaled dimension (`Total`, `1 total`) and do not mix child values into a parent dimension column. Parent groups do not emit an empty header row with a null child and null measures; leaf rows repeat the parent value, and requested subtotals/totals stay in the totaled dimension.

`list_tables`, `describe_table`, `run_query`, and `find_join_paths` return JSON objects; `list_tables` wraps its rows as `{tables: [...], total_count, truncated, next_offset?}`. `find_join_paths` is `{from_table, neighbors, total_count, truncated, next_offset?}` without `to_table` and `{from_table, to_table, paths}` with it. `offset` and `limit` apply only without `to_table`:

```json
{ "from_table": "public.orders", "neighbors": [
  { "from_schema": "public", "from_table": "orders", "to_schema": "public", "to_table": "customers",
    "kind": "foreign_key", "columns": [{ "left_column": "customer_id", "right_column": "id" }],
    "on_clause": "public.orders.customer_id = public.customers.id", "cardinality": "ManyToOne" } ],
  "total_count": 1, "truncated": false }
```

```json
{ "from_table": "public.orders", "to_table": "public.customers",
  "paths": [{ "hops": 1, "steps": [{ "from_table": "orders", "to_table": "customers", "kind": "foreign_key" }] }] }
```

The default `pivot_result` adds a `Total` row and keeps the `Count` measure name:

```json
{ "columns": [{ "name": "region", "data_type": "text" }, { "name": "Count", "data_type": "int8" }],
  "row_count": 3, "pivot_truncated": false, "warnings": [],
  "rows": [{ "region": "EU", "Count": 2 }, { "region": "US", "Count": 5 }, { "region": "Total", "Count": 7 }] }
```

Db2 `EXPLAIN_*`, `ADVISE_*`, and `OBJECT_METRICS` internal tables are hidden from `list_tables`, `search_catalog`, `describe_table`, `find_join_paths`, and the tables resource. They stay queryable through `run_query` when named explicitly; there is no `include_internal` flag.

All 19 object tools return `structuredContent` equal to their JSON text and publish `outputSchema`: `list_connections`, `list_tables`, `describe_table`, `search_catalog`, `find_join_paths`, `run_query`, `assess_query`, `get_result_rows`, `summarize_result`, `pivot_result`, `filter_result_rows`, `list_saved_queries`, `list_recipes`, `apply_recipe`, `run_saved_query`, `save_query`, `delete_connection`, `delete_saved_query`, and `export_result`. The 1 remaining array tool (`list_query_history`) stays text-only without `outputSchema`.

Constants (change the constant and update this page in the same change):

| Constant | Value | File |
| --- | --- | --- |
| `LIST_DEFAULT_LIMIT` | 100 | [`McpRuntime.kt`](../mcp/src/main/kotlin/com/safedb/mcp/McpRuntime.kt) |
| `LIST_MAX_LIMIT` | 200 | [`McpRuntime.kt`](../mcp/src/main/kotlin/com/safedb/mcp/McpRuntime.kt) |
| `SCHEMA_CACHE_TTL_MS` | 5 minutes | [`SchemaCache.kt`](../mcp/src/main/kotlin/com/safedb/mcp/SchemaCache.kt) |
| `PREVIEW_ROW_LIMIT` | 10 rows | [`ResultPreview.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultPreview.kt) |
| `GET_RESULT_ROWS_MAX` | 50 rows | [`ResultPreview.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultPreview.kt) |
| `MCP_PAYLOAD_MAX_BYTES` | 32 KiB | [`ResultPreview.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultPreview.kt) |
| `MCP_CELL_MAX_BYTES` | 512 bytes, then `…[truncated]` | [`ResultPreview.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultPreview.kt) |
| `RESULT_STORE_TTL_MS` | 30 minutes | [`ResultStore.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultStore.kt) |
| `RESULT_STORE_MAX_ENTRIES` | 16 | [`ResultStore.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultStore.kt) |
| `RESULT_STORE_MAX_BYTES` | 32 MiB | [`ResultStore.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultStore.kt) |
| `DISTINCT_VALUE_LIMIT` | 8 values | [`ResultSummary.kt`](../mcp/src/main/kotlin/com/safedb/mcp/ResultSummary.kt) |
| `SEARCH_CATALOG_DEFAULT_LIMIT` | 25 | [`SchemaTools.kt`](../mcp/src/main/kotlin/com/safedb/mcp/SchemaTools.kt) |
| `SEARCH_CATALOG_MAX_LIMIT` | 50 | [`SchemaTools.kt`](../mcp/src/main/kotlin/com/safedb/mcp/SchemaTools.kt) |
| `FIND_JOIN_PATHS_DEFAULT_HOPS` | 2 | [`SchemaRelationships.kt`](../shared/src/main/kotlin/com/safedb/schema/SchemaRelationships.kt) |
| `FIND_JOIN_PATHS_MAX_HOPS` | 3 | [`SchemaRelationships.kt`](../shared/src/main/kotlin/com/safedb/schema/SchemaRelationships.kt) |
| `FIND_JOIN_PATHS_MAX_RESULTS` | 10 | [`SchemaRelationships.kt`](../shared/src/main/kotlin/com/safedb/schema/SchemaRelationships.kt) |
| `HISTORY_DEFAULT_LIMIT` | 20 | [`WorkspaceTools.kt`](../mcp/src/main/kotlin/com/safedb/mcp/WorkspaceTools.kt) |
| `HISTORY_MAX_LIMIT` | 50 | [`WorkspaceTools.kt`](../mcp/src/main/kotlin/com/safedb/mcp/WorkspaceTools.kt) |

List/describe cache a `Schema` per connection in the MCP process. `run_query` and `assess_query` do not use that cache for the risk gate: they use `SafeDbService.runQueryWithSchema` and `SafeDbService.assessQueryWithSchema`, each performing one fresh schema introspection per call.

## Resources and prompts

Resources return bounded JSON objects matching the tools and share the schema cache and `blocked_schemas`:

| Resource | Contents |
| --- | --- |
| `safedb://connections` | `{connections: [...], total_count, truncated}` capped at `LIST_MAX_LIMIT` (200) saved connections (`id`, `name`, `dialect`, `database`). No secrets. |
| `safedb://connections/{connection_id}/tables` | `{tables: [...], total_count, truncated}` capped at `LIST_MAX_LIMIT` (200) tables for one connection, with `schema`, `name`, `qualified_name`, `size_class`, and `column_count` (matching `list_tables`). Honors `blocked_schemas`; omits Db2 `EXPLAIN_*`, `ADVISE_*`, and `OBJECT_METRICS` internal tables. Unknown connection → MCP resource-not-found (`-32002`); invalid saved connection settings, connection failures, or credential lookup failures → `-32003` with `data: {"error": "connection_failed"}`. |
| `safedb://results/{result_id}/summary` | Column summary of the in-memory sample: `row_count`, `sample_capped`, and per-column `null_count`, min/max, and distinct values. Unknown or expired `result_id` → MCP resource-not-found (`-32002`). |

Unexpected resource errors log only the exception class name to stderr and return internal error (`-32603`).

Prompts provide a short guided workflow:

| Prompt | Arguments | Behavior |
| --- | --- | --- |
| `explore-database` | Optional `connection_id` | List connections and tables, describe tables, search the catalog, find join paths, assess a `SELECT`, then run it and page or summarize the sample. |
| `analyze-result` | Optional `result_id` | Summarize, pivot, filter, or apply a saved recipe to a fetched sample, and optionally export the original sample to CSV. When `result_id` is missing, run `run_query` first. |

Resource and prompt list capability is `listChanged: false`; resource subscriptions are not supported.

## `run_query` receipt

A successful call returns JSON with:

- `dialect` (`Postgres`, `MySql`, `Mssql`, `Oracle`, `Db2`).
- `columns` (`name`, `data_type`). Names are `table__column` (the compiled result alias) in dialect casing, e.g. `customers__id` or `CUSTOMERS__ID`.
- `row_count`, `preview_truncated`, `warnings`
- `sample_capped` when the fetched sample hit a caller `LIMIT` or the encoded-byte budget (omitted when false). `sample_cap_reason` is then `sql_limit` or `byte_budget`. `sample_unbounded` is true when the original SQL omitted `LIMIT` and the sample is non-empty (omitted when false, including zero-row results). A row-limit stop names that `LIMIT` and says to raise it or add filters. A byte-budget stop, including a query that omitted `LIMIT`, says to add filters or select fewer columns. Raising `LIMIT` does not read past the budget. Zero-row receipts keep JDBC column types (the same types `assess_query` reports), omit the large-result-limits warning, and drop a leftover material-payload risk score/reason.
- `risk`: `state`, `severity`, `score`, `effective_gate`, `reasons`, `plan_status`. `reasons` are the same scoring evidence on allowed queries as on blocked queries (empty only when there is no scoring evidence, such as Minimal with no signals).
- `preview`: about 10 flattened rows (`null` / bool / number / string; binary as base64), also stopped at the 32 KiB payload budget. Long cells end with `…[truncated]`. Not tagged `ResultCell` objects.
- Oracle `NUMBER` and MySQL `BIGINT UNSIGNED` values are JSON strings, not JSON numbers, in `preview` and paged rows, so exact precision survives (smaller MySQL `UNSIGNED` integer types decode as JSON numbers).
- `result_id` for later paging and summary

Read `sample_capped`, `sample_cap_reason`, and `sample_unbounded` instead of string-matching warning text.

```json
{
  "dialect": "Postgres",
  "columns": [{ "name": "customers__id", "data_type": "int4" }],
  "row_count": 1,
  "sample_capped": true,
  "sample_cap_reason": "sql_limit",
  "warnings": ["This sample is the full fetch (LIMIT 100); paging does not get more table rows. Raise LIMIT or add filters."],
  "risk": { "state": "Allowed", "severity": "Minimal", "score": 0, "effective_gate": "Standard", "reasons": [], "plan_status": "Available" },
  "preview": [{ "customers__id": 1 }],
  "preview_truncated": false,
  "result_id": "res_01"
}
```

`sample_capped` is the engine byte or caller `LIMIT` cap from [query-engine.md](query-engine.md). `preview_truncated` is true when the preview is shorter than `row_count` or cells were truncated to the MCP cell budget. A positive SQL limit is kept up to the maximum 32-bit integer; a larger whole number clamps. Omitting `LIMIT` is the same as the builder's ALL choice and emits no SQL row limit. The client reads with a statement fetch size and stops at `MAX_RESULT_BYTES` (10 MiB encoded). The receipt does not include the full sample.

Accepted and rejected SQL are the same as the desktop app. Unknown extra arguments, including a stray `spec`, are `invalid_arguments`; agents send `sql`.

### Errors

Every tool error is JSON `{error, message, warnings}` with `isError=true`. Extra keys `risk` / `reasons` / `confirmation` are omitted when unused (never sent as `null`):

| `error` | What to do |
| --- | --- |
| `invalid_arguments` | Missing required fields, unknown extra arguments (the message names the argument), wrong JSON types (`sql` must be a string, `refresh` a boolean, `limit` a positive integer — values over each tool's cap clamp), or a malformed `confirmation` object. |
| `not_found` | Unknown tool, connection, table, saved query, recipe, or expired/unknown `result_id`. |
| `parse` | Fix `sql`. Unqualified tables: pass `default_schema` from `list_tables.tables[].schema`, or qualify as `schema.table`. Aggregates: run the base query, then `summarize_result`. |
| `validation` / `compilation` / `execution` | Same meanings as [`QueryError`](../shared/src/main/kotlin/com/safedb/query/QueryCore.kt). Plan-check timeout or connection/I/O failure is `execution` with a short message (no driver dump), not a confirm prompt. |
| `risk_gate` | Includes a slim `risk` summary. Rewrite the query. Do not retry the same query. |
| `confirmation_required` | Includes `reasons` and a `confirmation` object. Show the reasons to the user, then retry the same tool (`run_query`, `run_saved_query`, `delete_connection`, or `delete_saved_query`) with that object. Do not auto-confirm. Do not invent the object. Confirmations are bound to the SQL and connection; tampered objects are rejected. Because MCP confirmations are protocol payloads without elicitation, the server cannot verify whether a human or the model/client approved a confirmation replay. A plan-check timeout is not this error. Failure to parse a MySQL `EXPLAIN FORMAT=JSON` plan (including Impossible WHERE / no matching const row) is not this error: the query runs under static risk. |
| `connection` | Invalid saved connection settings (such as a blocked or unsupported driver parameter), missing credentials, auth failure, a TLS handshake failure (the message says to check the transport setting), or the host could not be reached (including connect timeout). |
| `internal` | Unexpected store or runtime failure. |

## Result store

[`ResultStore`](../mcp/src/main/kotlin/com/safedb/mcp/ResultStore.kt) keeps the fetched `QueryResult` in process under `result_id` (30 min TTL, last 16, 32 MiB JSONL cap, access-order LRU). That is the MCP analogue of the Explore sample.

On put it also writes `{dataDir}/results/{result_id}.jsonl` for LRU accounting: one flattened object per row, owner-only. JSONL write failure does not fail the query: `result_id` and the in-memory sample remain, and the entry still counts toward the 32 MiB cap via its estimated UTF-8 in-memory size (columns and rows, at least 1 byte). The path is not in the receipt. Evict/expire deletes the file. `{dataDir}/results/*.jsonl` is an ephemeral LRU/TTL cache wiped when the store is constructed (process start).

`export_result` writes owner-only CSV files to `{dataDir}/exports/`, outside that cache. Exported files persist across in-memory sample expiry/eviction and MCP restarts; constructing `ResultStore` does not touch `exports/`.

`get_result_rows` pages the in-memory sample, not the file. A page stops at 50 rows or about 32 KiB, whichever comes first. Long cell values are truncated with `…[truncated]`. `page_truncated` is true when more of the in-memory sample remains; `next_offset` is then the offset to request next (omitted on the last page). It does not echo `sample_capped`.

`summarize_result` reports per-column `null_count`, min/max, and up to 8 distinct flattened values (`distinct_truncated` if more). Numeric bounds order negative infinity below finite numbers and positive infinity above them, for floats and numeric-typed text. `NaN` and unparseable numeric text are excluded from bounds. Other text is ordered lexicographically; boolean bounds are supported. Bounds are omitted for binary columns and when there are no comparable values. `summarize_result` echoes `sample_capped` (omitted when false) from the original query.

## Not in 1.2.2

- Sharing macOS Keychain items with the signed desktop app
- MCP tools that add or update a connection
- MCP tools that change settings
- Environment variables for host, user, database, or password
- Dumping full `Schema` or full `QueryResult` into tool JSON
- MCP elicitation
- Desktop Conveyor / MSI / DMG as the MCP install path
