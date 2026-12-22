# Trino auth test stack

Local containers used to exercise the sidecar's authentication mapping and
the Power BI simulator.

| Container | Host port | Auth | Notes |
|---|---|---|---|
| `trino-flex` | 8081 | none | Dedicated anonymous Trino with catalog `flex_odbc_test` (schema `dbo`); used by the Power BI simulator |
| `flex-trino-keycloak` | 8180 | IdP | Keycloak 26 realm `trino`; client `flex-odbc-trino` (secret `trino-test-secret`) and public client `flex-odbc-trino-public`; user `alice` / `alice-password` |
| `flex-trino-basic` | 8443 | `PASSWORD` | File password authenticator (`alice` / `alice-password`, PBKDF2) |
| `flex-trino-jwt` | 8444 | `JWT` | Validates Keycloak tokens (JWKS from the container network), issuer `http://localhost:8180/realms/trino`, principal `preferred_username` |
| `flex-trino-cert` | 8445 | `CERTIFICATE` | Client certificate signed by the generated test CA; user mapping `CN=(.*)` |

All TLS containers use the generated test CA and server certificate for
`localhost`/`127.0.0.1` and static container IPs `172.30.0.10-13`.

## Generate material and start

```bash
bash tests/trino-auth/setup.sh
docker compose -f tests/trino-auth/docker-compose.yml up -d
# Keycloak imports the realm on first start; wait for its discovery endpoint:
curl -s http://localhost:8180/realms/trino/.well-known/openid-configuration
# If trino-jwt started before Keycloak was ready, restart it:
docker compose -f tests/trino-auth/docker-compose.yml up -d --force-recreate trino-jwt
```

Generated certificates, `passwords.db`, and `client.p12` stay under
`tests/trino-auth/generated/` (gitignored). Test-only credentials appear in
the compose files and JUnit tests; they are not deployment secrets.

The anonymous `trino-flex` container is started separately (or with the same
compose file after adding it):

```bash
docker run -d --name trino-flex --network flex-trino-auth -p 8081:8080 \
  -v "$(pwd -W)/tests/trino-auth/trino-anon/config.properties:/etc/trino/config.properties:ro" \
  -v "$(pwd -W)/tests/trino-auth/trino-anon/node.properties:/etc/trino/node.properties:ro" \
  -v "$(pwd -W)/tests/trino-auth/trino-anon/catalog:/etc/trino/catalog:ro" \
  trinodb/trino:latest
bash tests/trino-auth/seed-flex.sh
```

## Tests

`TrinoAuthIntegrationTest` connects through the sidecar to each auth container
and is skipped when the stack is not running:

```powershell
mvn -B test -Dtest=TrinoAuthIntegrationTest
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
