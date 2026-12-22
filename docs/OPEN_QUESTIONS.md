# Open questions for the user

Running list of decisions taken provisionally while the user is away; each
can be changed tomorrow without large rework.

1. **Certificate store source (`StoreCertificate`).** `FileCertificate`
   (PKCS#12, PEM chain + key, encrypted PKCS#8) is implemented and the sidecar
   advertises `supports_certificate_auth=true`. `StoreCertificate` (Windows
   `CurrentUser\My` / `LocalMachine\My` thumbprint) returns `IM001` because
   Trino JDBC only accepts a keystore file and the Windows CNG store is meant
   to keep keys non-exportable. Should we (a) keep advertising certificate auth
   with the file source only and document the store gap, (b) unadvertise
   certificate auth until a store path exists, or (c) implement store export
   via `certutil`/exportable-key fallback?

2. **Integrated auth semantics.** Plan §3.5 maps `IntegratedAuth` to Trino
   JDBC Kerberos properties from the connection string
   (`KerberosRemoteServiceName` required, `SSL=true` required/defaulted).
   `IntegratedAuth.allow_ui` is ignored (no SSPI prompt; JGSS/Kerberos uses the
   ambient ticket cache/keytab). Confirm this is the intended Trino
   interpretation rather than ADR 0011's Windows SSPI behavior.

3. **OAuth2 environment contract.** Provider metadata is configured through
   `FLEX_ODBC_TRINO_OAUTH2_*` (`ISSUER`, `CLIENT_ID`, `SCOPE`, `DISCOVERY_URL`,
   `AUTHORIZATION_ENDPOINT`, `TOKEN_ENDPOINT`, `DEVICE_AUTHORIZATION_ENDPOINT`,
   `REDIRECT_URI`, `FLOWS`, `DEFAULT_FLOW`, `CLIENT_AUTH`, `HTTP_TIMEOUT_MS`,
   `INTERACTIVE_TIMEOUT_MS`). `CLIENT_ID` is required when OAuth2 is enabled;
   an invalid configuration fails closed (OAuth2 omitted, warning on stderr).
   Confirm the variable names and whether token-response field-name overrides
   are needed.

4. **Harness connection strings.** The prebuilt harness pins
   `FLEX_ODBC_ODBCINI_ROOT` to an empty scratch root and uses fixed
   `DSN=replay`/`queries`/`parameters` strings with no `Server`; it cannot
   connect to Trino until the configurable-connection-string harness change
   (`docs/FLEX_ODBC_DEV_BUNDLE_REQUIREMENTS.md` §5) lands. We are not adding a
   sidecar default-server fallback. Confirm that is the right call.

5. **Static cursor / bookmarks / `SQLSetPos`.** Implemented: bounded in-memory
   snapshot with `supports_static_cursor=true` and `supports_bookmarks=true`
   (bounded by `row_limit` or 100,000 rows); `supports_set_pos` stays false
   because Trino is read-only. Confirm the 100,000-row bound is acceptable or
   should be configurable.

6. **Privilege catalogs.** `SQLTablePrivileges` now queries
   `<catalog>.information_schema.table_privileges` (current catalog when none
   is given). `SQLColumnPrivileges` still returns an empty result set because
   Trino 483 has no `column_privileges` relation. Confirm that is sufficient
   or whether newer Trino versions should be probed.

7. **Encrypted PEM formats.** Encrypted PKCS#8 with PBEWithSHA1AndDESede is
   tested; PBES2/AES encrypted PKCS#8 produced by OpenSSL 3 is not yet covered
   by a test (PKCS#12 is the recommended container for encrypted material).
   Is PBES2 PEM support required?

8. **Catalog `row_count` while streaming.** Catalog replies report `first_row`
   always and `row_count` 0 (unknown) on intermediate pages, exact on the
   final page. Confirm this is acceptable versus materializing the whole
   catalog to know the total up front.

9. **Inherited H2 reference backend.** `H2Backend`, `WireBackend`, the
   fixture catalogs, `data/`, the H2 dependency, and the sample-specific H2
   tests are still present as a temporary test-only fixture, so the shaded
   jar still bundles H2. Should Phase 4 delete them now (larger test/refactor
   change) or keep them until after Power BI validation?

10. **Release version.** `pom.xml` is still `0.1.0-SNAPSHOT` and the sidecar
    reports `0.1.0`. What version should the first release use (and should the
    sidecar's reported `DRIVER_VERSION` match it)?

11. **Power BI Desktop validation.** Not runnable in this environment. Once
    available, validate Import and DirectQuery against a real Trino catalog
    and record any catalog/type-info gaps.
