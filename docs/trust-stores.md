# External trust stores

This page is the launch-profile schema, fail-closed startup, and how to verify it. End-user TLS copy lives at [https://safe-db.dev/docs](https://safe-db.dev/docs).

Managed installations can load a PKCS12 trust store at startup without putting its path or password in a saved connection. The selected profile is read after the supported-platform check but before Compose, JDBC, the credential session, or the data directory initializes; an invalid profile fails startup rather than weakening trust. The MCP server does not load a launch profile; TLS there is per connection (`--transport`, and `--oracle-wallet` for Oracle). See [mcp.md](mcp.md).

## Profile and launch

Copy a packaged template from `packaging/resources/common/trust-profiles/` outside the application installation, then launch with an absolute path:

```text
safe-db --launch-profile /absolute/path/to/production.json
```

Profiles use schema version 1. `trustStore.type` is `PKCS12`; profile, store, and password-file paths must be absolute readable regular files; unknown fields are rejected. The launch command accepts no other application arguments.

```json
{
  "schemaVersion": 1,
  "trustStore": {
    "type": "PKCS12",
    "path": "/absolute/path/to/company-roots.p12",
    "password": { "source": "credentialStore", "reference": "company-roots" }
  }
}
```

For a protected password file, replace `password` with:

```json
{ "source": "file", "path": "/absolute/path/to/company-roots.password" }
```

`credentialStore` requires a nonblank `reference` and no path; `file` requires a path and no reference. The macOS package includes `launch-safe-db-managed.sh`; the Windows package includes `Launch-SafeDbManaged.ps1`.

## Password provisioning

For `credentialStore`, create a generic platform credential with service `com.safedb.app.trust-store` and the profile reference as its account. Windows uses the target `service|account`; macOS uses the same values as service and account. Use Keychain, Credential Manager, MDM, or a secret-management workflow, not command history. This lookup uses the strict platform backend and never falls back to the in-memory connection store, including when `SAFEDB_KEYCHAIN_BACKEND=disabled` is set for development or CI.

For `file`, store one UTF-8 line. A final LF or CRLF is removed; other whitespace is preserved. Keep it outside the application and source tree, normally mode `0600` on macOS or an ACL limited to the user, SYSTEM, and required administrators on Windows.

## Trust behavior

For verified PostgreSQL, MySQL, SQL Server, and Db2 connections, launch profiles are the only custom trust-store path. Without one, MySQL, SQL Server, and Db2 use normal JVM trust, PostgreSQL retains pgjdbc's standard trust and client-certificate behavior, and Oracle remains wallet-based. The profile records only a password source: secret passwords never appear in JSON, command arguments, environment variables, or logs. PostgreSQL receives a temporary trusted-roots PEM derived from the PKCS12 certificates; MySQL, SQL Server, and Db2 use JSSE properties.

Import only independently verified CA certificates, never private keys, and restart after changing the profile, store, or password.

## Compatibility verification

For a self-contained local harness, start the root Docker Compose stack. It creates the endpoints, seeds each dialect (including the SQL Server, Oracle, and Db2 sample schemas), and creates trusted and untrusted PKCS12 stores, password-file launch profiles, hostname/IP SAN certificates, and the Oracle wallet-path fixture expected by the integration test:

```sh
scripts/docker_test_databases.sh up
scripts/docker_test_databases.sh verify
```

Run `scripts/docker_test_databases.sh seed` to reload the SQL Server, Oracle, and Db2 fixtures in an already-running stack.

All generated private keys and trust artifacts remain under the Git-ignored `.docker/safedb-ssl/` directory. They are disposable test credentials and must not be reused outside this local stack. Run `scripts/docker_test_databases.sh certs` only while the project services are stopped. It refuses to replace certificates for an active stack because MySQL, PostgreSQL, and SQL Server would continue serving the previous certificate chain; use `reset` to rotate certificates and safely recreate the stack.

For externally provisioned endpoints, run the environment-gated suite directly for non-UI checks of launch-profile trust and dialect SSL mapping:

```sh
SAFEDB_TEST_REQUIRE_SSL=true \
SAFEDB_TEST_SSL_LAUNCH_PROFILE=/absolute/path/to/production.json \
SAFEDB_TEST_SSL_WRONG_LAUNCH_PROFILE=/absolute/path/to/wrong.json \
./scripts/verify_ssl_compat.sh
```

The harness `verify` command first requires the standard adapter contracts for MySQL, PostgreSQL, SQL Server, Oracle, and Db2. `SslCompatIntegrationTest` then covers PKCS12 launch-profile application, live EncryptOnly/VerifyCa/VerifyIdentity against MySQL, PostgreSQL, and SQL Server when those endpoints are provisioned, Oracle TCP plus missing-wallet validation unless `SAFEDB_TEST_ORACLE_TCPS=true`, and rejection of an untrusted launch-profile CA. Reserved TLS driver properties and JDBC URL/property mapping are locked in unit tests (`AdapterTest`, `Db2AdapterTest`). Oracle remains wallet-based: a generic PKCS12 file is not a substitute for an Oracle wallet. Db2 honors `disabled` and `verify-identity`. A pasted connection string may include `sslConnection` so that mode round-trips; the driver connect URL omits it, because JCC 12 rejects `sslConnection` on the URL with `ERRORCODE=-4461` when the same property is also passed in `Properties`. The app sets `sslConnection` as a connection property (`false` when disabled, `true` for every other mode) and `sslClientHostnameValidation=BASIC` when SSL is on. Encrypt-only and verify-ca are not distinct from verify-identity on JCC. Db2 uses JVM trust and needs no wallet. Control characters and `;`, `/`, `?`, `#`, `@`, `=`, `&`, `\`, `{`, `}` are rejected in both host and database across all dialects so they cannot add JDBC URL properties; host also rejects whitespace and `,`, Db2 rejects `:` in the database (while `:` stays allowed in the host for IPv6 literals, which are bracketed in the JDBC URL), and Oracle further restricts host to `[A-Za-z0-9._-]` or IPv6 literals and database to `[A-Za-z0-9._-]`.
