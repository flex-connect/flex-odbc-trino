# OAuth2 design: host-driven IdP flows and Trino 401 challenge discovery

Status: **decision recorded** (2026-12-22). This document is the reference for
how the Trino sidecar and the generic flex-odbc host split OAuth2 work, what
the sidecar may discover from Trino's 401 challenge, and why Trino's own
brokered browser flow is not used. Implementation of the refresh path and the
optional challenge discovery is still pending; the current sidecar advertises
`supports_auth_refresh=false` and reads OAuth2 metadata only from `--config`.

## 1. Decision summary

1. **The host stays on its generic IdP-direct OAuth2 model.** The host reads
   `AuthConfigResponse.oauth2` (`OAuth2Provider`), runs the flow itself
   against the IdP (authorization code with loopback redirect + PKCE, device
   code, or client credentials), obtains the IdP `access_token` and
   `refresh_token`, sends `OAuth2Auth.access_token` to the sidecar, and
   refreshes at the IdP token endpoint using the refresh token.
2. **The sidecar returns IdP metadata, never Trino's brokered endpoints.**
   `OAuth2Provider.authorization_endpoint` and `token_endpoint` must be the
   IdP's endpoints. `x_redirect_server` and `x_token_server` are Trino's own
   endpoints and must never be mapped to `authorization_endpoint` or
   `token_endpoint`.
3. **Trino's brokered browser flow is not used.** It returns a Trino-issued
   token (raw IdP token only when `refresh-tokens=false`; otherwise an opaque
   JWE `TokenPair`), which breaks the host's generic refresh model. See §7.
4. **Baseline configuration is explicit issuer + client id.** The simplest
   robust configuration is `oauth2.issuer` (or `oauth2.discovery_url`) plus
   `oauth2.client_id`; the host performs standard OIDC discovery. This works
   on all Trino versions, needs no sidecar probe, and has no trust issue.
5. **401 challenge discovery is an optional convenience.** With
   `oauth2.discover=true` (or when only `oauth2.client_id` is configured), the
   sidecar may probe Trino's 401 `WWW-Authenticate` challenge to fill
   `token_endpoint` and `default_scope` (Trino 484+) and
   `authorization_endpoint` (via the `x_redirect_server` 303 `Location`). It
   is opt-in because it adds a probe, a Trino 484+ dependency for
   `token_endpoint`/`scope`, and a trust decision for the host's client
   secret.
6. **`oauth2.client_id` is not discoverable.** It is the host's own client
   registration with the IdP (loopback redirect URI), not Trino's server-side
   client (registered for `https://<trino>/oauth2/callback`). It must stay in
   sidecar config; `OAuth2ClientSecret` stays host-side.
7. **Refresh is host-driven and applied by reconnecting the JDBC
   connection.** Trino JDBC 484 has no public API to update the access token
   on an existing connection. The sidecar's `refreshAuth` reconnects with the
   new `accessToken`; a query interrupted mid-flight fails with a clear
   SQLSTATE rather than being silently re-executed.

## 2. Trino 401 challenge facts

Trino PR #29850 ("Add OAuth2 client credentials flow to JDBC and CLI") was
closed as stale and superseded by PR #30429, merged 2026-10-09 and released
in **Trino 484** (2026-10-16). The server-side change in
`OAuth2Authenticator.needAuthentication` is:

```java
format("Bearer x_redirect_server=\"%s\", x_token_server=\"%s\", x_token_endpoint=\"%s\", scope=\"%s\"",
       initiateUri, tokenUri, serverConfigProvider.get().tokenUrl(), scopes)
```

| Challenge field | Value | Usable by the host? |
|---|---|---|
| `x_redirect_server` | Trino `/oauth2/token/initiate/<hash>` | No — Trino's brokered flow only |
| `x_token_server` | Trino `/oauth2/token/<uuid>` | No — Trino's brokered flow only |
| `x_token_endpoint` | IdP token URL (`OAuth2ServerConfigProvider.get().tokenUrl()`) | **Yes** → `token_endpoint` (Trino 484+) |
| `scope` | Trino's configured scopes (`http-server.authentication.oauth2.scopes`, default `openid`) | **Yes** → `default_scope` (Trino 484+) |

