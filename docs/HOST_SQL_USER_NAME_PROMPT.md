# Host prompt: forward `SQLGetInfo(SQL_USER_NAME)` (InfoType 47)

**For:** flex-odbc host implementer
**From:** flex-odbc-trino sidecar work
**Date:** 2026-12-22

## Problem

The `flex-odbc-trino` sidecar implements `GetInfo` for `SQL_USER_NAME`
(InfoType 47) by querying `SELECT current_user` on the Trino connection. This
returns the authenticated Trino user, which for a JWT login token is the
token's `preferred_username` claim (for example `user`), not the
connection-string `UID`.

Host 0.1.1 does not forward InfoType 47 to the sidecar. In
`sdk/src/odbc/info.rs`:

- `defined_format(47)` classifies `SQL_USER_NAME` as `InfoFormat::Text`.
- `get_info()` only forwards `SQL_DBMS_NAME` and `SQL_DBMS_VER` through
  `forward()`.
- `host_value(47)` and `capability_value(47)` return `None`.
- The fallback is `format.default_value()`, which is an empty string.

Result: an ODBC client calling `SQLGetInfoW(SQL_USER_NAME)` gets an empty
string even though the sidecar answers InfoType 47 correctly. Verified with
the installed host 0.1.1 and the Trino sidecar: direct sidecar `getInfo(47)`
returns `user`; through the host/Driver Manager `SQLGetInfoW(47)` returns
empty.

## Requested change

Treat `SQL_USER_NAME` as a connection-scoped sidecar-forwarded value, following
the same pattern as `SQL_TXN_CAPABLE` in `sdk/src/odbc/info.rs`:

1. Require an open connection (the existing `available` logic already does
   this for a non-host-owned defined InfoType).
2. Preserve precedence: per-driver `ODBCINST.INI` override first (ADR 0028),
   then hello `get_info_values` advertisement if present, then forward
   `GetInfoRequest { connection_id, info_type: 47 }` to the sidecar.
3. Cache a successful text reply per connection and clear it on disconnect or
   reconnect. Do not cache failures.
4. Map a sidecar failure reply to `InfoError::Sidecar` and a malformed reply
   to `InfoError::Malformed`.
5. For compatibility with older sidecars that do not implement InfoType 47,
   if the sidecar returns `HYC00`, fall back to the host default (empty
   string) rather than failing the call. (Alternatively add a hello capability
   bit; forwarding with `HYC00` fallback is the minimal change.)
6. Ensure both `SQLGetInfo` (ANSI) and `SQLGetInfoW` (wide) return the value;
   the wide path already writes UTF-16LE with byte-counted lengths.

## Tests to add

- Mock sidecar returns text for InfoType 47; `SQLGetInfoW(SQL_USER_NAME)`
  returns that text.
- Per-driver override wins over the sidecar value.
- Hello advertisement wins over the sidecar value when present.
- Successful value is cached; a second call does not send another `GetInfo`
  request.
- Disconnect/reconnect clears the cache.
- Sidecar failure maps to `InfoError::Sidecar`; malformed reply maps to
  `InfoError::Malformed`; `HYC00` falls back to empty string.
- Update `docs/test-specs/phase-4/sql-get-info.md` (and any ADR that lists
  forwarded InfoTypes).

## Acceptance

With the `flex-odbc-trino` sidecar:

- JWT user-login token (`preferred_username=user`): `SQLGetInfoW(SQL_USER_NAME)`
  returns `user`.
- JWT client-credentials token: returns `service-account-flex-odbc-trino`.
- Basic auth (`user` / `password`): returns `user`.
- Anonymous connection: returns the connection user (for example `test` or
  the sidecar default `flex-odbc`).
- `SELECT current_user` and `SQLGetInfo(SQL_USER_NAME)` agree.
