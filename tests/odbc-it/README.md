# ODBC integration test tool

`tests/odbc-it` is a C# (.NET 10) console tool that exercises the **ODBC
surface** of the installed flex-odbc host DLL through the **Windows ODBC
Driver Manager** (`odbc32.dll`) against a live Trino server. It captures the
details a Java-only test cannot see: `SQLGetInfo`, `SQLGetTypeInfo`,
`SQLDescribeCol`, `SQLColAttribute`, `SQLGetData`, `SQLTables`, and
`SQLColumns`.

## How it works

- Uses `odbc32.dll` (the Driver Manager) for every ODBC call; it does not load
  `flex_odbc.dll` directly.
- Creates a per-user DSN `HKCU\SOFTWARE\ODBC\ODBC.INI\flex-odbc-trino-it`
  whose `Driver` value is the full path to the flex-odbc host DLL (the dev
  bundle's debug/test-trust-roots DLL, or the installed
  `C:\Program Files\flex-odbc\flex_odbc.dll`), plus `Server`, `Port`,
  `Catalog`, `Schema`, and `UID`. The Driver Manager loads the DLL from that
  path, so no HKLM registration or admin rights are needed.
- Creates the per-user driver entries
  `HKCU\SOFTWARE\ODBC\ODBCINST.INI\flex-odbc-trino` and
  `...\ODBCINST.INI\ODBC Drivers\flex-odbc-trino`.
- Creates the host launch-mode configuration under
  `HKCU\Software\FlexOdbcTrinoIt\ODBC\ODBCINST.INI\flex-odbc` and points the
  host at it with `FLEX_ODBC_ODBCINST_ROOT`. (Host 0.1.1 resolves the
  `flex-odbc` fallback key under that root; per-driver key resolution is ADR
  0032 and a later host feature.) The real HKLM `flex-odbc` key is untouched.
- Connects with `DSN=flex-odbc-trino-it;`. The Driver Manager resolves the DSN
  and passes the merged connection string to the driver.
- Removes the HKCU test DSN, driver entries, and host config root on exit
  unless `--keep-registry` is passed.

Because the tool goes through the Driver Manager, it can also be used with the
flex-odbc `dm-proxy`: point the DSN's `Driver` value at `dmproxy.dll` (see
<https://github.com/flex-connect/flex-odbc/blob/main/tools/dm-proxy/README.md>)
to log every DM-to-driver call.

## Run

```powershell
# build the sidecar jar first
mvn -B package -DskipTests

dotnet run --project tests\odbc-it -- --url http://localhost:8080
```

Options:

| Option | Default | Meaning |
|---|---|---|
| `--dll` | `flex-odbc-dev\flex_odbc.dll`, then `flex_odbc_test.dll`, then `C:\Program Files\flex-odbc\flex_odbc.dll` | host DLL path written to the DSN's `Driver` value |
| `--setup-dll` | same directory as the host DLL (`flex_odbc_setup.dll`, then `flex_odbc_setup_debug.dll`) | setup DLL path for the driver key |
| `--dsn` | `flex-odbc-trino-it` | per-user DSN name |
| `--driver` | `flex-odbc-trino` | driver description |
| `--jar` | `target\flex-odbc-trino-sidecar.jar` | sidecar jar |
| `--java` | `java` on `PATH` | `java.exe` (resolved to an absolute path) |
| `--url` | `http://localhost:8080` | Trino coordinator URL |
| `--catalog` | `memory` | catalog |
| `--schema` | `default` | schema |
| `--user` | `test` | Trino user (anonymous login) |
| `--dsn-key-file` | none | file of extra DSN `KEY=VALUE` lines (for example `PWD`, `AccessToken`, `SSL`, `SSLTrustStorePath`) |
| `--registry-root` | `Software\FlexOdbcTrinoIt\ODBC\ODBCINST.INI` | HKCU root for the host launch config via `FLEX_ODBC_ODBCINST_ROOT` |
| `--keep-registry` | off | keep the HKCU test DSN and driver entries |
| `--help` | | print usage |

## What it prints

- **SQLGetInfo** — DBMS name/version, driver name/version, identifier quote
  char, catalog name/separator/term, schema term, table term, transaction
  capability, scroll options, get-data extensions.
- **SQLGetTypeInfo(SQL_ALL_TYPES)** — every row of the type catalog (type
  name, data type, size, digits, nullability, searchable, unsigned, local
  type name, min/max scale, radix). This is where the host fallback and a
  Trino-specific type catalog differ.
- **SQLDescribeCol / SQLColAttribute / SQLGetData** — for a 19-column query
  covering TINYINT, SMALLINT, INTEGER, BIGINT, REAL, DOUBLE, DECIMAL(38,10),
  VARCHAR, VARBINARY, DATE, TIME(3), TIMESTAMP(6), TIME/TIMESTAMP WITH TIME
  ZONE, UUID, JSON, ARRAY, MAP, and ROW: column type, size, digits,
  nullability, type name, local type name, base table/column, updatable,
  searchable, case sensitivity, unsigned, radix, fixed-prec-scale,
  auto-unique, and the `SQL_C_WCHAR` value of each cell.
- **SQLTables / SQLColumns** — catalog rows or the diagnostic.

## Current status

- `SQLGetTypeInfo` currently shows the host's 18-row fallback because the
  sidecar advertises `supports_type_info=false`; the Trino type catalog is a
  phase-2 item.
- `SQLTables` and `SQLColumns` return `HYC00` until the catalog functions are
  implemented (phase 2), so those two checks fail for now.
