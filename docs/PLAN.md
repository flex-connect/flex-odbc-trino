# Implementation plan: flex-odbc-trino

Status: **phases 1–3 implemented** (query path; parameters/catalog/type
info/enumeration; OAuth2 metadata, Kerberos/integrated and file-based
certificate auth, diagnostics, and hardening), with phase 4 documentation,
registration, and release checklist in place. Remaining decisions and
optional work are tracked in `docs/OPEN_QUESTIONS.md` (certificate store
source, privilege catalogs, H2 fixture removal, release version, Power BI
validation). Revised after the first plan review; see §9 for the review
findings that changed this plan.

## 1. Goal and scope

Build a Java sidecar for the flex-odbc 0.1.1 host (`flex_odbc.dll`) that lets
ODBC applications (Power BI, Excel, Python `pyodbc`, etc.) connect to Trino.
The host owns the ODBC C ABI; this process owns Trino JDBC connections,
statements, result data, catalog semantics, and SQLSTATEs, and speaks protocol
version 1 over TLS gRPC (`Sidecar.Call`).

In scope:

- Trino JDBC connectivity (HTTP/HTTPS, basic/JWT/OAuth2/Kerberos/certificate
  auth as phases allow).
- Direct and prepared execution, typed result metadata and cells, bounded
  paging (`max_rows` and `max_bytes`), cancellation, per-call timeouts.
- ODBC catalog functions, `SQLGetInfo`, `SQLGetTypeInfo`, setup enumeration.
- Connection/statement attributes forwarded by the host.
- Both deployment modes: operator-started (endpoint + token/mTLS) and
  host-launched (`SidecarLaunchExecutable` + `--launch-material-stdin`).

Out of scope:

- Changes to the flex-odbc host or its protobuf schema.
- A new ODBC C ABI or non-Windows host support (0.1.1 is Windows-only).
- Trino server administration or connector-specific SQL rewriting.
- Transactions: the host's `SQLEndTran` is an autocommit-only no-op with no
  wire message, so autocommit-off and non-default isolation stay `HYC00`
  (see §3.9).

## 2. Starting point and inherited architecture

The project is a copy of `flex-odbc-dev/samples/java-sample` with the artifact
renamed to `flex-odbc-trino-sidecar` and `io.trino:trino-jdbc:484` added.
The flex-odbc developer bundle extracted to `flex-odbc-dev/` (gitignored,
unversioned; `scripts/extract-dev-bundle.ps1`) is the single source for the
protocol schema (`flex-odbc-dev/proto`), the prebuilt conformance harness,
mock sidecar, test DLL, fixtures, docs, and samples. The build references the
proto via the `flex.odbc.proto.dir` Maven property (default
`${project.basedir}/flex-odbc-dev/proto`; override with
`-Dflex.odbc.proto.dir=...` if needed). The sibling `../flex-odbc` checkout is
optional reference only (extra docs and host source). Do not depend on
`../flex-odbc/target` or a Rust toolchain: Java developers may not have one.
Do not copy the proto into this project.

Layers (unchanged from the sample):

```text
Main -> server -> controller -> backend -> model
                                  |          |
                                  +-> view --+-> data source
```

Reused unchanged:

- `server/` — `GrpcServer` (TLS listener, per-channel session, idle close),
  `GrpcService` (auth, cancel interception, dispatch, authorization hook),
  `GrpcSession`, `GrpcConfig`, `GrpcOptions`, `LaunchMaterial`,
  `AuthorizationPolicy`, `AuditFormatter`.
- `controller/` — `RequestRouter`, `EnvironmentHandler`, `ConnectionHandler`,
  `StatementHandler`, `RoutingResult`, `SessionBackend`.
- `view/` — `ResponseFactory`, `ResultProjection` (capability flags and
  `ColumnDetail` projection change).
- `model/` core — `ColumnSpec`, `DataCell`, `DataPage`, `DataRow`,
  `ResultSchema`, `DecimalValue`, `DateValue`, `TimeValue`, `TimestampValue`,
  `CancelToken`.
- `backend/` — `SidecarBackend` interface, `backend/seam/*` interfaces,
  `HeldToken`.

**Not reusable as-is** (the sample's `WireBackend` is shaped around the H2
fixture; see §3.0): `WireBackend`, `SeamStatementProvider`, `RowCursor`,
`PagePolicy`, `CatalogPageProvider`, `ParameterSubstitution`,
`QueryCatalog`, `EscapeCatalog`, `QueryNormalizer`, the ten fixture catalogs,
`H2Backend`, `data/`, and the sample-specific tests. `H2Backend` and the CSV
fixtures stay temporarily as a **test-only** wire-layer regression fixture;
they are not selectable by end users and are not documented as available.
They are removed in phase 1 once the Trino wire layer replaces `WireBackend`.
Use `flex-odbc-dev/samples/java-sample` as the reference implementation.

## 3. Design decisions

### 3.0 Wire-layer changes required before/with the Trino backend

The inherited `WireBackend` cannot be reused as-is. The Trino backend owns a
wire layer (fork `WireBackend` into `TrinoWireBackend` or override the
affected members) with these changes:

1. **Connection lifecycle.** The sample's `openQuery()` calls `connect("")`
   per statement and `SeamStatementProvider.close()` closes that connection.
   For Trino, `connect(connectionId, connectionString, auth)` opens one JDBC
   connection and stores it under `connectionId`; statements use that
   connection; `disconnect`/`free_connect`/`free_env` close the JDBC
   connection and its statements. `connectedCount()` reflects live
   connections. Channel close and idle close reach `RouterSession.close()` →
   `freeEnv()`, so `freeEnv()` must close every JDBC connection.
2. **Auth material.** The sample's `connect` rejects `BEARER`, `UID_ONLY`,
   `OAUTH2`, and `API_KEY` with `28000`. Trino accepts anonymous, basic,
   uid-only, bearer, and OAuth2 (when implemented); `auth_config` becomes
   backend-driven and lists only implemented methods (the sample's fixed
   reply lists `INTEGRATED`/`CERTIFICATE`, which must not be advertised while
   those capability bits are false).
3. **`max_bytes` plumbing.** `proto/statement.proto` carries `max_bytes` on
   every page-bearing request, but `RequestRouter`, `StatementHandler`,
   `SidecarBackend`, the seam `Statement`, and `RowCursor` only carry
   `maxRows`. Add `maxBytes` through router → handler → backend → page
   reader. Replace `PagePolicy.PAGE_ROWS = 2` and `RowCursor` for Trino with
   a Trino page reader that honors `max_rows` (host sends ≥ 500, cap 10,000)
   and `max_bytes` (4 MiB encoded `Page` budget), always includes at least
   one row, and sets `has_more` exactly with a one-row lookahead.
4. **`GET_TYPE_INFO` routing.** `RequestRouter` has no `GET_TYPE_INFO` case;
   it falls to `default` → `08001 "request had no body"` with `close = true`.
   Add the case and a `SidecarBackend.getTypeInfo` method before advertising
   `supports_type_info`. Add a router test that every `Request.BodyCase` is
   handled.
5. **Per-call timeout.** The Java server has no `call_timeout` (only the Rust
   SDK does). On host-deadline expiry `GrpcService` throws gRPC
   `Status.CANCELLED` and the JDBC call keeps running, holding the data slot
   (later calls get `HY010`). Add a per-call timeout in `GrpcService` (parse
   the `grpc-timeout` header when present, else a configured default such as
   300 s) that trips the `CancelToken`, calls `Statement.cancel()`, and
   answers `HYT00` in-envelope. Check the token before mapping a post-cancel
   `SQLException` so the reply is `HY008`, not a Trino error.
6. **`getInfo` / `enumerate` / `setPos`.** The sample answers only InfoTypes
   17/18, enumerates only `SCHEMAS`, and returns `supportsSetPos() = true`.
   Trino implements the DBMS-specific InfoTypes, enumerates `DATABASES` and
   `SCHEMAS`, and returns `supportsSetPos() = false` with `HYC00`.
7. **Attribute policies.** The sample returns `HYC00` for
   `SQL_ATTR_METADATA_ID` and rejects autocommit-off and non-read-committed
   isolation. Trino keeps the transaction policy (§3.9) and implements
   `SQL_ATTR_METADATA_ID` (or keeps `HYC00` and documents it).
8. **`ColumnDetail`.** `ResultProjection.toColumn` never sets `detail` and
   `ColumnSpec` has no detail fields. Extend `ColumnSpec` with optional
   detail fields and project `ColumnDetail` (or drop the claim).
