# flex-odbc developer bundle: requested changes

Status: request from the `flex-odbc-trino` project (a Java Trino sidecar built
on flex-odbc 0.1.1). Target: future `flex-odbc-<version>-dev-x64.zip` releases
and the flex-odbc docs that describe them.

## 1. Context

`flex-odbc-trino` is a Java sidecar; its developers need JDK 17 + Maven and
.NET 10 for the ODBC integration tool. They do not have a Rust toolchain and
must not depend on `../flex-odbc/target` or an MSI install of the driver.

Today the project extracts the developer bundle to `flex-odbc-dev/` and uses
it as its single source for:

- `proto/*.proto` — Maven build (`flex.odbc.proto.dir`);
- `flex_odbc_test.dll` — host DLL for `tests/odbc-it` (and the harness);
- `test-data/customers.csv`, `test-data/orders.csv` — inherited test fixtures;
- `docs/developer/sidecar-guide.md` — the sidecar contract;
- `flex-odbc-test-harness.exe`, `flex-odbc-mock-sidecar.exe`,
  `test-data/expected/` — conformance tooling;
- `samples/java-sample/` (seeded the project), `samples/csharp-sample/`,
  `samples/rust-sample/` — reference source.

## 2. Requested changes to the developer zip

### 2.1 Remove the Rust crates and the workspace manifest

Remove from the bundle:

- `crates/flex-odbc-proto/`
- `crates/flex-odbc-server/`
- the bundle-root `Cargo.toml` (workspace manifest)

Rationale: Java/C# sidecar implementers do not have a Rust toolchain, and the
crates exist only so the Rust sample can build standalone. With the crates
removed, the root `Cargo.toml` is broken and must go too.

Keep `samples/rust-sample/` as reference source. Its `Cargo.toml` references
`../../crates/...` and workspace settings, so it is no longer standalone
buildable from the bundle; say so in the README (build it from the flex-odbc
repository instead).

### 2.2 Keep the samples

Keep `samples/java-sample/`, `samples/csharp-sample/`, and
`samples/rust-sample/` as reference source for other developers.

### 2.3 Add a debug host DLL (test-trust-roots build) and setup DLL

Include a debug build of the host DLL so an implementer can run **both** the
harness and direct ODBC tests without installing the MSI, writing HKLM, or
having admin rights:

- debug `flex_odbc.dll` built with the `test-trust-roots` feature (the same
  build that is currently shipped as `flex_odbc_test.dll`). One DLL then
  serves both roles:
  - harness `--dll` + `--sidecar` (the harness injects the minted CA through
    the test-trust-roots seam; the release `flex_odbc.dll` fails with
    `test trust seam absent`, and a plain debug build without the feature
    fails the same way);
  - direct ODBC tests (host-launched mode / HKCU test driver key via
    `FLEX_ODBC_ODBCINST_ROOT`), as used by `tests/odbc-it`.