- Trino **483 and earlier** emit only `x_redirect_server` and `x_token_server`.
- A GET to `x_redirect_server` (no redirect following) returns a 303 whose
  `Location` is the IdP authorization URL
  (`...?response_type=code&client_id=<Trino's client_id>&scope=...&redirect_uri=https://<trino>/oauth2/callback&state=...`).
  The base URL (scheme + host + path, no query) is the IdP
  `authorization_endpoint`. The `client_id` in that URL is Trino's server-side
  client and is **not** usable by the host (different redirect URI).
- The challenge does not expose `issuer`, `authorization_endpoint`,
  `device_authorization_endpoint`, `client_id`, `client_auth`, `flows`,
  `redirect_uri`, or `token_response_fields`.

## 3. Trino token types and why the host never sees the composite token

Trino's token server (`x_token_server`) returns
`tokenPairSerializer.serialize(...)`:

- `http-server.authentication.oauth2.refresh-tokens=false` (default):
  `ACCESS_TOKEN_ONLY_SERIALIZER` returns the **raw IdP access token**.
- `refresh-tokens=true`: `JweTokenSerializer` returns an **opaque JWE
  `TokenPair`** (access token + refresh token + expiry) created by Trino.

Trino accepts raw IdP access tokens as Bearer in both modes:
`ACCESS_TOKEN_ONLY_SERIALIZER.deserialize` wraps any token, and
`JweTokenSerializer.deserialize` catches `ParseException` and falls back to
`TokenPair.withAccessToken(token)`. Trino then validates the IdP token via
userinfo/introspection.

In the host-driven IdP-direct flow the host talks to the IdP directly and
receives the real IdP `access_token` and `refresh_token`. The composite token
is never returned to the host, so the host cannot mistake it for an IdP token
or try to refresh it at the wrong endpoint.

## 4. Configuration

### 4.1 Baseline (recommended default)

Sidecar `--config`:

```properties
oauth2.issuer=https://idp.example.com/realms/trino
oauth2.client_id=flex-odbc-host
```

The host performs OIDC discovery at
`<issuer>/.well-known/openid-configuration` to obtain
`authorization_endpoint`, `token_endpoint`, and
`device_authorization_endpoint`. `oauth2.discovery_url` may replace
`oauth2.issuer` when the discovery document is not at the issuer-derived URL.

| Flow | Sidecar config | Host-side |
|---|---|---|
| Authorization code (public, PKCE) | `oauth2.issuer`, `oauth2.client_id` | no secret |
| Authorization code (confidential) | `oauth2.issuer`, `oauth2.client_id` | `OAuth2ClientSecret=<secret>` |
| Client credentials | `oauth2.issuer`, `oauth2.client_id`, `oauth2.default_flow=client_credentials` | `OAuth2ClientSecret=<secret>` |
| Device code (low priority) | `oauth2.issuer`, `oauth2.client_id`, `oauth2.default_flow=device_code` | no secret (host forbids it) |

Optional overrides:

- `oauth2.scope` — the host client's allowed scopes may differ from Trino's
  server-side scopes (for example `offline_access` for refresh tokens).
- `oauth2.client_auth=post` — default is BASIC (`client_secret_basic`); set
  `post` when the IdP requires `client_secret_post`.
- `oauth2.redirect_uri` — fixed loopback URI when the IdP does not accept an
  ephemeral port; default is `http://127.0.0.1:<ephemeral>/callback`.
- `oauth2.flows`, `oauth2.http_timeout_ms`, `oauth2.interactive_timeout_ms`.
- `oauth2.token_endpoint`, `oauth2.authorization_endpoint`,
  `oauth2.device_authorization_endpoint` — explicit endpoints; when
  `oauth2.token_endpoint` is set it also pins the endpoint against a
  challenge naming a different one.

Host-side keys (`OAuth2ClientSecret`, `OAuth2AccessToken`,
`OAuth2RefreshToken`, `OAuth2Proxy`) stay host-side and never cross the wire.
Sidecar-owned keys (`OAuth2Flow`, `OAuth2ClientId`, `OAuth2Scope`,
`OAuth2TokenEndpoint`, etc.) are rejected by the host with `IM001` by
presence.

The sidecar may set `AuthConfigResponse.required = AUTH_METHOD_OAUTH2` when
OAuth2 is enabled so the host selects OAuth2 for connections with no auth
key; the host consults `required` only when the application supplied no
family key. This avoids a dummy `OAuth2ClientSecret=` key for public clients.
An explicit `UID`/`PWD` still selects Basic.

### 4.2 Optional 401 challenge discovery

```properties
oauth2.client_id=flex-odbc-host
oauth2.discover=true
```