9. **`unimplemented_functions`.** Decide whether to declare gaps (`set_pos`,
   output parameters, bookmarks) in `HelloResponse.unimplemented_functions`
   or run strict like the Java sample. `GrpcService` force-sets
   `supports_cancel = true` on hello; that is correct because Trino
   implements cancel.
10. **Diagnostics.** Populate `Diagnostic` records (`native_error` from the
    Trino error code, `class_origin`) where available.

### 3.1 Transport and server

- Reuse the sample's gRPC server. Implementation string:
  `flex-odbc-trino-sidecar`.
- Support operator-started mode (`TransportEndpoint` + `TransportTokenFile`
  or `TransportTlsCert`/`TransportTlsKey`) and host-launched mode
  (`SidecarLaunchExecutable=java.exe`, `SidecarLaunchArgs=-jar <jar>`,
  `--launch-material-stdin`).
- Verified: the host passes `SidecarLaunchArgs` verbatim as one raw command
  line tail (`Command::raw_arg`), so `-jar "<absolute jar>"` works; the
  child's current directory is the executable's directory, so use absolute
  paths in the args.
- Log to stderr only. Never log the connection string, passwords, tokens,
  key bytes, or PEM contents. Trino error messages may echo SQL text; keep
  them in diagnostics but never log credentials.

### 3.2 Trino JDBC driver

- Dependency: `io.trino:trino-jdbc:484` (verified: self-contained shaded jar,
  Java 11 bytecode, runs on JDK 17, registers `io.trino.jdbc.TrinoDriver` via
  `META-INF/services/java.sql.Driver`; the shade plugin merges services and
  `DriverManager.getDriver("jdbc:trino://...")` resolves the driver from the
  shaded jar).
- Open connections through `io.trino.jdbc.TrinoDriver` (or `DriverManager`)
  with `jdbc:trino://host:port/catalog/schema` plus `Properties`.
- Pin the version in `pom.xml`; document the upgrade path. Keep H2 out of the
  shipped jar once the reference backend is removed.

### 3.3 Connection string and DSN mapping

Parse the ODBC connection string: `KEY=VALUE;...`, case-insensitive keys,
`{...}` quoting with `}}` as a literal `}`, whitespace trimmed. The host
resolves DSNs and passes the final string.

Map ODBC keys to Trino JDBC URL/properties (Trino property names in
parentheses):

| ODBC key | Trino property / URL part | Notes |
|---|---|---|
| `Server`, `Host` | URL host | required |
| `Port` | URL port | default 8080, or 443 when SSL is on |
| `Catalog` | URL path / `catalog` | optional default catalog |
| `Schema` | URL path / `schema` | optional default schema |
| `UID`, `User` | `user` | Trino requires a user; default `flex-odbc` when anonymous and no UID |
| `PWD`, `Password` | `password` | basic auth |
| `SSL`, `SSLEnabled` | `SSL` | `true`/`false` |
| `SSLVerification` | `SSLVerification` | `FULL` (default), `CA`, `NONE`; never default to `NONE` |
| `SSLTrustStorePath`, `SSLTrustStorePassword`, `SSLTrustStoreType`, `SSLUseSystemTrustStore` | same names | |
| `SSLKeyStorePath`, `SSLKeyStorePassword`, `SSLKeyStoreType`, `SSLUseSystemKeyStore` | same names | client certificate TLS |
| `HostnameInCertificate` | `hostnameInCertificate` | |
| `AccessToken` | `accessToken` | JWT bearer |
| `ExternalAuthentication` | `externalAuthentication` | browser flow; opt-in only |
| `KerberosRemoteServiceName`, `KerberosPrincipal`, `KerberosConfigPath`, `KerberosKeytabPath`, `KerberosCredentialCachePath`, `KerberosUseCanonicalHostname`, `KerberosServicePrincipalPattern`, `KerberosDelegation` | same names | |
| `Source` | `source` | |
| `ClientInfo`, `ClientTags`, `TraceToken` | same names | |
| `TimeZone`, `Locale`, `ApplicationNamePrefix` | same names | |
| `Compression` / `DisableCompression` | `disableCompression` | |
| `QueryMaxLength` | `queryMaxLength` | |
| `ExtraCredential.<name>` | `extraCredentials` (`name:value,...`) | |
| `Roles` | `roles` | `catalog:role,...` |
| `SessionProperties` | `sessionProperties` | `catalog.prop:value,...` |
| `ResourceEstimates` | `resourceEstimates` | |
| `ExtraHeaders` | `extraHeaders` | |
| `HttpProxy`, `SocksProxy` | `httpProxy`, `socksProxy` | |
| `ExplicitPrepare` | `explicitPrepare` | |
| `AssumeLiteralNamesInMetadataCallsForNonConformingClients`, `AssumeLiteralUnderscoreInMetadataCallsForNonConformingClients`, `AssumeNullCatalogMeansCurrentCatalog` | same names | |
| `Timeout` | `timeout` | |
| `Driver`, `DSN`, `APP`, `WSID` | ignored | Power BI/ODBC boilerplate |
| `SqlDialect` | host-consumed | not sent to Trino |
| `Trusted_Connection`, `Integrated Security` | host-consumed | host infers integrated auth |

**Do not** list `OAuth2ClientId`, `OAuth2ClientSecret`, `OAuth2TokenEndpoint`,
`OAuth2Scope`, or any other `OAuth2*` key in the connection string: the host
rejects sidecar-owned OAuth2 keys with `IM001` by presence (guide §5). OAuth2
provider metadata comes from `AuthConfigResponse.oauth2` (sidecar
configuration), not the connection string.

Unknown keys: ignore (log nothing sensitive) rather than fail, so ODBC
clients that add boilerplate keys still connect. Document the recognized set.

### 3.4 SQL dialect and normalization

The host normalizes SQL before the wire. The driver key must set
`SqlDialect=ansi` (or the connection string may override it):

- `ansi` applies the shared ODBC escape rewrite (`{fn ...}`, `{d}`, `{t}`,
  `{ts}`, `{oj}`, `{interval}`, `{fn CONVERT}` → `CAST`, ANSI scalar renames)
  and does no T-SQL rewrites.
- The default `tsql` profile rewrites `[identifier]` → `"identifier"` and
  `TOP n` → `FETCH FIRST n ROWS ONLY`; `[identifier]` is not Trino syntax, so
  `tsql` is wrong for Trino.
- `{call ...}`, `{escape ...}`, and `{guid ...}` pass through unchanged. Trino
  has no stored procedures or GUID type; the sidecar answers `HYC00` for
  `{call}`/`{guid}`. `{escape 'c'}` can be translated by the sidecar if a
  client needs it (phase 2).
- Decision: keep `SqlDialect=ansi` and `supports_raw_sql=false`. The host
  normalizes ODBC escape sequences to ANSI before the wire; the sidecar does
  not implement its own escape translator. (The host's `ansi` profile emits
  `NCHAR`/`NVARCHAR`/`CLOB`/`BLOB` for a few `{fn CONVERT}` target types;
  accepted as a host-profile behavior, not a sidecar concern.)

### 3.5 Data-source authentication

`HelloResponse` advertises `supports_auth_material=true` and
`supports_auth_config=true`. `auth_config` is backend-driven and lists the
accepted methods (`ANONYMOUS`, `BASIC`, `UID_ONLY`, `BEARER`, plus `OAUTH2`/
`INTEGRATED`/`CERTIFICATE` only when implemented) and no required family.

When `ConnectRequest.auth` is present it is authoritative (ADR 0009); the
sidecar does not parse credential keys from the connection string:

| `AuthMaterial` | Trino mapping |
|---|---|
| `AnonymousAuth` | `user` from connection string `UID`/`User` or default `flex-odbc`; no password |
| `BasicAuth` | `user`, `password` |
| `UidOnlyAuth` | `user` only |
| `BearerAuth` | `accessToken` (JWT) |
| `OAuth2Auth` | `accessToken` (host-acquired token) |
| `ApiKeyAuth` | not supported by Trino → `28000` |
| `IntegratedAuth` | Kerberos via connection-string Kerberos properties (phase 3; advertise only when implemented) |
| `CertificateAuth` | client-cert TLS: build a PKCS#12 keystore from the PEM cert/key (or use a PKCS#12 file) and set `SSLKeyStorePath`/`SSLKeyStorePassword` (phase 3; advertise only when implemented) |

