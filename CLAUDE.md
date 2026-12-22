# CLAUDE.md

Instructions for working in `flex-odbc-trino`.

## What this is

A Java **sidecar** for the flex-odbc host (`flex_odbc.dll`, version 0.1.1)
that connects ODBC applications to **Trino**. The host owns the ODBC C ABI;
this process owns Trino JDBC connections, statements, result data, catalog
semantics, and SQLSTATEs. It speaks protocol version 1 over TLS gRPC
(`Sidecar.Call`) as described in
`flex-odbc-dev\docs\developer\sidecar-guide.md`.

The project started from `flex-odbc-dev\samples\java-sample`. The inherited
H2/CSV sample backend (`H2Backend`, `data/`, fixture catalogs) is kept
temporarily as a test-only regression fixture for the wire layer; it is not
selectable by end users and is removed once the Trino wire layer replaces it
(phase 1). Its CSV fixtures come from the dev bundle's
`flex-odbc-dev\test-data\` (no local copy). Use
`flex-odbc-dev\samples\java-sample` as the reference implementation.

## Read first

- `docs/PLAN.md` — the implementation plan, decisions, phases, and open
  questions. Keep it current when a decision changes.
- `flex-odbc-dev\docs\developer\sidecar-guide.md` — the normative sidecar
  contract (lifecycle, wire envelope, capabilities, paging, SQLSTATEs,
  timeouts, configuration, testing).
- `flex-odbc-dev\proto\*.proto` — field-level protocol schema from the
  flex-odbc developer bundle extracted to `flex-odbc-dev/`, referenced
  directly by the build (`flex.odbc.proto.dir`, default
  `${project.basedir}/flex-odbc-dev/proto`; override with
  `-Dflex.odbc.proto.dir=...`). Do not copy the proto into this project.
- `.claude/rules/wire-protocol.md` and `.claude/rules/odbc-behavior.md` —
  inherited flex-odbc rules.
- `.claude/rules/model-usage.md` — do not use the Custom Fable model
  (`@preset/minimax-m4-review[1m]`) unless the user explicitly asks.

## Build, lint, test

Run from the project root in PowerShell 7 (`pwsh`) or Git Bash:

```powershell
mvn -B verify                 # checkstyle + JUnit + shaded jar
mvn -B package -DskipTests    # jar only
# -> target\flex-odbc-trino-sidecar.jar
```

- JDK 17 (the pom targets 17; Trino JDBC 484 is Java 11 bytecode).
- `mvn verify` must stay green before handoff.
- The shaded jar's main class is `dev.flexconnect.odbc.Main`.
- ODBC integration test tool: `tests/odbc-it` (C#/.NET 10; run with
  `dotnet run --project tests\odbc-it -- --url http://localhost:8081`). It
  goes through the Windows ODBC Driver Manager (`odbc32.dll`) with a per-user
  HKCU DSN whose `Driver` path points at the host DLL, and sets the host
  launch config via `FLEX_ODBC_ODBCINST_ROOT`. It captures `SQLGetInfo`,
  `SQLGetTypeInfo`, `SQLDescribeCol`, `SQLColAttribute`, `SQLGetData`,
  `SQLTables`, and `SQLColumns`.
- The conformance harness, mock sidecar, and test DLL are the prebuilt ones
  in the flex-odbc developer bundle extracted to `flex-odbc-dev/`
  (gitignored, unversioned; extract/upgrade with
  `scripts\extract-dev-bundle.ps1`). Use
  `flex-odbc-dev\flex-odbc-test-harness.exe` with
  `--dll flex-odbc-dev\flex_odbc_test.dll` for conformance runs; the
  MSI-installed release `flex_odbc.dll` is for `--dm` runs only. Do not
  depend on `..\flex-odbc\target` or a Rust toolchain: the `flex-odbc-dev`
  bundle is self-contained. The sibling `..\flex-odbc` checkout is optional
  reference only (extra docs and host source).

## Architecture

```text
Main -> server -> controller -> backend -> model
                                  |          |
                                  +-> view --+-> (Trino JDBC)
```

- `server` — TLS listener, per-channel session, auth, cancel interception,
  launch-material stdin, idle close, authorization hook. Inherited unchanged
  from the sample (implementation string `flex-odbc-trino-sidecar`).
- `controller` — `RequestRouter` and environment/connection/statement
  handlers. Inherited unchanged.
- `view` — protobuf `Result`/`Page`/`Row`/`Cell` projection and response
  factories. Capability flags in `ResponseFactory.hello` are Trino-specific.
- `backend` — `SidecarBackend` (wire surface), `WireBackend` (wire layer and
  SQLSTATE policy), `TrinoBackend` (the Trino implementation), seam
  interfaces (`backend/seam`). JDBC lives only in the `backend` package.
- `model` — protobuf-free domain types (columns, cells, pages, cursors,
  decimals, dates/times). The fixture-specific catalogs and query catalog
  are inherited from the sample and are being replaced by Trino-backed
  catalog code.

## Invariants

- Echo `protocol_version = 1` and the exact `request_id`; one reply per call.
- Advertise a capability only when the behavior is implemented.
- Return typed cells only for the column's SQL type family; validate integer
  ranges, decimal scale, finiteness, and date/time fields.
- Return bounded pages (`max_rows` and `max_bytes`), with exact `has_more`.
- Keep data-source SQLSTATEs in the sidecar; never return `08001`/`08S01`
  for a data-source condition (the host owns transport SQLSTATEs).
- Log to stderr only. Never log the connection string, passwords, tokens,
  key bytes, or PEM contents.
- Clean up a session exactly once; make `close` idempotent.
- Answer cancel promptly and call `Statement.cancel()` on the running Trino
  statement.
- Do not add a second transport; gRPC over TLS is the only one.

## Trino specifics

- Register a separate `flex-odbc-trino` driver key using the same installed
  `flex_odbc.dll`; do not reuse or overwrite the existing `flex-odbc` key.
- Driver key must set `SqlDialect=ansi` so the host applies the ANSI/ODBC
  escape profile (no T-SQL rewrites). See `docs/PLAN.md` §3.4.
- Trino JDBC dependency: `io.trino:trino-jdbc:484` (self-contained shaded
  jar; registers `io.trino.jdbc.TrinoDriver`).
- Trino metadata: `DatabaseMetaData.getTables/getColumns/getCatalogs/
  getSchemas` query `system.jdbc.*`; `getPrimaryKeys`, `getImportedKeys`,
  `getIndexInfo`, `getTypeInfo`, and privilege calls throw
  `SQLFeatureNotSupportedException`; `getProcedures` returns empty.
- `PreparedStatement.getParameterMetaData()` runs `DESCRIBE INPUT` and is
  usable for `describe_param`.
- Trino requires a `user` property on every connection.
- Transactions: Trino has no multi-statement transactions. ODBC's default is
  autocommit ON; setting `SQL_AUTOCOMMIT_OFF` returns `HYC00`.
  `SQL_TXN_CAPABLE` is `SQL_TC_NONE`.
- Unbounded `VARCHAR`/`VARBINARY` report `column_size` 256;
  `SQL_LONGVARCHAR`/`SQL_LONGVARBINARY` report 8192.
- `TIME`/`TIMESTAMP` precision above 9 is truncated to nanoseconds
  (`decimal_digits` 9).

## Working conventions

- Never `Read` a file over ~300 lines whole; search first, then `Read` with
  offset/limit.
- Keep the plan and README current when behavior or configuration changes.
- Do not commit secrets, TLS material, tokens, or connection strings.
