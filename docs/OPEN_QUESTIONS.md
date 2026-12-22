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

3. **OAuth2 configuration contract (resolved 2026-12-22; see
   `docs/OAUTH2.md`).** The host stays on generic IdP-direct flows
   (authorization code, client credentials, device code) and refreshes at the
   IdP token endpoint; the sidecar returns IdP metadata and never maps Trino's
   `x_redirect_server`/`x_token_server` to IdP endpoints. Baseline sidecar
   config is `oauth2.issuer` (or `oauth2.discovery_url`) plus
   `oauth2.client_id`; the host performs OIDC discovery. Optional 401-challenge
   discovery (`oauth2.discover=true`) fills `token_endpoint` and
   `default_scope` on Trino 484+ and `authorization_endpoint` via the
   `x_redirect_server` 303 `Location`. `oauth2.client_id` is the host's own
   client registration and is not discoverable; `OAuth2ClientSecret` stays
   host-side. The sidecar-level `oauth2.*` keys keep the OAuth2/OIDC standard
   snake_case names (`oauth2.issuer`, `oauth2.discovery_url`,
   `oauth2.authorization_endpoint`, `oauth2.token_endpoint`,
   `oauth2.device_authorization_endpoint`, `oauth2.redirect_uri`,
   `oauth2.client_id`, `oauth2.scope`, `oauth2.flows`, `oauth2.default_flow`,
   `oauth2.client_auth`, `oauth2.http_timeout_ms`,
   `oauth2.interactive_timeout_ms`, plus `oauth2.discover`); the Trino JDBC
   names `oauth2ClientId`, `oauth2Scope`, and `oauth2TokenEndpoint` override
   the corresponding `oauth2.*` values. The `FLEX_ODBC_TRINO_OAUTH2_*`
   environment variables are removed. `oauth2ClientId`/`oauth2.client_id` is
   required when OAuth2 is enabled; an invalid configuration fails closed
   (OAuth2 omitted, warning on stderr). `OAuth2Provider.token_response_fields`
   is still not exposed. Remaining OAuth2 decisions are listed in
   `docs/OAUTH2.md` §9 (discovery default, `required = OAUTH2`, mid-query
   refresh, client credentials without a refresh token, multi-server config,
   device code).

4. **Harness/simulator connection strings.** The prebuilt harness and the
   Power BI simulator use fixed `DSN=replay`/`queries`/`parameters` strings
   with no `Server`. The sidecar now falls back to
   `FLEX_ODBC_TRINO_DEFAULT_CONNECTION` when the connection string has no
   `Server` (application keys win; a connection string with its own `Server`
   ignores the fallback). This lets the Power BI simulator run against Trino
   without harness changes. Confirm the env var name/behavior is acceptable,
   or whether the harness should still gain configurable connection strings.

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

11. **Power BI Desktop validation.** The client-simulator fixtures pass
    (`power-bi-import` and `power-bi-direct-query` with 0 DIFF;
    `power-bi-direct-query-catalog` has 13 DIFFs because the SQL Server capture
    expects PK/FK rows while Trino exposes none). Real Power BI Desktop
    validation still needs a desktop machine.

12. **Host-driven OAuth2 end-to-end.** The sidecar advertises valid
    `OAuth2Provider` metadata and accepts `OAuth2Auth.access_token` against a
    Keycloak-backed Trino JWT container. The local Keycloak stack is HTTP,
    while the host requires HTTPS provider endpoints and trusts the Windows
    system store; full host-driven OAuth2 acquisition needs an HTTPS IdP (or a
    trusted test CA in the Windows store). Is HTTPS Keycloak with an imported
    test CA the preferred next step?

13. **`SQLGetInfo(SQL_USER_NAME)` forwarding.** The sidecar now answers
    InfoType 47 by querying `SELECT current_user`, so a JWT user-login token
    reports the token's `preferred_username` (for example `user`). Host 0.1.1
    does not forward InfoType 47 to the sidecar: `info::get_info` only forwards
    `SQL_DBMS_NAME`/`SQL_DBMS_VER` and otherwise returns the defined-format
    default (empty string) unless the driver key overrides it or hello
    advertises a static value. Should the host forward `SQL_USER_NAME` to the
    sidecar (connection-scoped, like `SQL_TXN_CAPABLE`), or should the sidecar
    advertise a static value? Dynamic forwarding is required for the
    authenticated Trino user.
