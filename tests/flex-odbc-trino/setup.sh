#!/usr/bin/env bash
# Generate the local test PKI and password file for the auth stack.
# All generated material stays under generated/ (gitignored).
set -euo pipefail
# Git Bash path conversion would rewrite openssl -subj "/CN=..." values.
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")"
mkdir -p generated/certs

if [ ! -f generated/certs/ca.pem ]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 \
    -keyout generated/certs/ca-key.pem -out generated/certs/ca.pem \
    -subj "/CN=flex-odbc-trino test CA" >/dev/null 2>&1
fi
if [ ! -f generated/certs/server.p12 ]; then
  openssl req -newkey rsa:2048 -nodes \
    -keyout generated/certs/server-key.pem -out generated/certs/server.csr \
    -subj "/CN=localhost" >/dev/null 2>&1
  printf 'subjectAltName=DNS:localhost,IP:127.0.0.1,IP:172.30.0.10,IP:172.30.0.11,IP:172.30.0.12,IP:172.30.0.13\n' > generated/certs/server.ext
  openssl x509 -req -in generated/certs/server.csr \
    -CA generated/certs/ca.pem -CAkey generated/certs/ca-key.pem -CAcreateserial \
    -days 825 -out generated/certs/server.pem \
    -extfile generated/certs/server.ext >/dev/null 2>&1
  openssl pkcs12 -export -out generated/certs/server.p12 \
    -inkey generated/certs/server-key.pem -in generated/certs/server.pem \
    -passout pass:changeit -name server >/dev/null 2>&1
fi
if [ ! -f generated/certs/client.pem ]; then
  openssl req -newkey rsa:2048 -nodes \
    -keyout generated/certs/client-key.pem -out generated/certs/client.csr \
    -subj "/CN=powerbi-user" >/dev/null 2>&1
  openssl x509 -req -in generated/certs/client.csr \
    -CA generated/certs/ca.pem -CAkey generated/certs/ca-key.pem -CAcreateserial \
    -days 825 -out generated/certs/client.pem >/dev/null 2>&1
fi
if [ ! -f generated/certs/client.p12 ]; then
  openssl pkcs12 -export -out generated/certs/client.p12 \
    -inkey generated/certs/client-key.pem -in generated/certs/client.pem \
    -passout pass:client-pass -name client >/dev/null 2>&1
fi
if [ ! -f generated/certs/truststore.p12 ]; then
  keytool -importcert -noprompt -alias ca -file generated/certs/ca.pem \
    -keystore generated/certs/truststore.p12 -storetype PKCS12 \
    -storepass changeit >/dev/null 2>&1
fi
if [ ! -f generated/passwords.db ]; then
  python - <<'PY'
import hashlib, os
salt = os.urandom(16)
iterations = 10000
digest = hashlib.pbkdf2_hmac("sha1", b"alice-password", salt, iterations, dklen=32)
with open("generated/passwords.db", "w", encoding="ascii") as handle:
    handle.write(f"alice:{iterations}:{salt.hex()}:{digest.hex()}\n")
PY
fi
echo "generated test certs and passwords.db under tests/flex-odbc-trino/generated"
