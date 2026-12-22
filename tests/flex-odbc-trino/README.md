# flex-odbc-trino test stack

Local containers used to exercise the sidecar's authentication mapping and
the Power BI simulator. All services are defined in `docker-compose.yml`
(Compose project `flex-odbc-trino`).

| Container | Host port | Auth | Notes |
|---|---|---|---|
| `flex-odbc-trino-anon` | 8081 | none | Anonymous Trino with catalogs `flex_odbc_test` (schema `dbo`), `memory`, `tpch`, and `tpcds`; used by the Power BI simulator and the default live integration tests |
| `flex-odbc-trino-keycloak` | 8180 | IdP | Keycloak 26 realm `trino` over HTTPS (`https://localhost:8180`, test CA); client `flex-odbc-trino` (secret `trino-test-secret`) and public client `flex-odbc-trino-public`; user `user` / `password` (email `user@example.com`) |
| `flex-odbc-trino-basic` | 8443 | `PASSWORD` | File password authenticator (`user` / `password`, PBKDF2); catalogs `flex_odbc_test`, `memory`, `tpch`, `tpcds` |
| `flex-odbc-trino-jwt` | 8444 | `JWT,OAUTH2` | Validates Keycloak bearer tokens (JWKS from the container network over HTTPS), issuer `https://localhost:8180/realms/trino`, principal `preferred_username`; Web UI uses OAuth2 login via Keycloak (`https://localhost:8444/ui/`); catalogs `flex_odbc_test`, `memory`, `tpch`, `tpcds` |
| `flex-odbc-trino-cert` | 8445 | `CERTIFICATE` | Client certificate signed by the generated test CA; user mapping `CN=(.*)`; catalogs `flex_odbc_test`, `memory`, `tpch`, `tpcds` |

All TLS containers, including Keycloak, use the generated test CA and server
certificate for `localhost`/`127.0.0.1` and static container IPs
`172.30.0.10-13`. Keycloak serves HTTPS only (`--http-enabled=false`) and pins
its issuer and advertised endpoints to `https://localhost:8180` with
`KC_HOSTNAME`; `trino-jwt` reaches it over the container network at
`https://172.30.0.10:8443` and trusts the test CA through
`JAVA_TOOL_OPTIONS` in `docker-compose.yml`.

Clients that call Keycloak must trust the generated test CA
(`generated/certs/ca.pem`): the Windows trust store for Power BI Desktop and
the flex-odbc host OAuth2 engine (rustls-native-certs uses the system store),
the JVM trust store for Trino (already set in compose), and `get-token.sh`
(which uses `ca.pem` directly).

## Generate material and start

```bash
bash tests/flex-odbc-trino/setup.sh
docker compose -f tests/flex-odbc-trino/docker-compose.yml up -d
# Keycloak imports the realm on first start; wait for its discovery endpoint:
curl -s --cacert tests/flex-odbc-trino/generated/certs/ca.pem https://localhost:8180/realms/trino/.well-known/openid-configuration
# If trino-jwt started before Keycloak was ready, restart it:
docker compose -f tests/flex-odbc-trino/docker-compose.yml up -d --force-recreate trino-jwt
# Seed the anonymous Trino fixture catalog (flex_odbc_test.dbo):
bash tests/flex-odbc-trino/seed-fixtures.sh
```

Generated certificates, `passwords.db`, and `client.p12` stay under
`tests/flex-odbc-trino/generated/` (gitignored). Test-only credentials appear
in the compose files and JUnit tests; they are not deployment secrets.

## Keycloak web login for the JWT container

The `trino-jwt` container accepts both bearer JWTs and OAuth2 web login:
`http-server.authentication.type=JWT,OAUTH2` and
`web-ui.authentication.type=OAUTH2`. Opening `https://localhost:8444/ui/`
redirects to Keycloak; log in as `user` / `password` (email
`user@example.com`). The OAuth2 client is `flex-odbc-trino` with secret
`trino-test-secret`; the redirect URI is
`https://localhost:8444/oauth2/callback`.

For API/ODBC clients, the Keycloak authorization-code flow using the public
client `flex-odbc-trino-public` (PKCE S256) yields an access token with
`preferred_username=user`; Trino's JWT authenticator extracts that principal,
so `SELECT current_user` returns `user`. The public client's `redirectUris`
also include the Power BI custom-connector redirect URI
`https://oauth.powerbi.com/views/oauthredirect.html`, so the FlexConnect
Power BI connector's `keycloak-dev` profile can complete the browser login.

Use the helper to open the Keycloak login page and capture the tokens:

```bash
bash tests/flex-odbc-trino/get-token.sh
```

The script prints the token response JSON (access token, refresh token, ID
token). Use the access token with the JWT container:

```text
Server=localhost;Port=8444;UID=user;AccessToken=<access_token>;SSL=true;SSLTrustStorePath=...\truststore.p12;SSLTrustStorePassword=changeit;SSLTrustStoreType=PKCS12
```

`UID` is the Trino JDBC user property; Trino's JWT authenticator takes the
effective user from the token's `preferred_username` claim. `SELECT
current_user` returns `user` for a user-login token and
`service-account-flex-odbc-trino` for a client-credentials token. The sidecar
answers `SQLGetInfo(SQL_USER_NAME)` from `SELECT current_user`, but host 0.1.1
does not forward InfoType 47 to the sidecar and returns an empty string; see
`docs/OPEN_QUESTIONS.md` question 13.

## Tests

`TrinoAuthIntegrationTest` connects through the sidecar to each auth container
and is skipped when the stack is not running:

```powershell
mvn -B test -Dtest=TrinoAuthIntegrationTest
```

The live Trino integration tests default to the anonymous container on port
8081 (`TRINO_TEST_URL` overrides):

```powershell
mvn -B test -Dtest=TrinoIntegrationTest,TrinoGrpcIntegrationTest
```

## Power BI simulator

From the sibling `flex-odbc` checkout (the simulator needs its linked library
and fixtures; the sidecar reads `FLEX_ODBC_TRINO_DEFAULT_CONNECTION` because
the simulator connects with `DSN=replay;`):

```bash
export FLEX_ODBC_TRINO_DEFAULT_CONNECTION="Server=localhost;Port=8081;Catalog=flex_odbc_test;Schema=dbo;UID=test"
for scenario in power-bi-import power-bi-direct-query power-bi-direct-query-catalog; do
  ./target/debug/client-simulator.exe replay --scenario "$scenario" \
    --manifest tools/client-simulator/power-bi/scenarios.json \
    --direct --library \
    --sidecar "java -jar C:/Users/xsgao/repos/flex-connect/flex-odbc-trino/target/flex-odbc-trino-sidecar.jar"
done
```

Expected against Trino 483: `power-bi-import` and `power-bi-direct-query` pass
with zero DIFF; `power-bi-direct-query-catalog` has 13 DIFFs because the
SQL Server capture expects primary/foreign-key rows while Trino exposes no
PK/FK metadata (the sidecar intentionally returns empty PK/FK result sets).