OAuth2: the host drives token acquisition from `AuthConfigResponse.oauth2`
provider metadata and refreshes at the IdP token endpoint using the refresh
token. The sidecar advertises IdP endpoints (never Trino's brokered
`x_redirect_server`/`x_token_server` endpoints) and passes the resulting
`OAuth2Auth.access_token` to Trino as `accessToken`; Trino accepts raw IdP
access tokens in both refresh-token modes. The baseline configuration is
`oauth2.issuer` (or `oauth2.discovery_url`) plus `oauth2.client_id`; the host
performs OIDC discovery. Optional 401-challenge discovery
(`oauth2.discover=true`) can fill `token_endpoint` and `default_scope` on
Trino 484+ and `authorization_endpoint` via the `x_redirect_server` 303
`Location`. `oauth2.client_id` is the host's own client registration and is
not discoverable; `OAuth2ClientSecret` stays host-side. Mid-session refresh
is host-driven; the sidecar's `refreshAuth` reconnects the JDBC connection
with the new `accessToken` (Trino JDBC 484 has no token-update API) and
advertises `supports_auth_refresh=true` once implemented. See
`docs/OAUTH2.md` for the full decision, flow matrix, and open questions.

Malformed `AuthMaterial` is `HY000`; rejected credentials are `28000`; a
connection/auth transport failure is `08001` while establishing and `08S01`
after a session exists (the host owns transport SQLSTATEs).

### 3.6 Type mapping (Trino → ODBC)

