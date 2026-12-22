# flex-odbc-trino

A Java **sidecar** for the [flex-odbc](https://github.com/flex-connect/flex-odbc)
host that connects ODBC applications to **Trino**.

The host (`flex_odbc.dll`, 0.1.1) owns the ODBC C ABI and forwards every
operation to this process over TLS gRPC (`Sidecar.Call`, protocol version 1).
This sidecar owns the Trino JDBC connections, statements, result data, catalog
semantics, and SQLSTATEs. The contract is the
[sidecar guide](https://github.com/flex-connect/flex-odbc/blob/main/docs/developer/sidecar-guide.md).

The project started from `flex-odbc-dev/samples/java-sample`. The flex-odbc
developer bundle extracted to `flex-odbc-dev/` (gitignored, unversioned) is
the single source for the protocol schema (`flex-odbc-dev/proto`), the
prebuilt conformance harness, mock sidecar, test DLL, fixtures, docs, and
samples; no Rust toolchain or `../flex-odbc/target` is needed. Extract or
upgrade it with `scripts/extract-dev-bundle.ps1` before building; override
the proto path with `-Dflex.odbc.proto.dir=...` if needed. A checkout of the
flex-odbc repository (sibling `../flex-odbc` locally) is optional reference
only (extra docs and host source). See [`docs/PLAN.md`](docs/PLAN.md) for
the implementation plan and current status.

## Status

Phase 1 (Trino connection and query path) and phase 2 (prepared statements,
parameters, catalog, info) are implemented: Trino JDBC connect (anonymous,
basic, uid-only, bearer/OAuth2 access token), direct and prepared execution
with real JDBC parameter binding, typed results with `ColumnDetail`,
`max_rows`/`max_bytes` paging, cancellation, per-call timeout, SQLSTATE
mapping, `SQLDescribeParam`, `SQLTables`/`SQLColumns` (streaming pages),
empty PK/FK/statistics/special/procedures/privileges catalogs,
`SQLGetTypeInfo` (15-row ODBC-standard Trino type catalog),
`SQLGetInfo` values and the 61-value hello advertisement, catalog/schema
enumeration, statement `SQL_ATTR_METADATA_ID`, connection catalog/access-mode
attributes, multi-statement batches, and `{escape}` handling. The JUnit suite
(including live Trino 483 integration tests when reachable) passes.

Not yet implemented (phase 3+): static cursors/bookmarks/`SQLSetPos`, output
parameters, OAuth2 provider metadata, Kerberos/integrated and certificate
auth, and transactions (autocommit ON only). See `docs/PLAN.md` for the
phases.

## Build

Requires JDK 17 and Maven.

```powershell
mvn -B verify                 # checkstyle + JUnit + shaded jar
mvn -B package -DskipTests    # jar only
# -> target\flex-odbc-trino-sidecar.jar
```

The shaded jar's main class is `dev.flexconnect.odbc.Main`. It bundles the
Trino JDBC driver (`io.trino:trino-jdbc:484`), gRPC, and protobuf.

## Run the sidecar

The host is always the gRPC client. In operator-started mode, start the
sidecar first:

```powershell
java -jar target\flex-odbc-trino-sidecar.jar `
  --tls-cert server.pem --tls-key server-key.pem `
  --client-ca client-ca.pem --bind 127.0.0.1:8443
```

```text
flex-odbc-trino-sidecar --tls-cert <PEM> --tls-key <PEM>
    [--bind <ADDR>] [--client-ca <PEM>] [--token-file <PATH>]
    [--idle-timeout-ms <N>] [--principal <NAME>] [--config <FILE>]
flex-odbc-trino-sidecar --launch-material-stdin [--bind <ADDR>]
    [--idle-timeout-ms <N>] [--principal <NAME>] [--config <FILE>]
```

- `--tls-cert` and `--tls-key` are required unless `--launch-material-stdin`
  is used. At least one of `--client-ca` (mutual TLS) or `--token-file`
  (bearer token) is required; there is no anonymous or plaintext mode.
- `--launch-material-stdin` reads the certificate chain, private key, and
  bearer token from stdin (the host's launch-mode payload).
- `--bind` defaults to `127.0.0.1:8443`; `--idle-timeout-ms` defaults to
  300000 (`0` disables the idle close).
- `--config` names the optional sidecar properties file (see below). In
  host-launched mode pass it through `SidecarLaunchArgs`, for example
  `SidecarLaunchArgs = -jar "C:\path\to\flex-odbc-trino-sidecar.jar" --config "C:\ProgramData\flex-odbc\trino.properties"`.
- Logs go to stderr only. A successful bind writes
  `flex-odbc-trino-sidecar: grpc listening on <addr>`.
- `FLEX_ODBC_TRINO_BACKEND` selects the backend: unset, blank, or `trino` is
  the Trino backend; anything else is a usage error.

### Sidecar configuration file

The optional `--config` file holds deployment-wide Trino JDBC settings and
OAuth2 provider metadata. It is a `key=value` file: blank lines and lines
starting with `#` or `!` are ignored, values are literal (no backslash
escapes, so Windows paths work as written), and keys are the exact,
case-sensitive Trino JDBC property names (see the
[Trino JDBC documentation](https://trino.io/docs/current/client/jdbc.html)).
An unknown key or a wrong-case key is a startup error.

```properties
# Trino JDBC defaults (client connection-string and DSN values override)
SSL=true
SSLTrustStorePath=C:\ProgramData\flex-odbc\certs\truststore.p12
SSLTrustStorePassword=changeit
SSLTrustStoreType=PKCS12

# Host-driven OAuth2 provider metadata
oauth2.issuer=https://localhost:8180/realms/trino
oauth2ClientId=flex-odbc-trino
oauth2Scope=openid
```

- Keys without an `oauth2` prefix are Trino JDBC connection defaults
  (`SSL`, `SSLTrustStorePath`, `SSLTrustStorePassword`, `SSLTrustStoreType`,
  `SSLUseSystemTrustStore`, `SSLVerification`, `SSLKeyStore*`,
  `hostnameInCertificate`, `httpProxy`, `socksProxy`, `sessionUser`, `roles`,
  `sessionProperties`, `extraCredentials`, `path`, and so on). They fill
  properties missing from the application connection string and the DSN;
  explicit connection-string and DSN values win.
- OAuth2 provider metadata uses the sidecar-level `oauth2.*` keys with the
  OAuth2/OIDC standard snake_case names: `oauth2.issuer`,
  `oauth2.discovery_url`, `oauth2.authorization_endpoint`,
  `oauth2.token_endpoint`, `oauth2.device_authorization_endpoint`,
  `oauth2.redirect_uri`, `oauth2.client_id`, `oauth2.scope`, `oauth2.flows`,
  `oauth2.default_flow`, `oauth2.client_auth`, `oauth2.http_timeout_ms`, and
  `oauth2.interactive_timeout_ms`. The Trino JDBC property names
  `oauth2ClientId`, `oauth2Scope`, and `oauth2TokenEndpoint` override the
  corresponding `oauth2.client_id`, `oauth2.scope`, and
  `oauth2.token_endpoint` values. `oauth2.flows` accepts the OAuth grant
  names `authorization_code`, `client_credentials`, and `device_code` (or
  `urn:ietf:params:oauth:grant-type:device_code`); `oauth2.client_auth`
  accepts `basic`/`client_secret_basic` and `post`/`client_secret_post`. An
  unknown `oauth2.*` key fails closed (OAuth2 is not advertised).
  `oauth2ClientSecret` is host-side; use `OAuth2ClientSecret` in the
  connection string.
- Precedence for connection keys: connection string > DSN >
  `--config` defaults > `FLEX_ODBC_TRINO_DEFAULT_CONNECTION` > Trino JDBC
  defaults.
- A malformed line, an unknown key, or an unreadable file is a startup error
  (exit 2).

## Driver registration

The host reads configuration only from the `ODBCINST.INI` driver key
(`HKLM\SOFTWARE\ODBC\ODBCINST.INI\<driver>`, 64-bit view). Register a
**separate** `flex-odbc-trino` key that uses the same installed
`flex_odbc.dll` and points at this sidecar; do not reuse or overwrite the
existing `flex-odbc` key. For host-launched mode the key needs:

```text
Driver                  = C:\Program Files\flex-odbc\flex_odbc.dll
Setup                   = C:\Program Files\flex-odbc\flex_odbc_setup.dll
SetupSchema             = C:\path\to\flex-odbc-trino\config\setup-schema.json
ProtocolType            = protobuf
SidecarLaunchExecutable = C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot\bin\java.exe
SidecarLaunchArgs       = -jar "C:\path\to\flex-odbc-trino\target\flex-odbc-trino-sidecar.jar"
SidecarLaunchTimeoutMs  = 30000
SidecarIdleTimeoutMs    = 300000
TransportMaxCallMs      = 3600000
SqlDialect              = ansi
```

`config/setup-schema.json` is the Trino setup dialog schema (Server, Port,
Catalog, Schema, UID, PWD, SSL/truststore, AccessToken, certificate, and
Kerberos fields). The installed `C:\Program Files\flex-odbc\config\setup-schema.json`
is the SQL Server sample schema and does not show Catalog/Schema.

`SqlDialect=ansi` is required: the host's default `tsql` profile rewrites
`[identifier]` and `TOP`, which are not Trino syntax. The `ansi` profile
applies the ODBC escape rewrites (`{fn ...}`, `{d}`, `{t}`, `{ts}`, `{oj}`,
`{interval}`, `{fn CONVERT}`) and leaves Trino SQL alone.

`scripts/register-driver.ps1` writes the `flex-odbc-trino` key (requires
elevation; pass `-Apply` to modify the registry).

Note: host 0.1.1 resolves the `flex-odbc` fallback driver key (per-driver key
resolution is ADR 0032, a later host feature). To use this sidecar with the
installed 0.1.1 host through the Driver Manager, point the `flex-odbc` key at
this jar (`-DriverName flex-odbc`) or run the test process with
`FLEX_ODBC_ODBCINST_ROOT` pointing at an isolated HKCU root (as
`tests/odbc-it` does).

## Connection string

The sidecar receives the final ODBC connection string from the host. Keys are
case-insensitive; values may be braced (`{...}`) to contain semicolons, with
`}}` for a literal `}`. Unknown keys are ignored (ODBC client boilerplate such
as `Driver`, `DSN`, `APP`, `WSID`). The minimum is:

```text
Server=trino.example.com;Port=8443;Catalog=hive;Schema=default;UID=user;PWD=secret;SSL=true
```

| ODBC key | Trino URL / JDBC property | Notes |
|---|---|---|
| `Server`, `Host` | URL host | Required |
| `Port` | URL port | Default 8080 (443 when SSL is on) |
| `Catalog` | URL path / `catalog` | Optional default catalog |
| `Schema` | URL path / `schema` | Optional; requires `Catalog` |
| `UID`, `User` | `user` | Defaults to `flex-odbc` |
| `PWD`, `Password` | `password` | Basic auth |
| `SSL`, `SSLEnabled` | `SSL` | `true`/`false` |
| `SSLVerification` | `SSLVerification` | `FULL` (default), `CA`, `NONE`; never default `NONE` |
| `SSLTrustStorePath`, `SSLTrustStorePassword`, `SSLTrustStoreType`, `SSLUseSystemTrustStore` | same names | Server trust |
| `SSLKeyStorePath`, `SSLKeyStorePassword`, `SSLKeyStoreType`, `SSLUseSystemKeyStore` | same names | Client certificate TLS |
| `HostnameInCertificate` | `hostnameInCertificate` | |
| `AccessToken` | `accessToken` | JWT bearer |
| `ExternalAuthentication` | `externalAuthentication` | Trino browser flow; opt-in only |
| `KerberosRemoteServiceName`, `KerberosPrincipal`, `KerberosConfigPath`, `KerberosKeytabPath`, `KerberosCredentialCachePath`, `KerberosUseCanonicalHostname`, `KerberosServicePrincipalPattern`, `KerberosDelegation` | same names | Kerberos / integrated auth |
| `Source` | `source` | |
| `ClientInfo`, `ClientTags`, `TraceToken` | `clientInfo`, `clientTags`, `traceToken` | |
| `TimeZone`, `Locale`, `ApplicationNamePrefix` | `timezone`, `locale`, `applicationNamePrefix` | |
| `Compression`, `DisableCompression` | `disableCompression` | |
| `QueryMaxLength` | `queryMaxLength` | |
| `ExtraCredential.<name>` | `extraCredentials` | `name:value,...` |
| `Roles` | `roles` | `catalog:role,...` |
| `SessionProperties` | `sessionProperties` | `catalog.prop:value,...` |
| `ResourceEstimates` | `resourceEstimates` | |
| `ExtraHeaders` | `extraHeaders` | |
| `HttpProxy`, `SocksProxy` | `httpProxy`, `socksProxy` | |
| `ExplicitPrepare` | `explicitPrepare` | |
| `AssumeLiteralNamesInMetadataCallsForNonConformingClients`, `AssumeLiteralUnderscoreInMetadataCallsForNonConformingClients`, `AssumeNullCatalogMeansCurrentCatalog` | same names | |
| `Timeout`, `Encoding`, `ValidateConnection`, `DisallowLocalRedirect` | same names (lowercase) | |
| `SqlPath` | `path` | |
| `SessionUser` | `sessionUser` | |
| `SqlDialect` | host-consumed | Set to `ansi` in the driver key |
| `Trusted_Connection`, `Integrated Security` | host-consumed | Host selects integrated auth |

The host rejects the sidecar-owned OAuth2 provider keys
(`OAuth2Preset`, `OAuth2Flow`, `OAuth2ClientId`, `OAuth2ClientAuth`,
`OAuth2DiscoveryUrl`, `OAuth2Issuer`, `OAuth2AuthorizationEndpoint`,
`OAuth2TokenEndpoint`, `OAuth2DeviceAuthorizationEndpoint`, `OAuth2Scope`,
`OAuth2RedirectUri`, `OAuth2HttpTimeoutMs`, `OAuth2InteractiveTimeoutMs`) with
`IM001`. The host-side OAuth2 keys `OAuth2ClientSecret`,
`OAuth2AccessToken`, `OAuth2RefreshToken`, and `OAuth2Proxy` are allowed (and
redacted on the wire as appropriate). Configure provider metadata with the
environment variables below; the host acquires the token and sends it as
`OAuth2Auth.access_token`.

### DSN lookup and default connection fallback

When the connection string names a `DSN` and omits keys such as `Server`,
`Port`, `Catalog`, `Schema`, or `UID`, the sidecar reads the DSN's values from
the Windows ODBC registry (`HKCU`, then `HKLM`, including the 32-bit view).
This covers connection strings that carry both `DRIVER` and `DSN`: the host
suppresses DSN resolution when `DRIVER` is explicit, and the Driver Manager
may pass only the `DRIVER` keyword to the driver. Explicit connection-string
keys win over DSN values.

When the connection string still carries no `Server`/`Host` (for example the
Power BI simulator's fixed `DSN=replay;`, or a Driver Manager call that
stripped the DSN), the sidecar falls back to
`FLEX_ODBC_TRINO_DEFAULT_CONNECTION`:

```text
FLEX_ODBC_TRINO_DEFAULT_CONNECTION=Server=localhost;Port=8081;Catalog=flex_odbc_test;Schema=dbo;UID=test
```

If that variable is unset and the connection string names a `DRIVER` but no
`DSN` (the Driver Manager can pass only `DRIVER=flex-odbc` for a
`DRIVER=...;DSN=...;` string), the sidecar uses the only registered DSN for
that driver that has a `Server`/`Host`. If more than one such DSN exists, set
`FLEX_ODBC_TRINO_DEFAULT_CONNECTION` or use a DSN-only connection string.

Keys present in the application connection string override the fallback. A
connection string that names its own `Server` ignores the fallback entirely.
Sidecar `--config` defaults (for example `SSL` and `SSLTrustStorePath`) fill
any key still missing after the connection string and DSN are merged.

### OAuth2 provider metadata

The host drives OAuth2 token acquisition from the sidecar's `auth_config`
reply. Configure the provider out-of-band in the `--config` file (the
connection string must not carry `OAuth2*` keys):

```properties
oauth2.issuer=https://issuer.example.com
oauth2.client_id=flex-odbc-trino
oauth2.scope=openid
# optional: oauth2.discovery_url, oauth2.authorization_endpoint,
# oauth2.token_endpoint, oauth2.device_authorization_endpoint,
# oauth2.redirect_uri, oauth2.flows, oauth2.default_flow,
# oauth2.client_auth (basic|client_secret_basic|post|client_secret_post),
# oauth2.http_timeout_ms, oauth2.interactive_timeout_ms
# Trino JDBC overrides: oauth2ClientId, oauth2Scope, oauth2TokenEndpoint
```

When no OAuth2 key is set or the configuration is invalid, the sidecar does
not advertise OAuth2. A malformed configuration is logged to stderr (without
values) and fails closed.

**Design decision (see [`docs/OAUTH2.md`](docs/OAUTH2.md)).** The host stays
on generic IdP-direct flows (authorization code, client credentials, device
code) and refreshes at the IdP token endpoint; the sidecar returns IdP
metadata and never maps Trino's `x_redirect_server`/`x_token_server` to IdP
endpoints. The baseline configuration is `oauth2.issuer` (or
`oauth2.discovery_url`) plus `oauth2.client_id`; the host performs OIDC
discovery. Optional 401-challenge discovery (`oauth2.discover=true`, Trino
484+) and reconnect-based `refreshAuth` are decided but not yet implemented.

### Integrated and certificate authentication

- **Integrated (Kerberos):** the sidecar maps `IntegratedAuth` to Trino JDBC's
  Kerberos properties from the connection string. `KerberosRemoteServiceName`
  is required; `SSL=true` is required (and defaults to true for this family).
  Example:
  `Server=trino.example.com;KerberosRemoteServiceName=trino;KerberosPrincipal=user@EXAMPLE.COM;SSL=true`.
- **Certificate:** `CertificateFile` may be a PKCS#12 container (with
  `CertificatePassword` when encrypted) or a PEM chain with a separate or
  combined PEM private key (`CertificateKeyFile`, optional). PEM keys may be
  unencrypted (PKCS#8/PKCS#1/SEC1) or encrypted PKCS#8. PEM material is
  converted to a temporary PKCS#12 keystore for the Trino JDBC driver. Windows
  certificate-store thumbprints (`StoreCertificate`) are not supported and
  return `IM001`.

## Test

```powershell
mvn -B verify
```

The conformance harness, mock sidecar, and test DLL are the prebuilt ones in
the flex-odbc developer bundle extracted to `flex-odbc-dev/` (no Rust
toolchain or `../flex-odbc/target` needed). Extract or upgrade it with:

```powershell
.\scripts\extract-dev-bundle.ps1 -ZipPath "$env:USERPROFILE\Downloads\flex-odbc-0.1.1-dev-x64.zip"
```

The harness drives the sidecar over TLS:

```powershell
flex-odbc-dev\flex-odbc-test-harness.exe `
  --dll flex-odbc-dev\flex_odbc_test.dll `
  --sidecar "java -jar target\flex-odbc-trino-sidecar.jar"
```

Use the bundled `flex_odbc_test.dll` for `--dll` + `--sidecar` runs; the
MSI-installed release `flex_odbc.dll` is for `--dm` runs. The dev bundle's
`test-data/` is the single fixture source for the harness and the inherited
H2 tests (`FLEX_ODBC_TEST_DATA` overrides it); there is no local copy.

Note: the prebuilt harness still uses fixed DSNs (`DSN=mock;...`,
`DSN=queries;`, `DSN=parameters;`, `DSN=replay;`) and an empty scratch
`FLEX_ODBC_ODBCINI_ROOT`, so it has no Trino `Server`/`Port` to connect with
until the configurable-connection-string harness change requested from
flex-odbc lands. The live Trino JUnit
integration tests cover the same catalog/info/type-info/enumeration surface
in the meantime.

### ODBC integration test tool

`tests/odbc-it` is a C# (.NET 10) console tool that loads the installed
`flex_odbc.dll` directly and captures the ODBC surface: `SQLGetInfo`,
`SQLGetTypeInfo`, `SQLDescribeCol`, `SQLColAttribute`, `SQLGetData`,
`SQLTables`, and `SQLColumns`. It creates an isolated HKCU driver key via
`FLEX_ODBC_ODBCINST_ROOT` (the real HKLM `flex-odbc` key is untouched) and
launches this sidecar in host-launched mode:

```powershell
dotnet run --project tests\odbc-it -- --url http://localhost:8081
```

See [`tests/odbc-it/README.md`](tests/odbc-it/README.md) for options. The
JUnit integration tests (`TrinoIntegrationTest`, `TrinoGrpcIntegrationTest`)
run during `mvn verify` when Trino is reachable and skip otherwise.

## Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Connect fails with `08001` "connection string is missing Server" | The connection string has no `Server`/`Host`; set it in the DSN or connection string. If the Driver Manager stripped the DSN (for example a `DRIVER=...;DSN=...;` string), set `FLEX_ODBC_TRINO_DEFAULT_CONNECTION` or use a DSN-only connection string. |
| Power BI reports "no ODBC error information was available" | The Driver Manager can drop the driver's connect diagnostic. Check the sidecar stderr and the DM trace; a `DRIVER=...;DSN=...;` connection string may reach the driver as `DRIVER` only. The sidecar resolves the DSN from the registry or, when only `DRIVER` remains, the single registered DSN for that driver; if multiple DSNs exist, set `FLEX_ODBC_TRINO_DEFAULT_CONNECTION` or use a DSN-only connection string. |
| Connect fails with `HY000` "integrated and certificate authentication require SSL=true" | Add `SSL=true` (or remove `SSL=false`); both families require TLS. |
| Connect fails with `HY000` "integrated authentication requires KerberosRemoteServiceName" | Add `KerberosRemoteServiceName` (and keytab/ccache/Kerberos settings) to the connection string. |
| OAuth2 is rejected with `IM001` | OAuth2 provider metadata is not configured or failed validation (check the sidecar stderr warning); set `oauth2.issuer`, `oauth2ClientId`, and `oauth2Scope` in the `--config` file. |
| Certificate connect fails with `IM001` | Check the certificate/key paths are absolute sidecar-local paths, the password is right, and the key matches the certificate. `StoreCertificate` thumbprints are not supported; use `CertificateFile`. |
| `SQLTables` with an empty schema returns schema rows | Deliberate Power BI schema enumeration (`SQLTables(catalog, "", "")`); other empty patterns match only an empty name. |
| Catalog calls show `row_count` 0 on the first page | Catalog rows stream from Trino; `row_count` becomes exact on the final page. |
| `{call ...}` or `{guid ...}` returns `HYC00` | Trino has no stored procedures or GUID literal type. |
| Multi-statement text executes sequentially | The sidecar splits top-level semicolons and serves later results via `SQLMoreResults`. |
| Static cursor fails with `HY000` snapshot limit | Static cursors materialize in memory; set `SQL_ATTR_MAX_ROWS` (`row_limit`) or use a forward-only cursor. The hard bound is 100,000 rows. |
| `SQLSetPos` returns `HYC00` | Trino result sets are read-only; static snapshots support scroll/bookmark fetches only. |
| `mvn` intermittently fails with missing classes under `target\classes` | A concurrent IDE Java build (VS Code JDT LS) is rewriting the output directory; retry or build in a clean checkout. |
| ODBC Administrator Test button seems to do nothing and `SQL.LOG` stays empty | The driver's Configure dialog Test button uses the host's in-process test path, not the Driver Manager, so it writes no DM trace; its result is the inline status text at the bottom of the dialog. Use 64-bit `C:\Windows\System32\odbcad32.exe` (the driver is 64-bit), and use a DM client (for example `DSN=trino` from a 64-bit app) when you need a DM trace. |

## Power BI simulator and auth stack

The Power BI replay fixtures live in the sibling `flex-odbc` checkout
(`tools/client-simulator`). The Compose stack in `tests/flex-odbc-trino`
provides the anonymous Trino container (`flex-odbc-trino-anon`, port 8081,
catalog `flex_odbc_test.dbo`) plus the auth containers (password,
JWT/Keycloak, certificate); see
[`tests/flex-odbc-trino/README.md`](tests/flex-odbc-trino/README.md) for the
startup commands and the simulator command.

## Release

See [`docs/RELEASE.md`](docs/RELEASE.md) for the release checklist and
`docs/OPEN_QUESTIONS.md` for open product decisions.

## Packages

```text
Main -> server -> controller -> backend -> model
                                  |          |
                                  +-> view --+-> Trino JDBC
```

- `Main` (`dev.flexconnect.odbc`) — composition root.
- `server` — TLS listener, per-channel session, auth, cancel interception,
  launch material, idle close, authorization hook.
- `controller` — request router and environment/connection/statement handlers.
- `view` — protobuf `Result`/`Page`/`Row`/`Cell` projection and response
  factories.
- `backend` — `SidecarBackend`, `WireBackend`, `TrinoBackend`, the seam
  interfaces, and the inherited `H2Backend` reference backend.
- `model` — protobuf-free domain types (columns, cells, pages, cursors,
  decimals, dates/times).

## License

Licensed under the [Apache License, Version 2.0](LICENSE). See
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) for the licenses of
bundled third-party dependencies.