- debug `flex_odbc_setup.dll`;
- `config/setup-schema.json` (the setup DLL's schema).

Suggested bundle names: `flex_odbc_debug.dll` and `flex_odbc_setup_debug.dll`
at the bundle root, so they cannot be confused with the release MSI DLLs. If
the original names are preferred, put them under a `debug/` subdirectory or
update the bundle's forbidden-entry check accordingly.

With the test-trust-roots debug host DLL in the bundle, `flex_odbc_test.dll`
is redundant and can be dropped (one debug host DLL instead of two). If you
prefer to ship a plain debug `flex_odbc.dll` (without `test-trust-roots`),
keep `flex_odbc_test.dll` as well for the harness.

Document the DLL roles in the bundle README:

| File | Role |
|---|---|
| `flex_odbc_debug.dll` (debug `flex_odbc.dll`, built with `test-trust-roots`) | Harness `--dll` + `--sidecar` runs and direct ODBC integration tests (host-launched mode, HKCU test driver key); no MSI install. |
| `flex_odbc_test.dll` (optional) | Only needed if the bundled debug host DLL is a plain debug build without `test-trust-roots`. |
| `flex_odbc_setup_debug.dll` (debug `flex_odbc_setup.dll`) + `config/setup-schema.json` | Setup/DSN testing. |
| Release MSI `flex_odbc.dll` | Production artifact for final validation (`--dm`, Power BI). Not bundled. |

### 2.4 Keep the rest of the bundle

Keep:

- `flex-odbc-test-harness.exe`
- `flex-odbc-mock-sidecar.exe`
- `test-data/` (including `test-data/expected/`)
- `proto/*.proto`
- `docs/developer/sidecar-guide.md`
- `samples/` (see 2.2)
- a short bundle `README.md` (see 3.1)

### 2.5 Include the DM proxy (recommended)

Include the prebuilt `dmproxy.dll` from `tools/dm-proxy` (plus a short usage
note or a pointer to `tools/dm-proxy/README.md`) so implementers testing
through the Windows ODBC Driver Manager (`--dm`, Power BI, Excel, pyodbc) can
see the DM-to-driver calls and return codes. It is dev-only and is not part of
the driver or MSI.

Our direct-FFI `tests/odbc-it` does not need it, but it is valuable for
Driver Manager-only failures (a call that works direct but differs through
`odbc32.dll`, or a diagnostic missing through the DM) and for final client
validation. Its README already shows the HKCU scratch driver key/DSN setup and
the `DMPROXY_TARGET_DLL` / `DMPROXY_LOG` environment variables; it logs raw
hex arguments only and never dereferences pointers, so connection strings and
passwords do not reach the log.

### 2.6 `scripts/build-dev-bundle.ps1` changes

- `Get-BundleRequiredEntries`: remove `Cargo.toml`,
  `crates/flex-odbc-proto/Cargo.toml`, `crates/flex-odbc-proto/build.rs`,
  `crates/flex-odbc-server/Cargo.toml`; add the debug host DLL (built with
  `test-trust-roots`), the debug setup DLL, and `config/setup-schema.json`
  under the chosen names; drop `flex_odbc_test.dll` if the single debug host
  DLL is used.
- `Get-BundleForbiddenEntries`: keep the release `flex_odbc.dll`,
  `flex_odbc_setup.dll`, and `setup-schema.json` out (or distinguish debug vs
  release by path/name).
- `Get-MissingBuildOutputs` / `Assert-BundleInputs` / `Copy-BundleInputs`:
  drop the `Cargo.toml` and `crates/` inputs and the root-manifest rewrite;
  add the debug host DLL (the `test-trust-roots` build), the debug setup DLL,
  `config/setup-schema.json`, and `dmproxy.dll`.
- Remove the workspace/crates validation in the bundle self-test
  (`Get-BundleWorkspaceManifest`, root `Cargo.toml` member checks, crate
  `build.rs` and path-dependency checks). Keep the proto/test-data/sample
  checks.
- `Get-BundleReadme`: rewrite per 3.1.
- Update the script's header comment, which currently says the bundle carries
  the workspace manifest and crates.

## 3. Requested documentation changes in flex-odbc

### 3.1 Bundle `README.md`

Keep a short bundle README (generated by `Get-BundleReadme`). Do not duplicate
`docs/developer/sidecar-guide.md`; use it as the contract link. Suggested
content:

- contents: harness, mock sidecar, debug host DLL (test-trust-roots build),
  debug setup DLL + `config/setup-schema.json`, `dmproxy.dll` (if included),
  `proto/`, `test-data/`, `docs/developer/sidecar-guide.md`, `samples/`
  (reference source);
- how to run the harness (`--dll <debug host DLL> --sidecar "<command>"`);
- why the harness needs the test-trust-roots build (the release
  `flex_odbc.dll` fails with `test trust seam absent`) and which DLL to use
  for direct ODBC tests (the same debug host DLL, no MSI install);
- DLL roles table (section 2.3);
- fixtures note (`test-data/` beside the executable or
  `FLEX_ODBC_TEST_DATA`);
- samples note: Java/C#/Rust samples are reference source; building the Rust
  sample needs the flex-odbc repository (no crates/workspace in the bundle);
- pointers: `docs/developer/sidecar-guide.md` for the contract; the flex-odbc
  repository for host source and additional docs (`odbc-support.md`,
  `conversion-matrix.md`, `grpc-deployment.md`, ADRs).

### 3.2 `docs/developer/sidecar-guide.md` (§11 Testing a sidecar)

Update the developer-bundle paragraph:

- the bundle ships the prebuilt harness, mock sidecar, a debug host DLL
  built with `test-trust-roots`, debug setup DLL + `config/setup-schema.json`,
  `dmproxy.dll` (if included), `proto/`, `test-data/`,
  `docs/developer/sidecar-guide.md`, and the Java/C#/Rust sample sources; it
  does not ship the Rust crates or workspace manifest;
- harness runs use the bundled debug host DLL (the test-trust-roots build);
  the release `flex_odbc.dll` fails with `test trust seam absent`;
- direct ODBC tests (without an MSI install) load the bundled debug host DLL
  and use host-launched mode (`SidecarLaunchExecutable` /
  `SidecarLaunchArgs`) with an isolated HKCU driver key via
  `FLEX_ODBC_ODBCINST_ROOT` (see 3.3);
- note that sidecar-specific `SQLGetTypeInfo` rows can differ from the host's
  18-row fallback, so implementers should capture `SQLGetTypeInfo`,
  `SQLDescribeCol`, `SQLColAttribute`, and `SQLGetData` with an ODBC-level
  test rather than assuming the harness's type-info expectations.

### 3.3 `docs/developer/grpc-deployment.md` (configuration / test seam)

Document the no-install test path:

- `FLEX_ODBC_ODBCINST_ROOT` names a registry path relative to `HKCU`; the
  host resolves the driver key under it instead of
  `HKLM\SOFTWARE\ODBC\ODBCINST.INI`;
- with host-launched mode (`SidecarLaunchExecutable` = `java.exe`,
  `SidecarLaunchArgs` = `-jar "<jar>"`, `ProtocolType=protobuf`,
  `SqlDialect=ansi`), no MSI install or HKLM write is needed;
- host 0.1.1 resolves the `flex-odbc` fallback key under that root; per-driver
  key resolution (`DRIVER={name}` / DSN `Driver=`) is ADR 0032 and a later
  host feature, so test tools should create the `flex-odbc` subkey under the
  isolated root until then.

### 3.4 Repository `README.md`

In "Testing a sidecar" / "Getting Started as an External SDK", describe the
updated developer bundle (debug host/setup DLLs for no-install ODBC testing,
samples as reference, no Rust crates/workspace) and point to the sidecar
guide's §11.

## 4. Verification / acceptance

- Zip listing has no `crates/` and no bundle-root `Cargo.toml`.
- Zip listing has `samples/java-sample/`, `samples/csharp-sample/`,
  `samples/rust-sample/` (reference source).
- Zip listing has the debug host DLL (built with `test-trust-roots`), the
  debug setup DLL, and `config/setup-schema.json` (under the chosen names),
  plus `dmproxy.dll` if included.
- `flex-odbc-test-harness.exe --dll <debug host DLL> --sidecar
  "flex-odbc-mock-sidecar.exe"` runs from the extracted bundle (the release
  `flex_odbc.dll` still fails with `test trust seam absent`).
- A direct ODBC test can load the bundled debug host DLL, set
  `FLEX_ODBC_ODBCINST_ROOT` to an HKCU root containing a `flex-odbc` driver
  key that launches a sidecar jar, and connect without an MSI install or
  admin rights.
- The bundle README and `docs/developer/sidecar-guide.md` §11 agree with the
  zip contents (no references to bundled crates or the workspace manifest).

## 5. Test harness changes for real drivers

The harness currently hardcodes the connection strings it uses:

- lifecycle: `DSN=mock;UID=user;PWD=secret;`
- queries: `DSN=queries;`
- parameters: `DSN=parameters;`
- replay: `DSN=replay;`

and the lifecycle test asserts that `SQLDriverConnect` echoes the input
byte-for-byte and that the mock report shows `PWD=***`. A real driver (for
example Trino) needs `Server`, `Port`, `Catalog`, `Schema`, and possibly
credentials in the connection string; `DSN=mock;...` has no `Server`, so the
connect fails with `08001`. The exact-echo and redaction assertions are
mock-specific and fail for a real driver that completes the connection string
or does not echo the password.

Requested changes:

1. **Configurable connection strings.** Accept a connection string (or its
   parts) per tier through CLI flags and/or environment variables, for example
   `--connection-string "<string>"` plus per-tier overrides
   (`--lifecycle-connection-string`, `--queries-connection-string`,
   `--parameters-connection-string`, `--replay-connection-string`), or
   `--uid`/`--pwd`/`--dsn-key KEY=VALUE` (repeatable). The harness can build a
   per-user DSN in an isolated HKCU root with `FLEX_ODBC_ODBCINI_ROOT` and
   connect with `DSN=<name>;`; this also makes the `SQLConnect` lifecycle step
   usable with a real DSN.
2. **Gate the mock-specific assertions.** Only require the exact
   connection-string echo and the `PWD=***` report line when the mock/report
   expectation is enabled; for real drivers assert `SQL_SUCCESS` and a
   non-empty completed connection string.
3. **Auth inputs.** Let the connection string carry credential keys
   (`UID`/`PWD`, `AccessToken`, etc.) or add `--auth` options so bearer,
   OAuth2, and certificate families can be exercised.
4. **Driver-specific baselines.** `--queries`/`--parameters` compare against
   SQL Server-captured baselines and `--replay` against SQL Server function
   baselines. Allow a `--baseline-dir`/`--expected` override or a capture mode
   so a Trino baseline can be recorded (`SQLGetTypeInfo`, `SQLDescribeCol`,
   query rows), and keep `--scenario`/`--case` selection for the applicable
   subset.
5. **Optional data seeding.** Add `--setup-sql <file>` (or document a seeding
   step) so the sample `customers`/`orders` tables can be created in the
   target database before `--queries`/`--parameters` run.
6. **Sidecar environment.** Optional `--sidecar-env KEY=VALUE` (repeatable)
   to pass configuration to the sidecar process (for example OAuth2 provider
   metadata or backend selection).

## 6. Local reference: changes already made in `flex-odbc-trino`

In our extracted `flex-odbc-dev/` copy we have already:

- removed `crates/` and the bundle-root `Cargo.toml`;
- rewritten `flex-odbc-dev/README.md` to the short orientation described in
  3.1 (no Rust crates/workspace section).

Our ODBC integration tool `tests/odbc-it` now goes through the Windows ODBC
Driver Manager (`odbc32.dll`) using a per-user HKCU DSN whose `Driver` value
is the full host DLL path. It resolves that host DLL in this order:
`flex-odbc-dev/flex_odbc.dll`, then `flex-odbc-dev/flex_odbc_test.dll`, then
`C:\Program Files\flex-odbc\flex_odbc.dll`. If the bundle ships the debug host
DLL as `flex_odbc_debug.dll`, we will add it to that order. The current
`flex_odbc_test.dll` is already the test-trust-roots debug build, which is why
`tests/odbc-it` works with the current bundle without an MSI install. Because
the tool uses the Driver Manager, it can also point the DSN's `Driver` value
at `dmproxy.dll` to log DM-to-driver calls.