| Trino type | ODBC SQL type | Size / digits | Cell variant |
|---|---|---|---|
| `BOOLEAN` | `SQL_BIT` (-7) | 1 / 0 | `bit` |
| `TINYINT` | `SQL_SMALLINT` (5) | 5 / 0 | `integer` (signed; ODBC `SQL_TINYINT` is unsigned 0..255) |
| `SMALLINT` | `SQL_SMALLINT` (5) | 5 / 0 | `integer` |
| `INTEGER` | `SQL_INTEGER` (4) | 10 / 0 | `integer` |
| `BIGINT` | `SQL_BIGINT` (-5) | 19 / 0 | `integer` |
| `REAL` | `SQL_REAL` (7) | 24 / 0 | `double_value` |
| `DOUBLE` | `SQL_DOUBLE` (8) | 53 / 0 | `double_value` |
| `DECIMAL(p,s)` | `SQL_DECIMAL` (3) | p / s | `decimal_value` (wide `unscaled_be` when > int64) |
| `VARCHAR(n)` | `SQL_VARCHAR` (12) | n / 0 | `text` |
| `VARCHAR` (unbounded) | `SQL_VARCHAR` (12) | 256 / 0 | `text` |
| `CHAR(n)` | `SQL_CHAR` (1) | n / 0 | `text` |
| `VARBINARY` (bounded) | `SQL_VARBINARY` (-3) | n / 0 | `binary` |
| `VARBINARY` (unbounded) | `SQL_VARBINARY` (-3) | 256 / 0 | `binary` |
| `SQL_LONGVARCHAR` / `SQL_LONGVARBINARY` | `SQL_LONGVARCHAR` (-1) / `SQL_LONGVARBINARY` (-4) | 8192 / 0 | `text` / `binary` |
| `DATE` | `SQL_TYPE_DATE` (91) | 10 / 0 | `date` |
| `TIME(p)` | `SQL_TYPE_TIME` (92) | 8+min(p,9)+1 / min(p,9) | `time` (p > 9 truncated to nanoseconds) |
| `TIMESTAMP(p)` | `SQL_TYPE_TIMESTAMP` (93) | 19+min(p,9)+1 / min(p,9) | `timestamp` (p > 9 truncated to nanoseconds) |
| `TIME(p) WITH TIME ZONE` | `SQL_TYPE_TIME` (92) | 8+min(p,9)+1 / min(p,9) | `time` (converted to local time) |
| `TIMESTAMP(p) WITH TIME ZONE` | `SQL_TYPE_TIMESTAMP` (93) | 19+min(p,9)+1 / min(p,9) | `timestamp` (converted to local time) |
| `INTERVAL ...` | `SQL_VARCHAR` (12) | ISO text | `text` |
| `JSON` | `SQL_VARCHAR` (12) | text | `text` |
| `UUID` | `SQL_CHAR` (36) | 36 / 0 | `text` |
| `ARRAY`, `MAP`, `ROW` | `SQL_VARCHAR` (12) | text | `text` (Trino's text rendering) |
| `IPADDRESS`, `IPPREFIX`, geometry, other | `SQL_VARCHAR` (12) | text | `text` |

- Derive the ODBC type from `ResultSetMetaData.getColumnType()` plus
  precision/scale; use `getColumnTypeName()` for `type_name` only (parsing
  `timestamp(3) with time zone` is fragile and several types return
  `Types.OTHER`).
- Trino reports `Integer.MAX_VALUE` precision for unbounded `VARCHAR`/
  `VARBINARY`; report `column_size = 256` for those. `SQL_LONGVARCHAR`/
  `SQL_LONGVARBINARY` report `column_size = 8192`. These are metadata sizes;
  actual values are not truncated (the host's `SQLGetData` returns the full
  value and reports truncation only when the application's buffer is too
  small).
- `TIME`/`TIMESTAMP` precision above 9 is truncated to nanoseconds
  (`decimal_digits = 9`); document the truncation.
- Advertise `supports_wide_decimal=true`; emit `DecimalValue.unscaled_be`
  for values outside `int64`.
- Decimal scale: metadata scale is authoritative; normalize with
  `BigDecimal.setScale(columnScale, UNNECESSARY)`; a mismatch fails the fetch
  with `22003`/`HY000`. Never drain/re-execute (the H2 sample's widen
  strategy is unusable for streaming Trino).
- Non-finite `REAL`/`DOUBLE` (NaN, ±Infinity): the host rejects a non-finite
  `double_value` as a protocol error (`HY000`). Detect in the sidecar and
  return `SQL_ERROR`/`22003` with a clear message.
- `TIME`/`TIMESTAMP WITH TIME ZONE`: convert the value to the local time zone
  of the sidecar host (the same machine as the ODBC client) and report
  `SQL_TYPE_TIME`/`SQL_TYPE_TIMESTAMP`. The wire `TimeValue`/`TimestampValue`
  has no timezone field, so the offset is not carried; `SQLGetData` to
  `SQL_C_CHAR` yields ISO text without offset. (If offset-preserving text is
  required, the alternative is `SQL_VARCHAR` with ISO text including offset;
  the host's character-to-timestamp parser does not accept an offset.)
- `ColumnDetail`: extend `ColumnSpec`/`ResultProjection` to carry
  `type_name` (Trino type name), `local_type_name`, base catalog/schema/
  table/column, `updatable=2`, `searchable=3` for character else `2`,
  `case_sensitive=false`, `auto_unique_value=false`, `fixed_prec_scale=false`,
  `unsigned=false`, `num_prec_radix=10` for exact numeric/bit, `2` for
  approximate, else `0`.
- Cell conversion uses typed getters (`getBoolean`, `getLong`, `getBigDecimal`,
  `getDouble`, `getString`, `getBytes`, `getObject(i, LocalDate/LocalTime/
  LocalDateTime/OffsetTime/OffsetDateTime.class)`), validates integer ranges,
  decimal scale, finite doubles, and calendar fields.

### 3.7 Execution, paging, and cancellation

- `exec_direct`: create a JDBC `Statement`, apply `row_limit` via
  `setMaxRows` when > 0, execute. A result set derives its schema and first
  page; a non-query reports `affected_rows` for searched DML (verify Trino
  `getUpdateCount()`; use `affected_rows_unavailable` when it returns -1),
  omitted for SELECT.
- `execute`: run the prepared `PreparedStatement` with bound parameters.
- Paging: page size = `max_rows` (host sends ≥ 500, cap 10,000) and
  `max_bytes` (4 MiB encoded `Page` budget). Stop at whichever bound comes
  first; always include at least one row; set `has_more` exactly using a
  one-row lookahead buffer. Check the cancel token between rows. Estimate
  encoded size incrementally (avoid O(n²) full serialization for large
  pages).
- `fetch`: continue the forward-only cursor; `start_row`/`bookmark` address a
  static snapshot when the execute requested one (implemented in phase 3).
- `free_cursor`: close the `ResultSet`/`Statement`, keep prepared text and
  attributes. `free_stmt`: close everything for the statement.
- `disconnect`/`free_connect`/`free_env`: close the JDBC connection and its
  statements; `free_env` is also the channel-close/idle-close cleanup path.
- Cancellation: advertise `supports_cancel=true`. `GrpcService` intercepts
  `CancelRequest` and trips the per-call `CancelToken`; the backend runs a
  lightweight watcher while a JDBC call is in flight that polls the token
  (about every 50–100 ms) and calls `Statement.cancel()` on the active Trino
  statement, and also checks the token between rows. The reply is `HY008`.
  Check the token before mapping a post-cancel `SQLException` so a cancelled
  query reports `HY008`, not a Trino error.
- Per-call timeout: add a timeout in `GrpcService` (see §3.0 item 5) that
  trips the token, cancels the JDBC statement, and answers `HYT00`
  in-envelope so the data slot is released.
- `prepare`: Trino JDBC does not return result metadata before execute, so
  `prepare` succeeds with no metadata (validation deferred to execute), like
  the sample's arbitrary path. `describe_param` uses
  `PreparedStatement.getParameterMetaData()` (Trino runs `DESCRIBE INPUT`);
  spike whether it works with `explicitPrepare` default false and
  non-preparable text; fall back to `HYC00` if not.
- Parameters: replace `ParameterSubstitution` with real JDBC binding. Extend
  the seam `Statement` to accept the wire `Parameter` list; map ODBC
  `sql_type` + `Cell` to typed setters (`setLong`/`setInt`/`setShort`/
  `setByte`, `setBigDecimal`, `setDouble`, `setBoolean`, `setString`,
  `setBytes`, `setObject` for temporal, `setNull` with the mapped
  `java.sql.Types`). Output/input-output parameters are `HYC00` (Trino has no
  output parameters; do not advertise `supports_output_parameters`).
  Parameter-count mismatch maps to `07002`.
- Multi-statement batches: Trino JDBC rejects multiple statements in one
  execute. The backend splits at top-level semicolons, slices and renumbers
  the bound parameters per statement, executes sequentially, and keeps the
  remaining results for `more_results`. Implemented.
- `set_pos`: Trino result sets are read-only; advertise
  `supports_set_pos=false` and answer `HYC00`.
- Static cursor/bookmarks: implemented as a bounded in-memory snapshot
  (`TrinoStaticCursor`). `supports_static_cursor` and `supports_bookmarks` are
  true; `supports_set_pos` stays false (read-only snapshot). The snapshot is
  bounded by `row_limit` when set, otherwise by `MAX_SNAPSHOT_ROWS = 100_000`
  (exceeding the hard bound fails the execute with `HY000`). Pages report
  `first_row`/`row_count`, rows carry 1-based `bookmark`s, and `start_row`/
  `bookmark`+`bookmark_offset` positioning is supported (`HY111` for a
  bookmark outside the snapshot).

### 3.8 Catalog functions

Trino JDBC 484 metadata support (verified from the jar):

- Implemented: `getTables` (`system.jdbc.tables`), `getColumns`
  (`system.jdbc.columns`), `getCatalogs`, `getSchemas`, `getTableTypes`,
  `getProcedures` (returns empty), `getProcedureColumns`, `getFunctions`,
  `getUDTs`, `getPseudoColumns`, `getClientInfoProperties`, `getSuperTypes`,
  `getSuperTables`, `getAttributes`.
- Unsupported (`SQLFeatureNotSupportedException`): `getPrimaryKeys`,
  `getImportedKeys`, `getExportedKeys`, `getCrossReference`, `getIndexInfo`,
  `getBestRowIdentifier`, `getVersionColumns`, `getTablePrivileges`,
  `getColumnPrivileges`, `getTypeInfo`.

Plan:

- `SQLTables`: `DatabaseMetaData.getTables` (or query `system.jdbc.tables`
  directly) → 5 ODBC columns. Map Trino table types to ODBC `TABLE`/`VIEW`/
  `SYSTEM TABLE`. Define the ODBC column schemas in Trino code (the fixture
  catalogs are deleted in phase 4).
- `SQLColumns`: `DatabaseMetaData.getColumns` → 18 ODBC columns; reuse the
  type mapper for `DATA_TYPE`/`TYPE_NAME`/`COLUMN_SIZE`/`DECIMAL_DIGITS`.
- `SQLPrimaryKeys`, `SQLForeignKeys`, `SQLStatistics`, `SQLSpecialColumns`:
  Trino has no PK/FK/index metadata. Return empty result sets with the full
  ODBC column schema (an absent `Result` on a catalog call is `HY000`), so
  tools proceed.
- `SQLProcedures`, `SQLProcedureColumns`: Trino has no procedures; return
  empty result sets with the 8/19 ODBC columns.
- `SQLTablePrivileges`: implemented in phase 3 by querying
  `<catalog>.information_schema.table_privileges` (catalog literal or the
  connection's current catalog; schema/table are patterns; `HY009` for null
  arguments under `SQL_ATTR_METADATA_ID`), streaming bounded pages.
  `SQLColumnPrivileges`: Trino 483 has no `column_privileges` relation; returns
  an empty result set with the 8 ODBC columns.
- Catalog replies report `first_row`/`row_count` and stream from the JDBC
  `ResultSet` page by page (do not materialize the whole result through
  `CatalogPageProvider`).
- Filter semantics: `SQLTables`/`SQLColumns` treat schema/table/column as
  search patterns and catalog as a literal; `SQLPrimaryKeys`/
  `SQLForeignKeys`/`SQLStatistics`/`SQLSpecialColumns` treat every name as a
  literal. `SQL_ATTR_METADATA_ID` (`SQL_TRUE`) makes catalog arguments
  identifiers, not patterns; implement it or keep `HYC00` and document.
  Verify Trino's `assumeLiteralNamesInMetadataCallsForNonConformingClients`/
  `assumeLiteralUnderscoreInMetadataCallsForNonConformingClients` defaults and
  null-catalog behavior against a real Trino.
- `SQLGetTypeInfo`: advertise `supports_type_info=true` (after adding the
  router case) and serve the type catalog (19 columns, `DATA_TYPE` filtering,
  `SQL_ALL_TYPES` returns all, invalid type → `HY004`).
  - **Use ODBC-standard `DATA_TYPE`/`TYPE_NAME` rows**, consistent with the
    `type_code`s emitted by `SQLDescribeCol`/`SQLColumns` and with the host's
    18-row ANSI fallback conventions (`bit`, `smallint`, `integer`, `bigint`,
    `real`, `double precision`, `decimal`, `char`, `varchar`, `longvarchar`,
    `varbinary`, `longvarbinary`, `date`, `time`, `timestamp`), so tools built
    on flex-odbc (e.g. `flex-powerbi-connector`, ODBC Test, Power BI) work
    out of the box. Include every type the sidecar can emit, including
    `longvarchar` (-1) and `longvarbinary` (-4) for JSON/ARRAY/MAP/ROW.
  - **Expose Trino-native names in `LOCAL_TYPE_NAME`** (e.g. `boolean` for
    `bit`, `double` for `double precision`, `timestamp`/`time with time zone`
    where relevant) and in per-column `ColumnDetail.type_name`/
    `local_type_name` (already the Trino type signature such as
    `varchar(20)`, `decimal(38,10)`, `timestamp(3) with time zone`,
    `array(integer)`). Do not use Trino-only names as the primary `TYPE_NAME`.
  - Respect the effective ODBC version from `SQL_ATTR_ODBC_VERSION`: ODBC 3.x
    reports datetime codes 91/92/93; ODBC 2.x reports 9/10/11 and the 2.x
    approximate-numeric `COLUMN_SIZE` (24/53).
- `SQLGetInfo`: answer DBMS-specific InfoTypes (`SQL_DBMS_NAME` = "Trino",
  `SQL_DBMS_VER` from `DatabaseMetaData.getDatabaseProductVersion()`,
  `SQL_DRIVER_NAME`/`VER`, `SQL_IDENTIFIER_QUOTE_CHAR` = `"`,
  `SQL_CATALOG_NAME` = "Y", `SQL_CATALOG_NAME_SEPARATOR` = ".",
  `SQL_CATALOG_TERM` = "catalog", `SQL_SCHEMA_TERM` = "schema",
  `SQL_TABLE_TERM` = "table", `SQL_TXN_CAPABLE` = `SQL_TC_NONE`, max name
  lengths, function lists, `SQL_GROUP_BY`, `SQL_OJ_CAPABILITIES`, etc.).
  Advertise `supports_get_info_advertisement=true` with the environment-scoped
  capability values allowed by ADR 0028 (the 61 advertisable InfoTypes minus
  the four host-owned ones: `SQL_MAX_IDENTIFIER_LEN`, `SQL_MAX_STATEMENT_LEN`,
  `SQL_SQL_CONFORMANCE`, `SQL_ODBC_INTERFACE_CONFORMANCE`). Implemented in
  `TrinoGetInfo`: the 61 values match the host's ANSI-sidecar defaults except
  `SQL_TIMEDATE_FUNCTIONS` (no `DAYOFMONTH`/`TIMESTAMPADD`/`TIMESTAMPDIFF`,
  which the host's ANSI profile passes through and Trino does not accept) and
  `SQL_TIMEDATE_ADD_INTERVALS`/`DIFF_INTERVALS` (0). Values ride
  `HelloResponse.get_info_values` only when `HelloRequest.
  supports_get_info_advertisement` is true.
- `enumerate`: advertise `supports_enumeration=true`; `DATABASES` →
  `SHOW CATALOGS` (or `getCatalogs`), `SCHEMAS` → `SHOW SCHEMAS FROM
  <catalog>` when a catalog is set (empty when none). Unique,
  case-insensitive ascending, capped at `max_items`, `truncated` set.
  Implemented with the catalog identifier double-quoted.
- **Phase 2 implementation notes.** `SQLTables`/`SQLColumns` stream from
  `DatabaseMetaData.getTables`/`getColumns` through `TrinoCatalogReader`
  (bounded pages, `max_rows`/`max_bytes`). Catalog replies report `first_row`
  on every page; because the JDBC result set streams, `row_count` is 0
  (unknown) on intermediate pages and the exact total on the final page.
  `SQLTables` handles `SQL_ALL_CATALOGS`, `SQL_ALL_SCHEMAS`,
  `SQL_ALL_TABLE_TYPES`, and the Power BI empty-schema/empty-table schema
  enumeration; `SQLColumns` reuses `TrinoTypeMapper.shape` and the
  ODBC-standard `TYPE_NAME`s. `SQLGetTypeInfo` publishes 15 ODBC-standard rows
  (ODBC 3.x datetime codes 91/92/93; ODBC 2.x 9/10/11 from
  `SQL_ATTR_ODBC_VERSION`) and returns `HY004` for an invalid `DataType`.
  `SQL_ATTR_METADATA_ID` is implemented per statement (0/1; other values
  `HY024`): `SQL_TRUE` treats name arguments as case-insensitive identifiers
  (folded to lower case, LIKE metacharacters escaped) and returns `HY009` for
  a null catalog/schema/table/column argument; connection-scope
  `SQL_ATTR_METADATA_ID` stays `HYC00`. `SQL_ATTR_CURRENT_CATALOG` get returns
  an empty string when unset; `SQL_ATTR_ACCESS_MODE` forwards to
  `Connection.setReadOnly`. Multi-statement batches split at top-level
  semicolons, slice and renumber parameters per statement, and serve the
  remaining statements through `moreResults`; `{escape 'c'}` rewrites to an
  ANSI `ESCAPE 'c'` clause and `{call}`/`{? = call}`/`{guid}` are `HYC00`.
  Parameter binding preserves full `TIME`/`TIMESTAMP` nanoseconds through
  typed `setObject`, binds `SQL_TINYINT` as a `SMALLINT` literal (ODBC tinyint
  is unsigned), binds nulls with untyped `setObject(null)`, and rejects
  count mismatches with `07002`.

### 3.9 Attributes

Keep the sample's attribute policy (ADR 0012) and adapt the Trino-backed
ones:

- Connection: `SQL_ATTR_CURRENT_CATALOG` (text) → `Connection.setCatalog`;
  get returns the live catalog (from the connection string or `setCatalog`),
  not `NO_DATA` when unset. `SQL_ATTR_ACCESS_MODE` → `setReadOnly` (verify
  Trino behavior). **Transactions:** Trino has no multi-statement
  transactions. ODBC's default is `SQL_AUTOCOMMIT_ON` (each statement commits
  immediately); setting `SQL_AUTOCOMMIT_OFF` returns `HYC00` (the host's
  `SQLEndTran` is an autocommit-only no-op with no wire message).
  `SQL_ATTR_TXN_ISOLATION`: only `SQL_TXN_READ_COMMITTED` is accepted; others
  are `HYC00`. Timeouts/quiet mode/packet size/trace/translate/ODBC cursors/
  disconnect behavior/DTC/XA/auto IPD accepted or `HYC00` per the sample
  policy.
- Statement: `SQL_ATTR_NOSCAN`, `SQL_ATTR_MAX_LENGTH`, `SQL_ATTR_ASYNC_ENABLE`,
  `SQL_ATTR_KEYSET_SIZE`, `SQL_ATTR_SIMULATE_CURSOR`, `SQL_ATTR_USE_BOOKMARKS`,
  `SQL_ATTR_ENABLE_AUTO_IPD`, the parameter-array group, `SQL_ATTR_METADATA_ID`
  (implemented: 0/1; other values `HY024`). `SQL_ATTR_MAX_ROWS` and
  `SQL_ATTR_QUERY_TIMEOUT` are host-owned.
- `SQL_TXN_CAPABLE` = `SQL_TC_NONE`; `supports_txn_capable=false`. Do not
  advertise a non-`SQL_TC_NONE` value until the host forwards transaction
  control.

### 3.10 SQLSTATE mapping

- Pass through a 5-character `SQLException.getSQLState()` from Trino JDBC
  when present.
- Otherwise map Trino error names/types to ODBC SQLSTATEs:
  - syntax error → `42000`
  - table not found → `42S02`; column not found → `42S22`; schema not found
    → `3F000`; catalog not found → `42000`
  - access/permission denied → `42000`
  - not supported → `HYC00`
  - user canceled → `HY008`
  - exceeded time limit → `HYT00`
  - exceeded memory limit → `HY001`
  - authentication failure → `28000`
  - connection/network/TLS failure → `08001` while establishing, `08S01`
    after a session exists (host-owned transport states)
  - other → `HY000`
- Populate `Diagnostic` records (`native_error` from the Trino error code,
  `class_origin`) where available.
- Never return `08001`/`08S01` for a data-source condition.

### 3.11 Capability advertisement (initial)

| Capability | Phase 1 | Notes |
|---|---|---|
| `supports_cancel` | true | `Statement.cancel()` watcher |
| `supports_auth_material` | true | anonymous/basic/uid-only/bearer |
| `supports_auth_config` | true | backend-driven accepted methods list |
| `supports_static_cursor` | true (phase 3) | bounded in-memory snapshot |
| `supports_bookmarks` | true (phase 3) | 1-based snapshot bookmarks |
| `supports_set_pos` | false | Trino is read-only |
| `supports_output_parameters` | false | Trino has no output params |
| `supports_auth_refresh` | false | Trino JDBC token is fixed at connect |
| `supports_integrated_auth` | false | phase 3 Kerberos |
| `supports_certificate_auth` | false | phase 3 client cert |
| `supports_enumeration` | true (phase 2) | catalogs/schemas |
| `supports_wide_decimal` | true | `unscaled_be` |
| `supports_raw_sql` | false | host `ansi` profile |
| `supports_type_info` | true (phase 2) | 15-row Trino type catalog |
| `supports_txn_capable` | true | `SQL_TC_NONE` |
| `supports_get_info_advertisement` | true (phase 2) | 61 ADR 0028 values |

Advertise a capability only when the behavior is implemented. Decide whether
to declare gaps in `unimplemented_functions` or run strict.

## 4. Phases

### Phase 0 — framework (done)

- Project scaffold from `java-sample`, artifact/jar renamed, proto
  referenced from `flex-odbc-dev/proto` via `flex.odbc.proto.dir`,
  `trino-jdbc` dependency, `TrinoBackend` skeleton, `mvn verify` green, plan
  written. The prebuilt harness/mock/test DLL and proto come from the
  flex-odbc developer bundle extracted to `flex-odbc-dev/` (no Rust toolchain
  or `../flex-odbc/target` dependency).

### Phase 1 — Trino connection and query path (MVP)

Deliverables:

- `TrinoConnectionString` parser and Trino URL/property builder.
- `TrinoWireBackend` (fork/override of `WireBackend`): connection lifecycle
  (one JDBC connection per `connectionId`, closed on disconnect/free_connect/
  free_env), auth material mapping (anonymous, basic, uid-only, bearer),
  backend-driven `auth_config`, `max_bytes` plumbing, per-call timeout,
  `supportsSetPos() = false`, `getInfo` DBMS name/version.
- `TrinoConnection`/`TrinoStatement` seam implementation: `execute`,
  `fetch`, `schema`, `close`; `exec_direct`, `execute`, `fetch`,
  `free_cursor`, `free_stmt`.
- `TrinoTypeMapper` (metadata + cell conversion, `ColumnDetail`) and
  `TrinoPageReader` (`max_rows`, `max_bytes`, lookahead, cancel).
- Cancellation watcher calling `Statement.cancel()`; post-cancel `HY008`.
- SQLSTATE mapper with diagnostics; hello capabilities.
- Tests: unit tests for parser/type mapper/page reader/SQLSTATE; fake JDBC
  provider tests for the backend; real Trino integration tests (Docker,
  gated); harness lifecycle + `--queries` against a Trino memory catalog
  seeded with the CSV fixture.
- Remove the inherited `H2Backend`, `data/`, fixture catalogs, H2 dependency,
  and sample-specific tests once the Trino wire layer replaces `WireBackend`
  (they are test-only and undocumented until then). The CSV fixtures come
  from the dev bundle's `flex-odbc-dev/test-data/`.

Exit criteria: `mvn verify` green; a real Trino query returns correct typed
rows through the sidecar; harness lifecycle passes; `--queries` passes
against the seeded Trino memory catalog (or documented Trino baseline).

### Phase 2 — prepared statements, parameters, catalog, info (done)

- Real `PreparedStatement` binding for all parameter types; `describe_param`
  via `getParameterMetaData()`; `07002` on count mismatch. Implemented.
- Catalog functions (`SQLTables`, `SQLColumns`, `SQLProcedures`,
  `SQLProcedureColumns`, empty-result PK/FK/statistics/special/privileges)
  with full ODBC column schemas, streaming pages, `first_row`/`row_count`,
  and filter semantics (`SQL_ATTR_METADATA_ID`). Implemented.
- `SQLGetTypeInfo` Trino type catalog; `SQLGetInfo` DBMS values and
  `get_info_values` advertisement; `enumerate` catalogs/schemas. Implemented.
- Connection/statement attributes (catalog, metadata id); multi-statement
  batches; `{escape}` handling. Implemented.

Exit criteria: catalog/info/type-info/enumeration tests pass against real
Trino (JUnit integration tests cover all of these against Trino 483);
harness `--replay` scenarios that apply to Trino pass (document SQL
Server-specific gaps). **Harness status:** the prebuilt harness still uses
fixed connection strings (`DSN=mock;...`, `DSN=queries;`, `DSN=parameters;`,
`DSN=replay;`) and pins `FLEX_ODBC_ODBCINI_ROOT` to an empty scratch root, so
the sidecar receives no `Server`/`Port` and the harness tiers cannot connect
to Trino until the configurable-connection-string harness change requested
from flex-odbc lands. The query/parameter
baselines are SQL Server captures (type codes and T-SQL syntax), so only the
portable subset will apply; document those gaps when the harness change is
available. The live Trino integration tests (`TrinoIntegrationTest`,
`TrinoGrpcIntegrationTest`) cover the same catalog/info/type-info/enumeration
surface in the meantime, and the harness DLL (`flex-odbc-dev/
flex_odbc_test.dll`) remains the host for direct no-DM debugging.

### Phase 3 — auth extensions, cursors, hardening (implemented except optional items)

- OAuth2 provider metadata (host-driven): implemented via `TrinoOAuth2Config`
  from the sidecar `--config` properties file: `oauth2.issuer`,
  `oauth2.discovery_url`, `oauth2.authorization_endpoint`,
  `oauth2.token_endpoint`, `oauth2.device_authorization_endpoint`,
  `oauth2.redirect_uri`, `oauth2.client_id`, `oauth2.scope`, `oauth2.flows`,
  `oauth2.default_flow`, `oauth2.client_auth`, `oauth2.http_timeout_ms`,
  `oauth2.interactive_timeout_ms`, with the Trino JDBC names
  `oauth2ClientId`, `oauth2Scope`, `oauth2TokenEndpoint` overriding the
  corresponding `oauth2.*` values. When configured and valid, `auth_config`
  lists `OAUTH2` and carries `OAuth2Provider`; an invalid configuration fails
  closed (OAuth2 is not advertised). `OAuth2Auth.access_token` maps to Trino
  `accessToken`. `supports_auth_refresh` stays false until the reconnect-based
  `refreshAuth` decided in `docs/OAUTH2.md` is implemented (Trino JDBC 484
  fixes the token at connect).
- Kerberos/integrated auth: `IntegratedAuth` maps to Trino JDBC's Kerberos
  properties from the connection string (`KerberosRemoteServiceName` is
  required; `SSL=true` is required/defaulted; `allow_ui` is not used because
  Trino JDBC runs JGSS rather than SSPI). Advertised as `INTEGRATED` and
  `supports_integrated_auth=true`.
- Client certificate TLS: `FileCertificate` accepts a PKCS#12 container
  (used directly) or a PEM chain plus optional PEM key (combined or separate;
  unencrypted PKCS#8/PKCS#1/SEC1 or password-encrypted PKCS#8). PEM material
  is packaged into a short-lived PKCS#12 file for Trino JDBC
  (`SSLKeyStorePath`/`SSLKeyStorePassword`/`SSLKeyStoreType=PKCS12`).
  `StoreCertificate` returns `IM001` because Trino JDBC needs an exportable
  keystore and the Windows CNG store path keeps non-exportable keys.
  Advertised as `CERTIFICATE` and `supports_certificate_auth=true` (see
  `docs/OPEN_QUESTIONS.md`).
- Bounded static cursor/bookmarks (implemented; `MAX_SNAPSHOT_ROWS = 100_000`
  when no `row_limit` is set; `supports_set_pos` remains false).
- Privilege catalogs: `SQLTablePrivileges` implemented via
  `information_schema.table_privileges`; `SQLColumnPrivileges` stays empty
  because Trino 483 exposes no `column_privileges` relation.
- Performance: page size, fetch behavior, memory bounds, large results.
- Hardening (implemented): Trino error codes travel as diagnostic
  `native_error` records (`failureWithRecord`), `Catalog ... not found` maps
  to `42000`, DDL does not report `affected_rows` while searched DML does
  (or `affected_rows_unavailable` when Trino returns -1), and temporary
  PEM-to-PKCS#12 keystore files are deleted when the connection closes.
- Power BI Desktop end-to-end validation (Import and DirectQuery). The
  `flex-odbc` client-simulator fixtures are runnable against a dedicated
  `flex_odbc_test.dbo` Trino container (`tests/flex-odbc-trino`): `power-bi-import`
  (226 PASS, 0 DIFF) and `power-bi-direct-query` (396 PASS, 0 DIFF) pass;
  `power-bi-direct-query-catalog` passes with 13 documented DIFFs (the SQL
  Server capture expects primary/foreign-key rows; Trino exposes none).
  `FLEX_ODBC_TRINO_DEFAULT_CONNECTION` supplies the server/catalog/schema for
  the simulator's fixed `DSN=replay;` connection string.
- Auth integration stack (`tests/flex-odbc-trino`, Keycloak 26 + dedicated
  password/JWT/certificate Trino containers): `TrinoAuthIntegrationTest`
  verifies UID/PWD, bearer and OAuth2 access tokens, PEM/PKCS#12 certificate
  auth, wrong-credential `28000`, and the OAuth2 metadata advertisement.
  Keycloak runs HTTP locally; full host-driven OAuth2 interactive acquisition
  still needs an HTTPS IdP trusted by the host.

### Phase 4 — cleanup and release

- Finalize README (connection string reference, driver registration,
  troubleshooting), registration script, packaging, release checklist.
  README, `docs/RELEASE.md`, and `scripts/register-driver.ps1` are in place.
  Remaining: decide whether to delete the inherited H2 reference backend and
  fixture catalogs (they are still a temporary test-only fixture and keep H2
  in the shaded jar), choose the release version, and run the Power BI Desktop
  Import/DirectQuery validation on a machine with Power BI.

## 5. Testing strategy

- **Unit tests** (no Trino): connection string parser, URL/property builder,
  auth mapping, type mapper, cell conversion (all types, nulls, edge values,
  wide decimals, NaN/Inf, picosecond precision, unbounded varchar), page
  builder (`max_rows`, `max_bytes`, lookahead, cancel, 64 MiB bound),
  SQLSTATE mapper, catalog row builders, attribute policy, get_info values,
  type info catalog, enumeration ordering/cap.
- **Fake JDBC provider tests**: a constructor-injected `JdbcProvider` (not a
  globally registered `java.sql.Driver`, to avoid `DriverManager` leakage)
  that returns fake connections/statements/result sets/metadata. Exercise
  `TrinoBackend`/`TrinoStatement` without a server: metadata, result sets,
  errors, cancel, paging, connection cleanup.
- **Real Trino integration tests**: Docker is available. The Compose stack in
  `tests/flex-odbc-trino` provides the anonymous Trino container on port 8081
  (catalog `flex_odbc_test` with `dbo` fixtures and `memory`); the live tests
  default to `http://localhost:8081` (`TRINO_TEST_URL` overrides). Cover:
  query types, catalog functions, parameters, `describe_param`, cancel,
  connection cleanup, auth precedence, launch-mode `--launch-material-stdin`
  end-to-end, log redaction.
- **Conformance harness**: `flex-odbc-dev/flex-odbc-test-harness.exe
  --dll flex-odbc-dev/flex_odbc_test.dll --sidecar "java -jar target/flex-odbc-trino-sidecar.jar"`.
  Lifecycle tier and `--queries` against the seeded Trino memory catalog;
  `--replay` selectively (many scenarios are SQL Server-specific). The
  `--queries` baselines were captured against H2/SQL Server; expect diffs
  (`SQL_FLOAT` 6 vs Trino `DOUBLE` 8, timestamp precision, fixture DDL) and
  plan a Trino baseline or documented skips.
- **ODBC integration test tool**: `tests/odbc-it` (C#/.NET 10) goes through
  the Windows ODBC Driver Manager (`odbc32.dll`) with a per-user HKCU DSN
  whose `Driver` path points at the host DLL, and sets the host launch config
  via `FLEX_ODBC_ODBCINST_ROOT`. It captures `SQLGetInfo`,
  `SQLGetTypeInfo`, `SQLDescribeCol`, `SQLColAttribute`, `SQLGetData`,
  `SQLTables`, and `SQLColumns` against a live Trino server. Run with
  `dotnet run --project tests/odbc-it -- --url http://localhost:8081`.

### Auth testing plan

Authentication is tested in layers: the sidecar's mapping of wire
`AuthMaterial` (and connection-string credentials when `auth` is absent) to
Trino JDBC properties, and the host's auth inference / `auth_config` /
`connect` path through the Driver Manager. The host's auth material is
authoritative when present (ADR 0009); a sidecar advertises only the families
it implements, and malformed material is `HY000`, rejected credentials
`28000`, and a missing/unsupported family `IM001`/`HYC00` as appropriate.

**Container matrix** (dedicated Trino containers, one per auth mode, each on
its own port with a `/v1/info` health check; configs under `tests/flex-odbc-trino/`
or `tests/docker/`):

| Mode | Trino container config | Sidecar mapping | Test layers |
|---|---|---|---|
| Anonymous | HTTP, `http-server.authentication.type=NONE` (current container) | `AnonymousAuth` → `user` only | JUnit, gRPC, `tests/odbc-it` (current) |
| Basic (UID/PWD) | HTTPS + `http-server.authentication.type=PASSWORD` + password file + test CA | `BasicAuth` / `UID`+`PWD` → `user`+`password` | JUnit + `tests/odbc-it` (`--auth basic`) |
| Bearer / JWT | HTTPS (or `http-server.authentication.allow-insecure-over-http=true` for test-only HTTP) + `http-server.authentication.type=JWT` + test JWKS/public key; mint a signed JWT | `BearerAuth` / `AccessToken` → `accessToken` | JUnit + `tests/odbc-it` (`--auth bearer`) |
| OAuth2 | `http-server.authentication.type=OAUTH2` + an OIDC provider (Keycloak container or a small mock OIDC server) | sidecar advertises `AuthConfigResponse.oauth2` provider metadata; host acquires the token (client credentials or device flow); `OAuth2Auth.access_token` → `accessToken` | JUnit + `tests/odbc-it` (`--auth oauth2`); interactive authorization-code flow manual/Power BI |
| Certificate | HTTPS + `http-server.authentication.type=CERTIFICATE` + test CA + client cert | `CertificateAuth` (`FileCertificate` PEM cert/key or `StoreCertificate`) → PKCS#12 keystore → `SSLKeyStorePath`/`SSLKeyStorePassword` | JUnit + `tests/odbc-it` (`--auth certificate`) |
| Kerberos / integrated | KDC + keytabs + Trino Kerberos config (phase 3, heaviest) | `IntegratedAuth` marker + connection-string `Kerberos*` properties | JUnit (keytab-based, no OS credential cache); manual for the interactive path |

**Tooling and gating:**

- **Docker containers, not the Trino development server**, are the primary
  vehicle: `trinodb/trino` with per-mode `config.properties`, TLS keystore
  files, password files, JWKS/public keys, and an OIDC provider (Keycloak or
  a mock) for OAuth2. Use Docker Compose or scripts under `tests/flex-odbc-trino/`
  so each mode can be started/stopped on demand; the default anonymous
  container stays the fast path for `mvn verify` and `tests/odbc-it`. Running
  Trino from the `trinodb/trino` source tree is heavier (JDK 21+ build,
  in-process test utilities) and is not needed for an external ODBC sidecar;
  use Trino's `testing/trino-testing-containers` module only if programmatic
  Java control is wanted.
- **JUnit integration tests**: parameterize by `TRINO_TEST_URL` plus auth
  settings (`TRINO_TEST_AUTH`, user/password/token/cert paths) and gate the
  auth matrix behind an optional Maven profile or environment variable so the
  default `mvn verify` runs anonymous only. Use Testcontainers for lifecycle
  management where it helps.
- **`tests/odbc-it`**: add `--auth` options (`anonymous`, `basic --user
  --password`, `bearer --token`, `oauth2 --token`, `certificate --cert --key
  --password`) and write the corresponding DSN keys (`UID`/`PWD`,
  `AccessToken`, etc.) so the host's inference, `auth_config`, and `connect`
  path are exercised through the Driver Manager.
- **Conformance harness**: the harness needs the configurable connection
  string / uid+pwd / auth inputs requested from flex-odbc before it can run
  against authenticated Trino; until then the JUnit and `tests/odbc-it` paths
  cover auth.
- **Acceptance per mode**: correct credentials connect and query; wrong
  credentials return `28000`; a family the sidecar does not advertise is
  `IM001` (host) or `HYC00`/`28000` (sidecar); no password, token, key, or
  PEM bytes appear in logs or diagnostics; OAuth2 provider metadata is
  validated fail-closed (`IM001`) and token refresh (if advertised) is
  tested against the IdP.

- **End-to-end with the installed driver**: register the driver key
  (`scripts/register-driver.ps1 -Apply`, elevated) and run `--dm` or a small
  ODBC client (Power BI / pyodbc).

## 6. Risks and open questions

1. **Trino JDBC metadata behavior** — `getTables`/`getColumns` with null
   catalog, `getProcedures` (empty), `getParameterMetaData` (`DESCRIBE
   INPUT`), `getObject` types for `TIME`/`TIMESTAMP WITH TIME ZONE` and
   complex types. Verify with a real Trino early (phase 1 spike).
2. **Cancellation thread-safety** — calling `Statement.cancel()` from a
   watcher thread while `execute`/`next` is blocked. Verify against real
   Trino; fall back to token checks between rows if needed.
3. **Decimal scale** — whether Trino metadata scale always matches value
   scale for expressions; metadata is authoritative, mismatch fails the
   fetch.
4. **Complex types** — `ARRAY`/`MAP`/`ROW` mapped to `SQL_VARCHAR` text;
   confirm this is acceptable for target clients (Power BI/Excel).
5. **`max_bytes` page budget** — efficient encoded-size estimation for
   `Page`; avoid O(n²) serialization for large pages.
6. **Trino `user` requirement** — anonymous connections need a default user;
   confirm the default (`flex-odbc`) and document.
7. **`SQL_ATTR_CURRENT_CATALOG` vs schema** — ODBC has no schema attribute;
   confirm how Power BI sets catalog/schema (connection string vs attribute).
8. **Trino JDBC version pinning** — 484 is current; check Java 17
   compatibility and upgrade cadence.
9. **Host 0.1.1 vs repo** — protos are identical; the installed driver is
   0.1.1. Use the prebuilt harness and test-trust-seam DLL from the
   `flex-odbc-dev/` developer bundle for harness runs (no Rust
   toolchain or `../flex-odbc/target` dependency).
10. **NaN/±Infinity** — resolved: `SQL_ERROR`/`22003`.
11. **`TIME`/`TIMESTAMP WITH TIME ZONE`** — resolved: convert to local time
    and report `SQL_TYPE_TIME`/`SQL_TYPE_TIMESTAMP`; offset is not carried
    on the wire (see §3.6).

## 7. Configuration reference

Driver key `HKLM\SOFTWARE\ODBC\ODBCINST.INI\flex-odbc-trino` (64-bit view).
It uses the same installed `flex_odbc.dll` as the existing `flex-odbc` key
and points at this sidecar; the existing `flex-odbc` key is left untouched.

```text
Driver                  = C:\Program Files\flex-odbc\flex_odbc.dll
Setup                   = C:\Program Files\flex-odbc\flex_odbc_setup.dll
SetupSchema             = C:\Program Files\flex-odbc\config\setup-schema.json
ProtocolType            = protobuf
SidecarLaunchExecutable = <path to java.exe>
SidecarLaunchArgs       = -jar "<path to flex-odbc-trino-sidecar.jar>"
SidecarLaunchTimeoutMs  = 30000
SidecarIdleTimeoutMs    = 300000
TransportMaxCallMs      = 3600000
SqlDialect              = ansi
```

Operator-started mode replaces the launch values with `TransportEndpoint`
and `TransportTokenFile` (or `TransportTlsCert`/`TransportTlsKey`).

Sidecar-side configuration (deployment-wide Trino JDBC defaults such as
`SSL`, `SSLTrustStorePath`, `SSLTrustStorePassword`, `SSLTrustStoreType`,
`SSLUseSystemTrustStore`, `SSLVerification`, `hostnameInCertificate`, and
OAuth2 provider metadata) lives in an optional properties file passed with
`--config`, for example through `SidecarLaunchArgs`:

```text
SidecarLaunchArgs = -jar "C:\path\to\flex-odbc-trino-sidecar.jar" --config "C:\ProgramData\flex-odbc\trino.properties"
```

The file is `key=value` lines with literal values (`#`/`!` comments) and
exact, case-sensitive Trino JDBC property names; an unknown key is a startup
error. Connection-string and DSN values override the file's connection
defaults. OAuth2 provider metadata uses the sidecar-level `oauth2.*` keys
with OAuth2/OIDC standard snake_case names (`oauth2.issuer`,
`oauth2.discovery_url`, `oauth2.authorization_endpoint`,
`oauth2.token_endpoint`, `oauth2.device_authorization_endpoint`,
`oauth2.redirect_uri`, `oauth2.client_id`, `oauth2.scope`, `oauth2.flows`,
`oauth2.default_flow`, `oauth2.client_auth`, `oauth2.http_timeout_ms`,
`oauth2.interactive_timeout_ms`, `oauth2.discover`); the Trino JDBC names
`oauth2ClientId`, `oauth2Scope`, and `oauth2TokenEndpoint` override the
corresponding `oauth2.*` values. The baseline is `oauth2.issuer` (or
`oauth2.discovery_url`) plus `oauth2.client_id`; `oauth2.discover=true`
(planned; see `docs/OAUTH2.md`) enables optional 401-challenge discovery. The
`FLEX_ODBC_TRINO_OAUTH2_*` environment variables are removed.
`scripts/register-driver.ps1 -ConfigPath <file>` appends `--config` to
`SidecarLaunchArgs`.

`scripts/register-driver.ps1` writes the `flex-odbc-trino` key by default.

## 8. References

- `flex-odbc-dev/docs/developer/sidecar-guide.md`
- `flex-odbc-dev/proto/*.proto`
- Optional references from the flex-odbc repository (not in the dev bundle):
  `../flex-odbc/docs/developer/odbc-support.md`,
  `../flex-odbc/docs/developer/conversion-matrix.md`,
  `../flex-odbc/docs/developer/grpc-deployment.md`
- Trino JDBC driver documentation: https://trino.io/docs/current/client/jdbc.html

## 9. Review findings incorporated

The first plan review (model: custom Fable) found the following; each is
addressed above:

- **High** — `WireBackend` not reusable as-is (per-statement connection,
  auth rejection, missing `max_bytes`, missing `GET_TYPE_INFO` route,
  hard-coded `auth_config`, no per-call timeout, transaction contradiction,
  NaN/Inf and picosecond precision). Addressed in §3.0, §3.5, §3.6, §3.7,
  §3.9.
- **Medium** — unbounded `VARCHAR`/`VARBINARY`, `ColumnDetail` not
  projectable, decimal-scale strategy, catalog semantics/streaming/empty
  schemas, `describe_param` risk, lifecycle cleanup, diagnostics,
  `unimplemented_functions`, registration script defaults, test gaps.
  Addressed in §3.0, §3.6, §3.7, §3.8, §3.10, §5, §6, §7.
- **Low** — derive types from `getColumnType()` + precision/scale, verify
  `getUpdateCount()`, live `SQL_ATTR_CURRENT_CATALOG` get, shade verification,
  `{fn CONVERT}` type names. Addressed in §3.2, §3.6, §3.7, §3.9, §3.4.

## 10. Decisions

Resolved with the user:

1. **Driver key name**: register a separate `flex-odbc-trino` key using the
   same installed `flex_odbc.dll`; do not reuse or overwrite the existing
   `flex-odbc` key.
2. **Transactions**: Trino has no transactions. ODBC's default is
   `SQL_AUTOCOMMIT_ON`; setting `SQL_AUTOCOMMIT_OFF` returns `HYC00`.
   `SQL_TXN_CAPABLE` = `SQL_TC_NONE`.
3. **Unbounded `VARCHAR`/`VARBINARY`**: report `column_size` 256 for
   unbounded `VARCHAR`/`VARBINARY`; `SQL_LONGVARCHAR`/`SQL_LONGVARBINARY`
   report 8192.
4. **Precision > 9**: truncate to nanoseconds (`decimal_digits` 9).
5. **H2 reference backend**: keep only as long as needed, test-only, not
   selectable by end users and not documented as available; remove in phase 1.
6. **`SqlDialect=ansi`**: keep `ansi`; the host normalizes ODBC escapes to
   ANSI, so no sidecar escape translator is needed.
7. **Launch timeout / long queries**: `SidecarLaunchTimeoutMs=30000`,
   `TransportMaxCallMs=3600000`.

8. **NaN/±Infinity**: return `SQL_ERROR`/`22003`.
9. **`TIME`/`TIMESTAMP WITH TIME ZONE`**: convert to local time and report
   `SQL_TYPE_TIME`/`SQL_TYPE_TIMESTAMP`; the host's `SQL_C_CHAR` conversion
   yields ISO text without offset (the wire has no timezone field).
10. **Phase 2 parameters**: bind `TIME`/`TIMESTAMP` with typed `setObject`
    (`Types.TIME`/`Types.TIMESTAMP`) to keep nanoseconds; bind
    `SQL_TINYINT` as a `SMALLINT` literal because ODBC tinyint is unsigned
    while Trino's is signed; bind nulls with untyped `setObject(null)`
    (Trino rejects `setNull(..., Types.OTHER)`).
11. **`SQL_ATTR_METADATA_ID`**: statement-scoped (0/1; `HY024` otherwise,
    `HY009` for null name arguments under `SQL_TRUE`); connection-scoped
    stays `HYC00`.
12. **Catalog `row_count`**: streaming catalog pages report `first_row`
    always and `row_count` as the exact total on the final page (0/unknown on
    intermediate pages).
13. **`SQLGetTypeInfo` rows**: 15 ODBC-standard types (`bit`, `smallint`,
    `integer`, `bigint`, `real`, `double precision`, `decimal`, `char`,
    `varchar`, `longvarchar`, `varbinary`, `longvarbinary`, `date`, `time`,
    `timestamp`) with Trino names in `LOCAL_TYPE_NAME`; datetime codes follow
    the effective `SQL_ATTR_ODBC_VERSION`.
14. **OAuth2 design**: the host stays on generic IdP-direct flows
    (authorization code, client credentials, device code) and refreshes at
    the IdP token endpoint; the sidecar returns IdP metadata and never maps
    Trino's `x_redirect_server`/`x_token_server` to IdP endpoints. Baseline
    config is `oauth2.issuer` + `oauth2.client_id`; 401-challenge discovery
    is opt-in (`oauth2.discover=true`). Refresh is applied by reconnecting
    the JDBC connection; mid-query refresh fails the query with a clear
    SQLSTATE. See `docs/OAUTH2.md`.
