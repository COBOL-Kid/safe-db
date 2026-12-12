# @safe-db/mcp

**Protected by default. Agents welcome.**

Read-only MCP access for production databases. Plan-scored queries, local analysis, zero exposed credentials.

`PostgreSQL · MySQL · SQL Server · Oracle · Db2`

[Website](https://safe-db.dev) · [MCP Overview](https://safe-db.dev/mcp) · [Setup & Reference](https://safe-db.dev/docs/mcp) · [Limits & Risk Model](https://safe-db.dev/docs/limits-and-risk) · [Desktop App](https://safe-db.dev/desktop)

---

## Quick start

Add a connection once from the CLI (interactive wizard or connection-string paste):

```bash
npx -y @safe-db/mcp setup
```

Or configure non-interactively with a password file:

```bash
npx -y @safe-db/mcp setup \
  --dialect mysql \
  --database app \
  --username readonly \
  --password-file /absolute/path
```

Point your MCP client at the server (no credentials in client config):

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

You can also install globally (`npm install -g @safe-db/mcp`) and run `safe-db-mcp` directly.

## Scored before it runs. Bounded when it returns.

Every query goes through the same [safe-db](https://safe-db.dev) parser, validator, compiler, and risk gate as the desktop app. Each request compiles to one parameter-bound `SELECT` and is scored against its execution plan before running. Writes are rejected up front, and `run_query` returns a compact preview receipt so agents analyze samples locally without flooding context.

| Guardrail | Behavior |
| --- | --- |
| **SQL limit** | Explicit `LIMIT` kept; otherwise capped by size. |
| **Sample ceiling** | 10 MiB encoded max, 10s default timeout (configurable 1–120s). |
| **Receipt preview** | ~10 rows plus `result_id`; paging reads the same sample. |
| **Local retention** | 30 minutes in memory; CSV exports persist. |

## Twenty tools, one disciplined workflow

Discover schema, score queries, fetch once, analyze locally.

| Stage | What it does | Tools |
| --- | --- | --- |
| **Discover** | Inspect tables, columns, indexes, foreign keys, and multi-hop join paths. | `list_tables`, `describe_table`, `search_catalog`, `find_join_paths` |
| **Assess & Run** | Dry-run against `EXPLAIN` and the risk gate, then fetch a bounded receipt. | `assess_query`, `run_query`, `run_saved_query` |
| **Analyze Locally** | Page rows, compute column stats, pivot with calculated measures, filter/sort/project, apply saved Explore recipes, or export CSV. | `get_result_rows`, `summarize_result`, `pivot_result`, `filter_result_rows`, `apply_recipe`, `export_result` |
| **Reuse & History** | Manage saved queries, inspect run history, reuse shared desktop recipes, and remove entries with two-step confirmation. | `list_connections`, `save_query`, `list_saved_queries`, `delete_saved_query`, `list_recipes`, `list_query_history`, `delete_connection` |

See the full tool reference, receipt format, and error codes at [safe-db.dev/docs/mcp](https://safe-db.dev/docs/mcp).

## Context-ready resources and prompts

Read connections, visible tables, and result summaries without extra tool calls:

| Resource URI | Contents |
| --- | --- |
| `safedb://connections` | Saved connections, passwords stripped. |
| `safedb://connections/{connection_id}/tables` | Visible tables, blocked schemas excluded. |
| `safedb://results/{result_id}/summary` | Row counts, nulls, ranges, and distinct values. |

Built-in prompts guide end-to-end workflows:

- **`explore-database`** — Discover tables, columns, and joins, assess a `SELECT`, run it, and inspect the sample.
- **`analyze-result`** — Summarize, pivot, filter, apply a recipe, and optionally export the sample to CSV.

## Zero credentials in your agent config

Connections, safety settings, and recipes are managed by a person at the CLI—never by MCP tools and never through environment variables or client config. Agents reference connection IDs only and cannot view passwords or relax safety limits. Secrets stay in Windows Credential Manager or owner-only local files on macOS and Linux.

```bash
# Connections
npx -y @safe-db/mcp setup
npx -y @safe-db/mcp connections list
npx -y @safe-db/mcp connections test [<id>]
npx -y @safe-db/mcp connections delete <id>

# Safety & defaults (risk gate, timeout, default connection/schema, blocked schemas)
npx -y @safe-db/mcp settings show
npx -y @safe-db/mcp settings risk-gate <cautious|standard|flexible|disabled>
npx -y @safe-db/mcp settings timeout <seconds>
npx -y @safe-db/mcp settings default-connection <id> [--default-schema <schema>]
npx -y @safe-db/mcp settings block-schema <schema>

# Shared Explore recipes
npx -y @safe-db/mcp recipes list
npx -y @safe-db/mcp recipes import /absolute/path/recipe.json
npx -y @safe-db/mcp recipes export <recipe_id>
```

## One command, zero runtime setup

Bundled Eclipse Temurin 25 jlink runtime and JDBC drivers—no Java installation required.

`macOS arm64 · Windows x64 · Linux x64 · Linux arm64`

Requires glibc on Linux (Alpine/musl is not supported) and Node.js 18+.

## License

[Apache-2.0](https://github.com/COBOL-Kid/safe-db/blob/main/LICENSE.txt)