When enabled, the sidecar probes Trino during `auth_config`:

1. Parse the Server URL and TLS/proxy settings from the redacted
   `AuthConfigRequest.connection_string` (the sidecar's `RequestRouter`
   currently ignores this field and must pass it to `authConfig`).
2. Send an unauthenticated request to an authenticated Trino endpoint (for
   example `GET /v1/statement`) with redirects disabled, using the same TLS
   settings as the JDBC connection (`SSL`, `SSLVerification`, trust store,
   hostname verification, proxy).
3. Parse the 401 `WWW-Authenticate: Bearer` challenge:
   - `x_token_endpoint` → `token_endpoint` (Trino 484+)
   - `scope` → `default_scope` (Trino 484+)
   - `x_redirect_server` → GET without following redirects → 303 `Location`
     → base URL (no query) → `authorization_endpoint`
4. Validate `https`, no userinfo, no fragment. If `oauth2.token_endpoint` is
   configured, reject a challenge naming a different endpoint (pinning, like
   Trino JDBC's `oauth2TokenEndpoint`).
5. Cache per server URL + TLS config with a TTL (for example 5 minutes) and
   single-flight; do not probe on every `auth_config`.
6. Fail closed: if the challenge is not a Bearer OAuth2 challenge or the
   probe fails, omit `OAUTH2` from `methods` unless explicit config forms a
   valid provider.

Discovery reduces the sidecar config to `oauth2.client_id` on Trino 484+.
On Trino < 484, `token_endpoint`/`scope` still need `oauth2.token_endpoint`/
`oauth2.scope` or `oauth2.issuer`/`oauth2.discovery_url`;
`authorization_endpoint` probing still works.

## 5. Refresh

The host's refresh trigger is `sql_state == "28000"` (`is_refresh_trigger`).
The sidecar maps Trino's "Authentication failed" to `28000` via
`TrinoSqlStates.mapMessage`. The host then refreshes at the IdP
`token_endpoint` with `grant_type=refresh_token`, sends `RefreshAuthRequest`,
and retries the failed request once.

Sidecar requirements:

- Advertise `supports_auth_refresh=true` (currently `false` in
  `TrinoBackend`).
- Implement `refreshAuth(connectionId, OAuth2Auth)`:
  - Validate the new token (non-empty, `Bearer`).
  - **Reconnect** the JDBC connection with the new `accessToken`: store the
    `TrinoConnectionString.Config` (url + properties + cleanup) in
    `ConnectionState`, copy the properties, set `accessToken`, close the old
    connection, open the new one, and re-apply catalog/schema/session
    user/roles/session properties.
  - **Mid-query refresh:** fail the interrupted query with a clear SQLSTATE
    (for example `HY008` "query interrupted by OAuth2 token refresh") rather
    than silently re-executing; re-execution is unsafe for side-effecting or
    non-deterministic queries. Queries that fail at start (`execute`/
    `exec_direct`) retry cleanly on the new connection; `fetch` on an active
    cursor fails and the user re-runs.
  - Return `28000` if the new token is rejected by Trino; `08001`/`08S01` for
    transport failures.

Trino JDBC 484 has no public API to update the access token on an existing
connection (`TrinoConnection` has no token setter; `HttpClientFactory` bakes
`accessToken` into an internal OkHttp `KnownToken`/`ExternalAuthenticator`).
Trino JDBC's own `x_token_server` refresh only works for Trino-issued tokens
with a refresh token, not raw IdP tokens: for a raw token Trino returns the
full challenge with `x_redirect_server`, and `ExternalAuthenticator` returns
null, surfacing 401. Reconnect is therefore the practical path.

**Client credentials gap:** the host's `refresh_oauth2` only runs the refresh
grant; it never re-runs the client credentials grant. If the IdP does not
issue a refresh token for client credentials, mid-session refresh fails with
"no refresh token is available". Options: (a) the IdP issues a refresh token,
(b) extend the host to re-run the client credentials grant on 401
(non-interactive), or (c) accept reconnect on expiry.

## 6. Trino < 484, non-OAuth2, and probe failure

- Explicit config wins and skips probing.
- Trino < 484: the challenge lacks `x_token_endpoint`/`scope`;
  `authorization_endpoint` probing still works, but `token_endpoint`/`scope`
  need `oauth2.token_endpoint`/`oauth2.scope` or
  `oauth2.issuer`/`oauth2.discovery_url`.
- Non-OAuth2 Trino: the challenge is not a Bearer OAuth2 challenge; omit
  `OAUTH2` unless explicitly configured.
- Probe failure/timeout: fall back to configured metadata if valid;
  otherwise fail closed. Do not fail the connection for non-OAuth2 auth.

## 7. Why not Trino's brokered flow

Trino JDBC's `externalAuthentication` flow (`ExternalAuthenticator` reads
only `x_redirect_server` and `x_token_server`; the browser opens
`x_redirect_server`; the client polls `x_token_server`) is incompatible with
the generic host:

- The token returned by `x_token_server` is the raw IdP token only when
  `refresh-tokens=false`; otherwise it is an opaque JWE `TokenPair` with no
  IdP refresh token exposed to the client.
- The host would treat that opaque token as an IdP access token and POST
  `grant_type=refresh_token` to Trino's `x_token_server`, which is a GET poll
  endpoint, not an RFC 6749 token endpoint.
- Trino's token server response is `{"token": "..."}` — no `token_type`,
  `expires_in`, or `refresh_token`. The host's token parser requires
  `token_type` = Bearer.
- `OAuth2Provider` has no fields for `x_redirect_server`/`x_token_server`,
  and the host's `validate()` requires `default_client_id` for every flow.
- Trino JDBC 484 has no public token-update API; transparent mid-query
  refresh is only possible through Trino's brokered flow, which conflicts
  with the generic host model.

## 8. Security and trust

- The host sends its client secret to the advertised `token_endpoint`; a
  compromised Trino server could redirect it. Require `https`, no
  userinfo/fragment, and a valid host.
- Make discovery opt-in (`oauth2.discover=true`) or at least prefer a
  configured `oauth2.token_endpoint` and reject a challenge naming a
  different endpoint (pinning).
- The sidecar never sends credentials during discovery; the probe must not
  follow redirects.
- The probe must honor the connection's TLS settings and proxy settings.
- Never log tokens, secrets, or the connection string.

## 9. Open questions

1. **Baseline vs. discovery default:** keep `oauth2.issuer` +
   `oauth2.client_id` as the baseline with opt-in `oauth2.discover=true`, or
   make discovery default-on when only `oauth2.client_id` is set (one key,
   Trino 484+)? Recommendation: baseline + opt-in.
2. **`required = OAUTH2`:** should the sidecar set
   `AuthConfigResponse.required = AUTH_METHOD_OAUTH2` when OAuth2 is enabled
   so no dummy host-side OAuth2 key is needed to select OAuth2?
3. **Mid-query refresh:** accept interruption (fail the query with a clear
   SQLSTATE) or invest in re-execution/skip? Recommendation: fail with a
   clear SQLSTATE.
4. **Client credentials without a refresh token:** extend the host to re-run
   the client credentials grant on 401, or require the IdP to issue a refresh
   token?
5. **Multi-server sidecar:** `oauth2.client_id` is process-wide in
   `--config`; multiple Trino clusters with different IdPs/clients need
   per-server config or another mechanism.
6. **`token_response_fields`:** the sidecar does not expose it yet
   (`docs/OPEN_QUESTIONS.md` item 3); some IdPs use non-RFC 6749 field names.
7. **Device code:** require `oauth2.issuer`/`oauth2.discovery_url` or
   `oauth2.device_authorization_endpoint` (the challenge does not expose the
   device endpoint).

## 10. References

- Trino PR #29850 (closed stale): https://github.com/trinodb/trino/pull/29850
- Trino PR #30429 (merged, Trino 484):
  https://github.com/trinodb/trino/pull/30429
- Trino `OAuth2Authenticator`, `OAuth2Service`, `NimbusOAuth2Client`,
  `TokenPairSerializer`, `JweTokenSerializer`, `OAuth2TokenExchangeResource`.
- Trino JDBC `ExternalAuthenticator`, `ExternalAuthentication`,
  `HttpTokenPoller`, `HttpClientFactory`, `ClientCredentialsAuthenticator`.
- Host: `../flex-odbc/sdk/src/oauth/config.rs`, `discovery.rs`,
  `interactive.rs`, `token.rs`, `cache.rs`,
  `sdk/src/odbc/auth/oauth_flow.rs`, `sdk/src/odbc/auth/infer.rs`.
- Sidecar: `TrinoOAuth2Config`, `TrinoBackend.authConfig`/`refreshAuth`,
  `TrinoConnectionString`, `TrinoSqlStates`, `RequestRouter`.
