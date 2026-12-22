#!/usr/bin/env bash
# Keycloak authorization-code + PKCE login for the trino-jwt container.
# Opens the Keycloak login page in the default browser, waits for the loopback
# callback, exchanges the code, and prints the token response JSON.
set -euo pipefail

KEYCLOAK_URL="${KEYCLOAK_URL:-https://localhost:8180}"
REALM="${REALM:-trino}"
CLIENT_ID="${CLIENT_ID:-flex-odbc-trino-public}"
SCOPE="${SCOPE:-openid offline_access}"
NO_BROWSER="${NO_BROWSER:-0}"
# Keycloak serves HTTPS with the generated test CA; trust it for the token call.
CA_FILE="${CA_FILE:-$(cd "$(dirname "$0")" && pwd)/generated/certs/ca.pem}"

python - "$KEYCLOAK_URL" "$REALM" "$CLIENT_ID" "$SCOPE" "$NO_BROWSER" "$CA_FILE" <<'PY'
import base64
import hashlib
import http.server
import json
import secrets
import ssl
import sys
import threading
import urllib.parse
import urllib.request
import webbrowser

keycloak_url, realm, client_id, scope, no_browser, ca_file = sys.argv[1:7]
ssl_context = ssl.create_default_context(cafile=ca_file)
base = keycloak_url.rstrip("/")
auth_endpoint = f"{base}/realms/{realm}/protocol/openid-connect/auth"
token_endpoint = f"{base}/realms/{realm}/protocol/openid-connect/token"

verifier = secrets.token_urlsafe(64)
challenge = base64.urlsafe_b64encode(
    hashlib.sha256(verifier.encode("ascii")).digest()
).rstrip(b"=").decode("ascii")
state = secrets.token_urlsafe(24)

result = {}
done = threading.Event()


class Callback(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(parsed.query)
        if parsed.path != "/callback":
            self.send_response(404)
            self.end_headers()
            return
        result["code"] = query.get("code", [None])[0]
        result["state"] = query.get("state", [None])[0]
        result["error"] = query.get("error", [None])[0]
        result["error_description"] = query.get("error_description", [None])[0]
        body = b"<html><body><h3>FlexConnect login complete. You can close this window.</h3></body></html>"
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        done.set()

    def log_message(self, format, *args):
        pass


server = http.server.HTTPServer(("127.0.0.1", 0), Callback)
port = server.server_address[1]
redirect_uri = f"http://127.0.0.1:{port}/callback"
thread = threading.Thread(target=server.serve_forever, daemon=True)
thread.start()

params = urllib.parse.urlencode({
    "response_type": "code",
    "client_id": client_id,
    "redirect_uri": redirect_uri,
    "scope": scope,
    "state": state,
    "code_challenge": challenge,
    "code_challenge_method": "S256",
})
auth_url = f"{auth_endpoint}?{params}"
print(f"Open this URL to log in as user/password:\n{auth_url}\n", file=sys.stderr)
if no_browser != "1":
    webbrowser.open(auth_url)

if not done.wait(timeout=300):
    print("Timed out waiting for the Keycloak callback.", file=sys.stderr)
    sys.exit(1)
server.shutdown()

if result.get("error"):
    print(f"Keycloak login failed: {result['error']}: {result.get('error_description')}", file=sys.stderr)
    sys.exit(1)
if result.get("state") != state:
    print("Keycloak callback state mismatch.", file=sys.stderr)
    sys.exit(1)
if not result.get("code"):
    print("Keycloak callback carried no authorization code.", file=sys.stderr)
    sys.exit(1)

form = urllib.parse.urlencode({
    "grant_type": "authorization_code",
    "client_id": client_id,
    "code": result["code"],
    "redirect_uri": redirect_uri,
    "code_verifier": verifier,
}).encode("ascii")
request = urllib.request.Request(
    token_endpoint,
    data=form,
    headers={"Content-Type": "application/x-www-form-urlencoded"},
    method="POST",
)
with urllib.request.urlopen(request, timeout=30, context=ssl_context) as response:
    print(response.read().decode("utf-8"))
PY
