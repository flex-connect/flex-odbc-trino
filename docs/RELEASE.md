# Release checklist

Use this checklist for a `flex-odbc-trino-sidecar` release.

## 1. Version and metadata

- [ ] Bump the Maven version in `pom.xml` (currently `0.1.0-SNAPSHOT`).
- [ ] Update `DRIVER_VERSION` in `TrinoBackend` and any version string in
      `README.md` / `docs/PLAN.md` if the release version is reported.
- [ ] Confirm `THIRD_PARTY_NOTICES.md` lists the runtime and test dependencies
      at their shipped versions (Trino JDBC 484, gRPC, protobuf; H2 is still a
      temporary runtime dependency of the inherited H2 reference backend —
      remove it when that backend is deleted).
- [ ] Confirm no secrets, TLS material, tokens, or connection strings are
      committed.

## 2. Build and test

- [ ] JDK 17 + Maven: `mvn -B verify` is green (checkstyle, unit tests,
      fake-JDBC tests, shaded jar). If a live Trino is reachable, the
      `TrinoIntegrationTest` / `TrinoGrpcIntegrationTest` tests run; otherwise
      they skip.
- [ ] Run the live Trino integration tests explicitly against a supported
      Trino server (`TRINO_TEST_URL`, default `http://localhost:8081`):
      query types, paging, parameters/`describe_param`, catalog functions,
      `SQLGetTypeInfo`, `SQLGetInfo` advertisement, enumeration, batches,
      escapes, SQLSTATE/diagnostics, and connection cleanup.
- [ ] If auth containers are available, run the OAuth2, basic, bearer,
      Kerberos, and certificate auth checks from `docs/PLAN.md` §5 (unit tests
      cover metadata mapping and material loading; end-to-end container runs
      require the dedicated Trino auth configs).
- [ ] Verify the shaded jar starts and reports its implementation:
      `java -jar target/flex-odbc-trino-sidecar.jar --help` (or launch it with
      TLS flags) and check stderr only.
- [ ] Inspect the shaded jar: no test classes, no BouncyCastle, no
      `flex-odbc-dev` fixtures; the Trino JDBC driver service registration is
      merged.
- [ ] Smoke-test with the bundled host test DLL:
      `flex-odbc-dev/flex-odbc-test-harness.exe --dll flex-odbc-dev/flex_odbc_test.dll --sidecar "java -jar target/flex-odbc-trino-sidecar.jar"`
      once the harness supports configurable connection strings
      (`docs/FLEX_ODBC_DEV_BUNDLE_REQUIREMENTS.md` §5). Until then, use the
      JUnit gRPC/Trino integration tests as the sidecar smoke test.
- [ ] Through the ODBC Driver Manager (optional, when a debug host DLL and
      `dm-proxy` are available): run `tests/odbc-it` and capture `SQLGetInfo`,
      `SQLGetTypeInfo`, `SQLDescribeCol`, `SQLColAttribute`, `SQLGetData`,
      `SQLTables`, and `SQLColumns`.

## 3. Registration and packaging

- [ ] Build the jar: `mvn -B package -DskipTests` →
      `target/flex-odbc-trino-sidecar.jar`.
- [ ] Dry-run `scripts/register-driver.ps1`; confirm the planned
      `flex-odbc-trino` key uses the same installed `flex_odbc.dll` and does
      not overwrite the existing `flex-odbc` key. Apply with elevation only
      when intended (`-Apply`; host 0.1.1 needs `-DriverName flex-odbc` or an
      isolated `FLEX_ODBC_ODBCINST_ROOT` for per-driver key resolution).
- [ ] Confirm `SqlDialect=ansi` is in the driver key.
- [ ] Record SHA-256 checksums for the jar and any packaged artifacts.
- [ ] Tag the release commit and publish release notes (implemented phases,
      known limitations from `docs/OPEN_QUESTIONS.md`, supported Trino
      versions).

## 4. Post-release validation

- [ ] Connect from a real ODBC client (pyodbc or Power BI Desktop) with a DSN
      using the registered driver key: query, catalog browsing, and error
      diagnostics.
- [ ] Verify logs contain no connection strings, passwords, tokens, key
      bytes, or PEM contents.
