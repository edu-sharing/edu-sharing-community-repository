#!/usr/bin/env bash
#
# End-to-end check of the OAuth2/MCP auth chain of the repository, played by four roles:
#
#   - the MCP client      public client "mcp-client", authorization code + PKCE (S256), resource = MCP_RESOURCE
#   - the MCP server      confidential client "mcp-server", exchanges the MCP token for a REST token (RFC 8693)
#   - another server      confidential client "other-server", must not be able to exchange the MCP token
#   - the revoking client confidential client "mcp-client-confidential", same resource as mcp-client; only used in
#                         step 9, because the revocation endpoint accepts only authenticated clients and only the
#                         tokens of the authenticated client itself (a public client cannot revoke)
#
# Every check prints PASS, FAIL or INFO and carries the acceptance criteria it covers, e.g. [F-002 AC-18]:
#   F-001 resource audience binding, F-002 resource token exchange, F-003 authorization server discovery,
#   F-004 request-local session for REST bearer tokens, F-005 Client ID Metadata Documents, F-008 hardening (docs/features).
# The exit code is the number of FAIL lines (capped at 255); 2 for a usage error.
#
# Steps:
#   1  discovery at the host root (RFC 8414) and below the context path
#   2  authorize with PKCE + resource (browser login and consent), code exchange, claims, optional refresh
#   3  the MCP token is refused by the REST API
#   4  token exchange by the MCP server, claims and scopes of the REST token
#   5  REST call with the exchanged token
#   6  negative token exchange requests
#   7  REST call without a token (guest)
#   8  measurement: server side state of BEARER_CALLS REST calls; no JSESSIONID cookie (F-004 AC-2) and, with
#      metrics, no growth of the ticket caches (F-004 AC-9); the rest of the measurement is INFO
#   8b a browser session sent along with a REST bearer token is neither used nor changed (F-004 AC-14)
#   8c the REST token outside the REST API: answered without a session on /preview and /eduservlet/download, 401 on
#      other paths, in the accessToken parameter and as "Bearer<token>" without a space (F-008 AC-2, AC-4, AC-8, AC-43)
#   9  revocation of the access token of mcp-client-confidential and its cascade (second browser login);
#      SKIP_REVOCATION=1 skips this step
#   10 Client ID Metadata Document client, plays Claude Code (third browser login): metadata, validation without
#      login, authorize + consent, code exchange without client authentication, token exchange of its token,
#      refresh rotation and reuse detection (revokes the authorization); SKIP_CIMD=1 skips this step
#   NO_TOOLPERMISSION=1 runs the variant for a user without the tool permission TOOLPERMISSION_MCP:
#   the exchange must be refused (step 4), the steps that need an exchanged token are skipped; step 10 then
#   skips only its token exchange.
#
# Client configuration expected on the repository (four JSON objects, one per environment variable, e.g.
# REPOSITORY_SERVICE_OAUTH2_CLIENT_MCPCLIENT; the secrets are placeholders, the client secret is stored as
# given, so it needs the "{noop}" prefix or another Spring password encoder prefix):
#
#   {"clientId":"mcp-client","clientAuthenticationMethod":"none",
#    "authorizationGrantTypes":["authorization_code","refresh_token"],
#    "redirectUris":["http://127.0.0.1/callback"],"scopes":["mcp:read","mcp:write"],
#    "resources":["http://mcp.127.0.0.1.nip.io/mcp"],"requireConsent":true,"forceRefreshToken":true}
#
#   {"clientId":"mcp-server","clientSecret":"{noop}<MCP_SERVER_SECRET>",
#    "clientAuthenticationMethod":"client_secret_basic",
#    "authorizationGrantTypes":["urn:ietf:params:oauth:grant-type:token-exchange"],
#    "scopes":["mcp:read","mcp:write"],"exchangeFrom":["http://mcp.127.0.0.1.nip.io/mcp"]}
#
#   {"clientId":"other-server","clientSecret":"{noop}<OTHER_SERVER_SECRET>",
#    "clientAuthenticationMethod":"client_secret_basic",
#    "authorizationGrantTypes":["urn:ietf:params:oauth:grant-type:token-exchange"],
#    "scopes":["mcp:read","mcp:write"],"exchangeFrom":["http://other.127.0.0.1.nip.io/mcp"]}
#
#   {"clientId":"mcp-client-confidential","clientSecret":"{noop}<MCP_CLIENT_CONFIDENTIAL_SECRET>",
#    "clientAuthenticationMethod":"client_secret_basic",
#    "authorizationGrantTypes":["authorization_code","refresh_token"],
#    "redirectUris":["http://127.0.0.1/callback"],"scopes":["mcp:read","mcp:write"],
#    "resources":["http://mcp.127.0.0.1.nip.io/mcp"],"requireConsent":true}
#
# The resource of mcp-client and mcp-client-confidential and the exchangeFrom entry of mcp-server must be the same
# string as MCP_RESOURCE. A confidential client may have resources (only a connector may not); PKCE is optional for it
# (requireProofKey defaults to false), the script sends a challenge anyway, so the verifier is checked.
# A confidential client with the refresh_token grant receives a refresh token without forceRefreshToken.
# forceRefreshToken is only needed for the optional refresh checks of step 2 (they are skipped without a
# refresh token); requireConsent only decides whether the browser shows the consent page.
#
# Repository configuration needed for step 10 (F-005), one more environment variable with one JSON object; without it
# the step finds no CIMD flag in the metadata and is skipped with an INFO line:
#
#   REPOSITORY_SERVICE_OAUTH2_CIMD_CLAUDECODE='{"clientId":"<CIMD_CLIENT_ID>","resources":["<MCP_RESOURCE>"],
#     "scopes":["mcp:read","mcp:write"]}'
#
# The default CIMD_CLIENT_ID document lists the redirect uris http://localhost/callback and http://127.0.0.1/callback
# (any port) and token_endpoint_auth_method none; the script uses http://127.0.0.1:$CALLBACK_PORT/callback. The stack
# needs outbound https to claude.ai, the repository fetches the document from there.
#
# Usage:
#   MCP_SERVER_SECRET=... OTHER_SERVER_SECRET=... MCP_CLIENT_CONFIDENTIAL_SECRET=... ./oauth-mcp-chain-test.sh
#   SKIP_REVOCATION=1 MCP_SERVER_SECRET=... OTHER_SERVER_SECRET=... ./oauth-mcp-chain-test.sh
#   NO_TOOLPERMISSION=1 MCP_SERVER_SECRET=... OTHER_SERVER_SECRET=... ./oauth-mcp-chain-test.sh
#
# Environment (defaults in brackets):
#   REPO_BASE            [http://repository.127.0.0.1.nip.io/edu-sharing]
#   DISCOVERY_BASE       [http://127.0.0.1:8110] host root for RFC 8414; the frontend-server directly, because the
#                        local nginx-proxy only routes /edu-sharing/
#   HOST_HEADER          [repository.127.0.0.1.nip.io] Host header of the discovery requests
#   MCP_RESOURCE         [http://mcp.127.0.0.1.nip.io/mcp]
#   MCP_CLIENT_ID        [mcp-client]
#   MCP_SERVER_ID        [mcp-server]
#   MCP_SERVER_SECRET    required, never printed
#   OTHER_SERVER_ID      [other-server]
#   OTHER_SERVER_SECRET  required, never printed
#   MCP_CLIENT_CONFIDENTIAL_ID      [mcp-client-confidential]
#   MCP_CLIENT_CONFIDENTIAL_SECRET  required unless SKIP_REVOCATION=1 or NO_TOOLPERMISSION=1, never printed
#   SKIP_REVOCATION      [0] 1 skips step 9 (no second browser login, the confidential secret is not needed)
#   CALLBACK_PORT        [8765] port of the one-shot listener on 127.0.0.1 (path /callback)
#   CALLBACK_TIMEOUT     [180] seconds to wait for the browser before asking for a pasted code or url
#   REST_AUDIENCE        [$REPO_BASE/rest]
#   METRICS_CMD          [docker exec repository-service_enterprise-docker-maven-fixes-12-0 curl -s localhost:9090/metrics]
#                        command that prints the prometheus metrics of the repository; empty or failing skips them
#   BEARER_CALLS         [100] number of REST calls in step 8
#   EXPECT_WRITE         [] yes or no: whether the test user has TOOLPERMISSION_MCP_WRITE (strict check of F-002 AC-29)
#   NO_TOOLPERMISSION    [0] 1 for the run with a user that lacks TOOLPERMISSION_MCP
#   SKIP_CIMD            [0] 1 skips step 10 (no third browser login)
#   CIMD_CLIENT_ID       [https://claude.ai/oauth/claude-code-client-metadata] https client id of step 10
#   PROBE_NODE           [-home-] node id used in the requests of step 8c; it need not exist
#
# Secrets are only passed to curl through its config on stdin (not on a command line), are never printed, and
# xtrace is switched off. Do not run the script with `bash -x`.
#
set +x
set -uo pipefail

REPO_BASE="${REPO_BASE:-http://repository.127.0.0.1.nip.io/edu-sharing}"
DISCOVERY_BASE="${DISCOVERY_BASE:-http://127.0.0.1:8110}"
HOST_HEADER="${HOST_HEADER:-repository.127.0.0.1.nip.io}"
MCP_RESOURCE="${MCP_RESOURCE:-http://mcp.127.0.0.1.nip.io/mcp}"
MCP_CLIENT_ID="${MCP_CLIENT_ID:-mcp-client}"
MCP_SERVER_ID="${MCP_SERVER_ID:-mcp-server}"
MCP_SERVER_SECRET="${MCP_SERVER_SECRET:-}"
OTHER_SERVER_ID="${OTHER_SERVER_ID:-other-server}"
OTHER_SERVER_SECRET="${OTHER_SERVER_SECRET:-}"
CALLBACK_PORT="${CALLBACK_PORT:-8765}"
CALLBACK_TIMEOUT="${CALLBACK_TIMEOUT:-180}"
METRICS_CMD="${METRICS_CMD-docker exec repository-service_enterprise-docker-maven-fixes-12-0 curl -s localhost:9090/metrics}"
BEARER_CALLS="${BEARER_CALLS:-100}"
EXPECT_WRITE="${EXPECT_WRITE:-}"
NO_TOOLPERMISSION="${NO_TOOLPERMISSION:-0}"
SKIP_REVOCATION="${SKIP_REVOCATION:-0}"
MCP_CLIENT_CONFIDENTIAL_ID="${MCP_CLIENT_CONFIDENTIAL_ID:-mcp-client-confidential}"
MCP_CLIENT_CONFIDENTIAL_SECRET="${MCP_CLIENT_CONFIDENTIAL_SECRET:-}"
SKIP_CIMD="${SKIP_CIMD:-0}"
CIMD_CLIENT_ID="${CIMD_CLIENT_ID:-https://claude.ai/oauth/claude-code-client-metadata}"

REPO_BASE="${REPO_BASE%/}"
DISCOVERY_BASE="${DISCOVERY_BASE%/}"
REST_AUDIENCE="${REST_AUDIENCE:-$REPO_BASE/rest}"
AUTHORIZE_URL="$REPO_BASE/oauth2server/authorize"
TOKEN_URL="$REPO_BASE/oauth2server/token"
REVOKE_URL="$REPO_BASE/oauth2server/revoke"
INTROSPECT_URL="$REPO_BASE/oauth2server/introspect"
API_URL="$REPO_BASE/rest/iam/v1/people/-home-/-me-"
REDIRECT_URI="http://127.0.0.1:$CALLBACK_PORT/callback"
SCOPE="mcp:read mcp:write"
EXCHANGE_GRANT="urn:ietf:params:oauth:grant-type:token-exchange"
ACCESS_TOKEN_TYPE="urn:ietf:params:oauth:token-type:access_token"
JWT_TOKEN_TYPE="urn:ietf:params:oauth:token-type:jwt"

command -v curl >/dev/null || { echo "missing: curl"; exit 2; }
command -v python3 >/dev/null || { echo "missing: python3"; exit 2; }
missing=""
[ -n "$MCP_SERVER_SECRET" ] || missing+=" MCP_SERVER_SECRET"
[ -n "$OTHER_SERVER_SECRET" ] || missing+=" OTHER_SERVER_SECRET"
if [ "$SKIP_REVOCATION" != 1 ] && [ "$NO_TOOLPERMISSION" != 1 ] && [ -z "$MCP_CLIENT_CONFIDENTIAL_SECRET" ]; then
    missing+=" MCP_CLIENT_CONFIDENTIAL_SECRET (or SKIP_REVOCATION=1)"
fi
if [ -n "$missing" ]; then
    echo "required environment variables not set:$missing"
    exit 2
fi

read -r REPO_SCHEME CTX <<EOF
$(python3 -I -c '
import sys, urllib.parse
u = urllib.parse.urlparse(sys.argv[1])
print(u.scheme, u.path.rstrip("/") or "/")
' "$REPO_BASE")
EOF
[ "$CTX" = "/" ] && CTX=""
EXPECTED_ISSUER="$REPO_SCHEME://$HOST_HEADER$CTX"
WELL_KNOWN="/.well-known/oauth-authorization-server"

WORK="$(mktemp -d)"
LISTENER_PID=""
cleanup() {
    [ -n "$LISTENER_PID" ] && kill "$LISTENER_PID" 2>/dev/null
    rm -rf "$WORK"
}
trap cleanup EXIT

PASSES=0
FAILS=0
INFOS=0
pass() { PASSES=$((PASSES + 1)); printf 'PASS [%s] %s\n' "$1" "${*:2}"; }
fail() { FAILS=$((FAILS + 1)); printf 'FAIL [%s] %s\n' "$1" "${*:2}"; }
info() { INFOS=$((INFOS + 1)); printf 'INFO [%s] %s\n' "$1" "${*:2}"; }
hr() { printf '%s\n' "------------------------------------------------------------"; }
step() { echo; hr; echo "$1"; hr; }

# --- helpers -----------------------------------------------------------------

urlencode() { python3 -I -c 'import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$1"; }

# reads json on stdin, prints the value at a dotted path: strings as they are, lists of strings joined by
# a space, everything else as json, "<missing>" if absent or not json
jp() { python3 -I -c '
import json, sys
try:
    value = json.load(sys.stdin)
    for part in sys.argv[1].split("."):
        value = value[part]
except Exception:
    print("<missing>"); sys.exit(0)
if isinstance(value, str):
    print(value)
elif isinstance(value, list) and all(isinstance(v, str) for v in value):
    print(" ".join(value))
else:
    print(json.dumps(value))
' "$1"; }

# prints the payload of a jwt as json (empty if it is no jwt)
claims_json() { python3 -I -c '
import base64, json, sys
parts = sys.stdin.read().strip().split(".")
if len(parts) != 3:
    sys.exit(0)
part = parts[1] + "=" * (-len(parts[1]) % 4)
print(json.dumps(json.loads(base64.urlsafe_b64decode(part))))
'; }

claim() { printf '%s' "$1" | claims_json | jp "$2"; }

show_claims() { printf '%s' "$1" | python3 -I -c '
import base64, datetime, json, sys
parts = sys.stdin.read().strip().split(".")
if len(parts) != 3:
    print("  (not a jwt)"); sys.exit(0)
part = parts[1] + "=" * (-len(parts[1]) % 4)
p = json.loads(base64.urlsafe_b64decode(part))
for name in ("iss", "sub", "aud", "scope", "client_id", "azp", "act", "cnf"):
    if name in p:
        print("  %-10s %s" % (name + ":", json.dumps(p[name]) if not isinstance(p[name], str) else p[name]))
now = int(datetime.datetime.now().timestamp())
if "iat" in p and "exp" in p:
    print("  %-10s %ds after iat, %ds left" % ("lifetime:", p["exp"] - p["iat"], p["exp"] - now))
'; }

qparam() { python3 -I -c '
import sys, urllib.parse
q = urllib.parse.parse_qs(urllib.parse.urlparse(sys.argv[1].strip()).query)
print((q.get(sys.argv[2]) or [""])[0])
' "$1" "$2"; }

hdr_get() { grep -i "^$1:" "$WORK/hdr" 2>/dev/null | tail -n 1 | cut -d: -f2- | tr -d '\r' | sed 's/^ *//'; }

# plain request; sets H_STATUS, body in $WORK/body, headers in $WORK/hdr
http_req() {
    : >"$WORK/hdr"; : >"$WORK/body"
    H_STATUS="$(curl -sS -o "$WORK/body" -D "$WORK/hdr" -w '%{http_code}' "$@" 2>"$WORK/curl_err")" || H_STATUS=000
}

# request with client_secret_basic; the credentials go through curl's config on stdin, never through a command line
basic_req() {
    local id="$1" secret="$2"
    shift 2
    id="${id//\\/\\\\}"; id="${id//\"/\\\"}"
    secret="${secret//\\/\\\\}"; secret="${secret//\"/\\\"}"
    : >"$WORK/hdr"; : >"$WORK/body"
    H_STATUS="$(printf 'user = "%s:%s"\n' "$id" "$secret" \
        | curl -K - -sS -o "$WORK/body" -D "$WORK/hdr" -w '%{http_code}' "$@" 2>"$WORK/curl_err")" || H_STATUS=000
}

# POST form fields (key=value, url encoded by curl) to a machine endpoint of the authorization server
# who: server | other | confidential (the revoking client) | none (no client authentication; pass client_id as field for a public client)
oauth_post() {
    local url="$1" who="$2"
    shift 2
    local args=() kv
    for kv in "$@"; do args+=(--data-urlencode "$kv"); done
    case "$who" in
        server) basic_req "$MCP_SERVER_ID" "$MCP_SERVER_SECRET" -X POST "$url" "${args[@]}" ;;
        other) basic_req "$OTHER_SERVER_ID" "$OTHER_SERVER_SECRET" -X POST "$url" "${args[@]}" ;;
        confidential) basic_req "$MCP_CLIENT_CONFIDENTIAL_ID" "$MCP_CLIENT_CONFIDENTIAL_SECRET" -X POST "$url" "${args[@]}" ;;
        *) http_req -X POST "$url" "${args[@]}" ;;
    esac
}
token_post() { local who="$1"; shift; oauth_post "$TOKEN_URL" "$who" "$@"; }

# token exchange of an access token (subject_token_type access_token), extra fields appended
exchange() {
    local who="$1" subject="$2"
    shift 2
    token_post "$who" "grant_type=$EXCHANGE_GRANT" "subject_token=$subject" "subject_token_type=$ACCESS_TOKEN_TYPE" "$@"
}

body_json() { jp "$1" <"$WORK/body"; }

# the last response must be an oauth2 error: status 400 (401 for invalid_client) and the given error code
expect_error() {
    local ac="$1" what="$2" expected="$3" err desc
    err="$(body_json error)"
    desc="$(body_json error_description)"
    if [ "$err" = "$expected" ] && { [ "$H_STATUS" = 400 ] || { [ "$expected" = invalid_client ] && [ "$H_STATUS" = 401 ]; }; }; then
        pass "$ac" "$what -> $H_STATUS $err"
    else
        fail "$ac" "$what: expected $expected, got status $H_STATUS error=$err description=$desc"
    fi
}

now() { date +%s; }

# --- 1. discovery --------------------------------------------------------------
step "1) discovery (issuer expected: $EXPECTED_ISSUER)"

DISC_URL="$DISCOVERY_BASE$WELL_KNOWN$CTX"
http_req -H "Host: $HOST_HEADER" -H "Accept: application/json" "$DISC_URL"
DISC_STATUS="$H_STATUS"
DISC_CT="$(hdr_get content-type)"
cp "$WORK/body" "$WORK/disc_frontend.json"
if [ "$DISC_STATUS" = 200 ]; then
    pass "F-003 AC-1" "GET $DISC_URL (Host: $HOST_HEADER) -> 200, content-type: $DISC_CT"
else
    fail "F-003 AC-1" "GET $DISC_URL (Host: $HOST_HEADER) -> $DISC_STATUS (curl: $(tr -d '\n' <"$WORK/curl_err"))"
fi

ISSUER="$(jp issuer <"$WORK/disc_frontend.json")"
echo "  issuer (exact): $ISSUER"
if [ "$ISSUER" = "$EXPECTED_ISSUER" ]; then
    pass "F-003 AC-13" "issuer equals $EXPECTED_ISSUER"
else
    fail "F-003 AC-13" "issuer is '$ISSUER', expected '$EXPECTED_ISSUER'"
fi
if printf '%s' "$ISSUER" | grep -Eq '^[a-z]+://[^/]*:[0-9]+'; then
    if printf '%s' "$HOST_HEADER" | grep -q ':'; then
        info "F-003 AC-13" "the issuer carries a port, and so does HOST_HEADER"
    else
        fail "F-003 AC-13" "the issuer carries a port although the Host header has none"
    fi
fi
for pair in "authorization_endpoint:authorize" "token_endpoint:token" "jwks_uri:jwks"; do
    field="${pair%%:*}"; suffix="${pair##*:}"
    value="$(jp "$field" <"$WORK/disc_frontend.json")"
    if [ "$value" = "$ISSUER/oauth2server/$suffix" ]; then
        pass "F-003 AC-14" "$field = $value"
    else
        fail "F-003 AC-14" "$field is '$value', expected '$ISSUER/oauth2server/$suffix'"
    fi
done
for field in revocation_endpoint introspection_endpoint code_challenge_methods_supported grant_types_supported \
    token_endpoint_auth_methods_supported; do
    info "F-003 AC-14" "$field = $(jp "$field" <"$WORK/disc_frontend.json")"
done

# with -I curl writes the headers to the -o file, so the body size is taken from -w instead; a HEAD response has no body,
# curl reports 0 downloaded body bytes for it
: >"$WORK/hdr"
H_OUT="$(curl -sS -I -o /dev/null -D "$WORK/hdr" -w '%{http_code} %{size_download}' -H "Host: $HOST_HEADER" "$DISC_URL" 2>"$WORK/curl_err")" || H_OUT="000 -1"
H_STATUS="${H_OUT% *}"; H_BODY_BYTES="${H_OUT#* }"
if [ "$H_STATUS" = 200 ] && [ "$H_BODY_BYTES" = 0 ]; then
    pass "F-003 AC-3" "HEAD -> 200 without body, content-type: $(hdr_get content-type)"
else
    fail "F-003 AC-3" "HEAD -> $H_STATUS (body bytes: $H_BODY_BYTES)"
fi

http_req -H "Host: $HOST_HEADER" "$DISCOVERY_BASE$WELL_KNOWN"
[ "$H_STATUS" = 404 ] && pass "F-003 AC-6" "GET $WELL_KNOWN without suffix -> 404" \
    || fail "F-003 AC-6" "GET $WELL_KNOWN without suffix -> $H_STATUS, expected 404"

http_req -H "Host: $HOST_HEADER" "$DISCOVERY_BASE$WELL_KNOWN/other"
[ "$H_STATUS" = 404 ] && pass "F-003 AC-7" "GET $WELL_KNOWN/other -> 404" \
    || fail "F-003 AC-7" "GET $WELL_KNOWN/other -> $H_STATUS, expected 404"
http_req -H "Host: $HOST_HEADER" "$DISCOVERY_BASE$WELL_KNOWN$CTX/"
[ "$H_STATUS" = 404 ] && pass "F-003 AC-7" "GET $WELL_KNOWN$CTX/ (trailing slash) -> 404" \
    || fail "F-003 AC-7" "GET $WELL_KNOWN$CTX/ -> $H_STATUS, expected 404"

http_req -H "Host: $HOST_HEADER" "$DISCOVERY_BASE/.well-known/openid-configuration$CTX"
[ "$H_STATUS" = 404 ] && pass "F-003 AC-8" "GET openid-configuration$CTX -> 404" \
    || fail "F-003 AC-8" "GET openid-configuration$CTX -> $H_STATUS, expected 404"

http_req -X POST -H "Host: $HOST_HEADER" "$DISC_URL"
allow="$(hdr_get allow)"
if [ "$H_STATUS" = 405 ] && [ "$allow" = "GET, HEAD" ]; then
    pass "F-003 AC-9" "POST -> 405, Allow: $allow"
else
    fail "F-003 AC-9" "POST -> $H_STATUS, Allow: '$allow', expected 405 and 'GET, HEAD'"
fi

http_req -H "Accept: application/json" "$REPO_BASE$WELL_KNOWN"
if [ "$H_STATUS" = 200 ]; then
    pass "F-003 AC-12" "GET $REPO_BASE$WELL_KNOWN -> 200 (backend path still served)"
    NGINX_ISSUER="$(body_json issuer)"
    echo "  issuer via $REPO_BASE: $NGINX_ISSUER"
    if [ "$NGINX_ISSUER" = "$ISSUER" ]; then
        info "F-003 AC-13" "issuer via the nginx entry equals the issuer via the frontend-server"
    else
        info "F-003 AC-13" "issuer differs: via $REPO_BASE '$NGINX_ISSUER', via frontend-server '$ISSUER'" \
            "(port or host derivation depends on the entry point)"
    fi
else
    fail "F-003 AC-12" "GET $REPO_BASE$WELL_KNOWN -> $H_STATUS, expected 200"
fi

# --- 2. authorize, code exchange ----------------------------------------------------
step "2) authorization code + PKCE as $MCP_CLIENT_ID, resource $MCP_RESOURCE"

verifier="$(python3 -I -c 'import base64,os; print(base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip("="))')"
challenge="$(python3 -I -c '
import base64, hashlib, sys
print(base64.urlsafe_b64encode(hashlib.sha256(sys.argv[1].encode()).digest()).decode().rstrip("="))
' "$verifier")"
state="$(python3 -I -c 'import base64,os; print(base64.urlsafe_b64encode(os.urandom(12)).decode().rstrip("="))')"

authorize="$AUTHORIZE_URL?response_type=code"
authorize+="&client_id=$(urlencode "$MCP_CLIENT_ID")"
authorize+="&redirect_uri=$(urlencode "$REDIRECT_URI")"
authorize+="&scope=$(urlencode "$SCOPE")"
authorize+="&state=$state"
authorize+="&code_challenge=$challenge&code_challenge_method=S256"
authorize+="&resource=$(urlencode "$MCP_RESOURCE")"

cat >"$WORK/listener.py" <<'PY'
import http.server, os, sys, time, urllib.parse

port, out, timeout = int(sys.argv[1]), sys.argv[2], float(sys.argv[3])


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if urllib.parse.urlparse(self.path).path != "/callback":
            self.send_response(404)
            self.end_headers()
            return
        with open(out + ".tmp", "w") as f:
            f.write(self.path)
        os.replace(out + ".tmp", out)
        body = b"<html><body>Authorization received, you can close this tab.</body></html>"
        self.send_response(200)
        self.send_header("Content-Type", "text/html")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        self.server.done = True

    def log_message(self, *args):
        pass


server = http.server.HTTPServer(("127.0.0.1", port), Handler)
server.timeout = 1
server.done = False
end = time.time() + timeout
while not server.done and time.time() < end:
    server.handle_request()
PY
# opens the one-shot listener, prints the authorize url, waits for the redirect (or a pasted code or url);
# sets "redirected" (empty if nothing arrived). $state is the expected state, used for a pasted bare code.
await_redirect() {
    local url="$1" waited=0 pasted
    redirected=""
    rm -f "$WORK/callback"
    python3 -I "$WORK/listener.py" "$CALLBACK_PORT" "$WORK/callback" "$CALLBACK_TIMEOUT" 2>"$WORK/listener_err" &
    LISTENER_PID=$!
    sleep 1

    echo "Open this URL in a browser, log in as the test user and consent:"
    echo
    echo "$url"
    echo
    if kill -0 "$LISTENER_PID" 2>/dev/null; then
        echo "waiting up to ${CALLBACK_TIMEOUT}s for the redirect to $REDIRECT_URI ..."
        while [ ! -s "$WORK/callback" ] && kill -0 "$LISTENER_PID" 2>/dev/null && [ "$waited" -lt "$CALLBACK_TIMEOUT" ]; do
            sleep 1
            waited=$((waited + 1))
        done
        [ -s "$WORK/callback" ] && redirected="http://127.0.0.1$(cat "$WORK/callback")"
    else
        echo "listener on 127.0.0.1:$CALLBACK_PORT did not start: $(tr -d '\n' <"$WORK/listener_err")"
    fi
    if [ -z "$redirected" ]; then
        echo "nothing received. Paste the code or the whole redirect URL (the page may not load):"
        printf '> '
        read -r pasted || pasted=""
        case "$pasted" in
            *code=* | *error=*) redirected="$pasted" ;;
            "") ;;
            *) redirected="$REDIRECT_URI?code=$pasted&state=$state" ;;
        esac
    fi
    if [ -n "$LISTENER_PID" ]; then kill "$LISTENER_PID" 2>/dev/null; LISTENER_PID=""; fi
}

redirected=""
await_redirect "$authorize"

if [ -z "$redirected" ]; then
    fail "F-001 AC-4" "no authorization response received"
    echo "aborting: nothing else can be checked without a code"
    exit "$FAILS"
fi
auth_error="$(qparam "$redirected" error)"
if [ -n "$auth_error" ]; then
    fail "F-001 AC-4" "authorization refused: error=$auth_error description=$(qparam "$redirected" error_description)"
    echo "  invalid_target   -> resource is not exactly one entry of resources of $MCP_CLIENT_ID"
    echo "  invalid_scope    -> scopes are not registered for $MCP_CLIENT_ID"
    echo "  invalid_request  -> redirect uri http://127.0.0.1/callback is not registered, or the client is unknown"
    exit "$FAILS"
fi
code="$(qparam "$redirected" code)"
returned_state="$(qparam "$redirected" state)"
if [ -z "$code" ]; then
    fail "F-001 AC-4" "no code in the redirect"
    exit "$FAILS"
fi
if [ "$returned_state" != "$state" ]; then
    fail "F-001 AC-4" "state of the redirect does not match"
    exit "$FAILS"
fi
pass "F-001 AC-4" "authorization with the listed resource accepted (login, consent, code), state ok"

# no resource at the token endpoint: the granted one is used
token_post none "grant_type=authorization_code" "client_id=$MCP_CLIENT_ID" "code=$code" \
    "redirect_uri=$REDIRECT_URI" "code_verifier=$verifier"
MCP_TOKEN="$(body_json access_token)"
MCP_REFRESH="$(body_json refresh_token)"
if [ "$H_STATUS" != 200 ] || [ "$MCP_TOKEN" = "<missing>" ]; then
    fail "F-001 AC-9" "code exchange without resource -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
    echo "aborting: no MCP token"
    exit "$FAILS"
fi
[ "$MCP_REFRESH" = "<missing>" ] && MCP_REFRESH=""
pass "F-001 AC-9" "code exchange without resource -> 200, access token length ${#MCP_TOKEN}"
echo "  claims:"
show_claims "$MCP_TOKEN"
MCP_SUB="$(claim "$MCP_TOKEN" sub)"
mcp_aud="$(claim "$MCP_TOKEN" aud)"
if [ "$mcp_aud" = "$MCP_RESOURCE" ]; then
    pass "F-001 AC-14" "aud is exactly $MCP_RESOURCE (single value)"
else
    fail "F-001 AC-14" "aud is '$mcp_aud', expected only '$MCP_RESOURCE'"
fi
info "F-003 AC-13" "iss of the access token: $(claim "$MCP_TOKEN" iss) (discovery issuer: $ISSUER)"
if [ -n "$MCP_REFRESH" ]; then
    info "F-001 AC-12" "refresh token received (forceRefreshToken is on)"
else
    info "F-001 AC-12" "no refresh token, refresh checks skipped"
fi

if [ -n "$MCP_REFRESH" ]; then
    # refresh, no resource: the granted resource stays. The access token of the authorization is replaced by
    # the refreshed one, so the refreshed token is used from here on.
    token_post none "grant_type=refresh_token" "client_id=$MCP_CLIENT_ID" "refresh_token=$MCP_REFRESH"
    refreshed="$(body_json access_token)"
    new_refresh="$(body_json refresh_token)"
    if [ "$H_STATUS" = 200 ] && [ "$refreshed" != "<missing>" ]; then
        raud="$(claim "$refreshed" aud)"
        if [ "$raud" = "$MCP_RESOURCE" ]; then
            pass "F-001 AC-12" "refresh without resource -> 200"
            pass "F-001 AC-15" "refreshed access token has aud $raud"
        else
            fail "F-001 AC-15" "refreshed access token has aud '$raud', expected '$MCP_RESOURCE'"
        fi
        MCP_TOKEN="$refreshed"
        [ "$new_refresh" != "<missing>" ] && MCP_REFRESH="$new_refresh"
        # the same refresh with the granted resource is accepted, with another resource it is invalid_target
        token_post none "grant_type=refresh_token" "client_id=$MCP_CLIENT_ID" "refresh_token=$MCP_REFRESH" \
            "resource=http://not-granted.example.invalid/mcp"
        expect_error "F-001 AC-13" "refresh with another resource" invalid_target
    else
        fail "F-001 AC-12" "refresh -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
    fi
fi

# --- 3. the MCP token at the REST API ---------------------------------------------------
step "3) MCP token directly at the REST API"
http_req -H "Authorization: Bearer $MCP_TOKEN" -H "Accept: application/json" "$API_URL"
if [ "$H_STATUS" = 401 ]; then
    pass "F-001 AC-20" "REST API refuses the token whose aud is the resource of a client with resources -> 401"
else
    fail "F-001 AC-20" "REST API answered $H_STATUS for the MCP token, expected 401"
fi

# --- 4. token exchange --------------------------------------------------------------
step "4) token exchange by $MCP_SERVER_ID"
EX_TOKEN=""
EX_EXP=0
HAVE_EX=0

# exchanges the MCP token without scope; sets EX_TOKEN, EX_EXP; returns 1 on failure
fresh_exchange() {
    exchange server "$MCP_TOKEN"
    local tok
    tok="$(body_json access_token)"
    if [ "$H_STATUS" = 200 ] && [ "$tok" != "<missing>" ]; then
        EX_TOKEN="$tok"
        EX_EXP="$(claim "$tok" exp)"
        return 0
    fi
    return 1
}

if [ "$NO_TOOLPERMISSION" = 1 ]; then
    exchange server "$MCP_TOKEN"
    expect_error "F-002 AC-28" "exchange for a user without TOOLPERMISSION_MCP" invalid_grant
    info "F-002 AC-28" "run mode NO_TOOLPERMISSION=1: steps 4 (details), 5, 8 and 9 need an exchanged token and are skipped"
else
    if fresh_exchange; then
        HAVE_EX=1
        pass "F-002 AC-8" "exchange by $MCP_SERVER_ID -> 200"
        cp "$WORK/body" "$WORK/exchange.json"
        tt="$(jp token_type <"$WORK/exchange.json")"
        itt="$(jp issued_token_type <"$WORK/exchange.json")"
        [ "$tt" = Bearer ] && pass "F-002 AC-8" "token_type Bearer" || fail "F-002 AC-8" "token_type is '$tt'"
        [ "$itt" = "$ACCESS_TOKEN_TYPE" ] && pass "F-002 AC-8" "issued_token_type access_token" \
            || fail "F-002 AC-8" "issued_token_type is '$itt'"
        if [ "$(claim "$EX_TOKEN" cnf)" = "<missing>" ]; then
            pass "F-002 AC-14" "no DPoP proof sent -> bearer token without cnf"
        else
            fail "F-002 AC-14" "bearer exchange returned a token with cnf"
        fi
        [ "$(jp refresh_token <"$WORK/exchange.json")" = "<missing>" ] \
            && pass "F-002 AC-11" "no refresh token in the response" || fail "F-002 AC-11" "response contains a refresh token"
        expires_in="$(jp expires_in <"$WORK/exchange.json")"
        lifetime=$(( $(claim "$EX_TOKEN" exp) - $(claim "$EX_TOKEN" iat) ))
        if [[ "$expires_in" =~ ^[0-9]+$ ]] && [ "$expires_in" -le 300 ] && [ "$lifetime" -gt 0 ] && [ "$lifetime" -le 300 ]; then
            pass "F-002 AC-11" "expires_in $expires_in, exp - iat = ${lifetime}s (<= 300)"
        else
            fail "F-002 AC-11" "expires_in '$expires_in', exp - iat = ${lifetime}s, expected <= 300"
        fi
        echo "  claims of the exchanged token:"
        show_claims "$EX_TOKEN"
        [ "$(claim "$EX_TOKEN" aud)" = "$REST_AUDIENCE" ] \
            && pass "F-002 AC-9" "aud is only $REST_AUDIENCE" \
            || fail "F-002 AC-9" "aud is '$(claim "$EX_TOKEN" aud)', expected only '$REST_AUDIENCE'"
        ex_sub="$(claim "$EX_TOKEN" sub)"
        [ "$ex_sub" = "$MCP_SUB" ] && [ "$ex_sub" != "<missing>" ] \
            && pass "F-002 AC-10" "sub equals the user of the MCP token" \
            || fail "F-002 AC-10" "sub '$ex_sub' differs from the sub of the MCP token '$MCP_SUB'"
        [ "$(claim "$EX_TOKEN" azp)" = "$MCP_SERVER_ID" ] \
            && pass "F-002 AC-10" "azp = $MCP_SERVER_ID" || fail "F-002 AC-10" "azp is '$(claim "$EX_TOKEN" azp)'"
        [ "$(claim "$EX_TOKEN" act.sub)" = "$MCP_SERVER_ID" ] \
            && pass "F-002 AC-10" "act.sub = $MCP_SERVER_ID" || fail "F-002 AC-10" "act.sub is '$(claim "$EX_TOKEN" act.sub)'"

        # scopes: no scope requested -> intersection of subject token and client (AC-13)
        ex_scope="$(claim "$EX_TOKEN" scope)"
        resp_scope="$(jp scope <"$WORK/exchange.json")"
        [ "$ex_scope" = "$resp_scope" ] || fail "F-002 AC-12" "scope claim '$ex_scope' differs from response scope '$resp_scope'"
        case " $ex_scope " in
            *" mcp:read "*) pass "F-002 AC-13" "request without scope -> scope '$ex_scope'" ;;
            *) fail "F-002 AC-13" "request without scope -> scope '$ex_scope', expected at least mcp:read" ;;
        esac
        case " $ex_scope " in
            *" mcp:write "*)
                info "F-002 AC-29" "case: the user has TOOLPERMISSION_MCP_WRITE, mcp:write is present"
                [ "$EXPECT_WRITE" = no ] && fail "F-002 AC-29" "EXPECT_WRITE=no but mcp:write was issued"
                ;;
            *)
                info "F-002 AC-29" "case: the user lacks TOOLPERMISSION_MCP_WRITE, mcp:write is absent"
                [ "$EXPECT_WRITE" = yes ] && fail "F-002 AC-29" "EXPECT_WRITE=yes but mcp:write is missing"
                [ "$EXPECT_WRITE" = no ] && pass "F-002 AC-29" "mcp:write removed for a user without TOOLPERMISSION_MCP_WRITE"
                ;;
        esac

        # requested scope outside the intersection is dropped without an error
        exchange server "$MCP_TOKEN" "scope=mcp:read bogus:scope"
        dropped="$(body_json scope)"
        if [ "$H_STATUS" = 200 ] && [ "$dropped" = "mcp:read" ]; then
            pass "F-002 AC-12" "requested 'mcp:read bogus:scope' -> scope 'mcp:read' (bogus:scope dropped)"
        else
            fail "F-002 AC-12" "requested 'mcp:read bogus:scope' -> $H_STATUS scope '$dropped' error=$(body_json error)"
        fi
        # resource / audience exactly the REST audience is processed as before
        exchange server "$MCP_TOKEN" "resource=$REST_AUDIENCE" "audience=$REST_AUDIENCE"
        if [ "$H_STATUS" = 200 ]; then
            pass "F-002 AC-24" "resource and audience equal to the REST audience -> processed as before (200)"
        else
            fail "F-002 AC-24" "resource=$REST_AUDIENCE -> $H_STATUS error=$(body_json error)"
        fi
    else
        fail "F-002 AC-8" "exchange by $MCP_SERVER_ID -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        echo "  invalid_grant may mean: the test user lacks TOOLPERMISSION_MCP, or exchangeFrom of $MCP_SERVER_ID"
        echo "  does not contain $MCP_RESOURCE exactly. unauthorized_client: no exchangeFrom or no exchange grant."
    fi
fi

# --- 5. REST with the exchanged token --------------------------------------------------
step "5) REST API with the exchanged token"
if [ "$HAVE_EX" = 1 ]; then
    http_req -H "Authorization: Bearer $EX_TOKEN" -H "Accept: application/json" "$API_URL"
    if [ "$H_STATUS" = 200 ]; then
        who="$(jp person.authorityName <"$WORK/body")"
        pass "F-001 AC-18" "REST API accepts a token with aud $REST_AUDIENCE -> 200, user $who"
        [ "$who" = "<missing>" ] && fail "F-002 AC-10" "response has no person.authorityName"
        [ "$(hdr_get x-edu-authenticated)" = "false" ] && fail "F-001 AC-18" "answered as guest (X-Edu-Authenticated: false)"
    else
        fail "F-001 AC-18" "REST API answered $H_STATUS for the exchanged token, expected 200"
    fi
else
    info "F-001 AC-18" "skipped, no exchanged token"
fi

# --- 6. negative token exchanges -----------------------------------------------------
step "6) negative token exchange requests"

exchange other "$MCP_TOKEN"
expect_error "F-002 AC-18" "$OTHER_SERVER_ID exchanges the token issued for $MCP_RESOURCE" invalid_grant

exchange none "$MCP_TOKEN" "client_id=$MCP_CLIENT_ID"
expect_error "F-002 AC-21" "public client $MCP_CLIENT_ID (no client authentication) exchanges" invalid_client
if [ "$H_STATUS" = 401 ] && [ "$(body_json error)" = "<missing>" ]; then
    info "F-002 AC-21" "401 without an oauth2 error body: the entry point answered before the provider ran"
fi

exchange server "$MCP_TOKEN" "actor_token=$MCP_TOKEN" "actor_token_type=$ACCESS_TOKEN_TYPE"
expect_error "F-002 AC-22" "request with actor_token" invalid_request

exchange server "$MCP_TOKEN" "requested_token_type=$JWT_TOKEN_TYPE"
expect_error "F-002 AC-23" "requested_token_type jwt" invalid_request

exchange server "$MCP_TOKEN" "resource=$MCP_RESOURCE"
expect_error "F-002 AC-24" "resource other than the REST audience" invalid_target

exchange server "$MCP_TOKEN" "audience=$MCP_RESOURCE"
expect_error "F-002 AC-24" "audience other than the REST audience" invalid_target

token_post server "grant_type=$EXCHANGE_GRANT" "subject_token=$MCP_TOKEN" "subject_token_type=$JWT_TOKEN_TYPE"
expect_error "F-002 AC-25" "subject_token_type jwt" invalid_request

exchange server "not-a-token-$(python3 -I -c 'import os; print(os.urandom(8).hex())')"
expect_error "F-002 AC-16" "bogus subject token" invalid_grant

exchange server "$MCP_TOKEN" "scope=bogus:scope"
if [ "$NO_TOOLPERMISSION" = 1 ]; then
    # the tool permission is checked before the scope intersection (F-002 AC-38), so this user gets invalid_grant
    expect_error "F-002 AC-28" "only a scope outside the intersection, user without the tool permission" invalid_grant
    info "F-002 AC-38" "checked only in the writer run, because the tool permission is checked before the scope intersection"
else
    expect_error "F-002 AC-38" "only a scope outside the intersection" invalid_scope
fi

# --- 7. guest ---------------------------------------------------------------------
step "7) REST API without a token"
http_req -H "Accept: application/json" "$API_URL"
guest_header="$(hdr_get x-edu-authenticated)"
echo "  status $H_STATUS, X-Edu-Authenticated: ${guest_header:-<absent>}"
if [ "$guest_header" = false ]; then
    pass "guest" "no token -> X-Edu-Authenticated: false (status $H_STATUS)"
else
    fail "guest" "no token -> X-Edu-Authenticated is '${guest_header:-<absent>}' (status $H_STATUS), expected false"
fi

# --- 8. measurement -----------------------------------------------------------------
step "8) server side state of $BEARER_CALLS bearer calls"

metrics_snapshot() {
    [ -n "$METRICS_CMD" ] || return 1
    bash -c "$METRICS_CMD" >"$1" 2>/dev/null && [ -s "$1" ]
}

metrics_delta() { # before after pattern
    python3 -I -c '
import re, sys
pattern = re.compile(sys.argv[3], re.I)
line = re.compile(r"^(.*\S)\s+(-?[0-9.]+(?:[eE][-+]?[0-9]+)?|NaN|[-+]Inf)\s*$")
def load(path):
    data = {}
    for raw in open(path, errors="replace"):
        if raw.startswith("#"):
            continue
        m = line.match(raw.rstrip("\n"))
        if m and pattern.search(m.group(1)):
            data[m.group(1)] = m.group(2)
    return data
before, after = load(sys.argv[1]), load(sys.argv[2])
keys = sorted(set(before) | set(after))
if not keys:
    print("  (no metric matches %s)" % sys.argv[3])
for key in keys[:80]:
    b, a = before.get(key), after.get(key)
    try:
        delta = "%+g" % (float(a) - float(b))
    except (TypeError, ValueError):
        delta = "n/a"
    print("  %-90s %s -> %s (%s)" % (key[:90], b, a, delta))
if len(keys) > 80:
    print("  ... %d more" % (len(keys) - 80))
' "$1" "$2" "$3"
}

# summed delta (after - before) of all series whose name matches both the cache pattern and the entry pattern;
# a series that is missing before counts as 0; prints "none" if no series matches, else the sum
metrics_delta_sum() { # before after cache-pattern entry-pattern
    python3 -I -c '
import re, sys
cache = re.compile(sys.argv[3], re.I)
entry = re.compile(sys.argv[4], re.I)
line = re.compile(r"^(.*\S)\s+(-?[0-9.]+(?:[eE][-+]?[0-9]+)?)\s*$")
def load(path):
    data = {}
    for raw in open(path, errors="replace"):
        if raw.startswith("#"):
            continue
        m = line.match(raw.rstrip("\n"))
        if m and cache.search(m.group(1)) and entry.search(m.group(1)):
            data[m.group(1)] = float(m.group(2))
    return data
before, after = load(sys.argv[1]), load(sys.argv[2])
keys = set(before) | set(after)
if not keys:
    print("none")
else:
    print("%g" % sum(after.get(k, 0.0) - before.get(k, 0.0) for k in keys))
' "$1" "$2" "$3" "$4"
}

if [ "$HAVE_EX" != 1 ]; then
    info "measurement" "skipped, no exchanged token"
else
    have_metrics=0
    if metrics_snapshot "$WORK/metrics_before"; then
        have_metrics=1
    else
        info "measurement" "METRICS_CMD empty or failed, metrics skipped (the call and cookie counts still run)"
    fi
    declare -A codes=()
    cookies=0
    renewed=0
    for ((i = 1; i <= BEARER_CALLS; i++)); do
        if [ $((EX_EXP - $(now))) -lt 20 ]; then
            if fresh_exchange; then renewed=$((renewed + 1)); else fail "measurement" "re-exchange failed"; break; fi
        fi
        http_req -H "Authorization: Bearer $EX_TOKEN" -H "Accept: application/json" "$API_URL"
        codes[$H_STATUS]=$(( ${codes[$H_STATUS]:-0} + 1 ))
        grep -qi '^set-cookie:.*JSESSIONID' "$WORK/hdr" && cookies=$((cookies + 1))
    done
    summary=""
    for c in "${!codes[@]}"; do summary+=" $c x${codes[$c]}"; done
    info "measurement" "$BEARER_CALLS REST calls with one exchanged token (re-exchanges: $renewed), statuses:$summary"
    info "measurement" "responses with Set-Cookie JSESSIONID: $cookies of $BEARER_CALLS"
    if [ "$cookies" = 0 ]; then
        pass "F-004 AC-2" "no response of $BEARER_CALLS bearer calls carried Set-Cookie JSESSIONID"
    else
        fail "F-004 AC-2" "$cookies of $BEARER_CALLS bearer calls carried Set-Cookie JSESSIONID, expected 0"
    fi
    if [ "$have_metrics" = 1 ] && metrics_snapshot "$WORK/metrics_after"; then
        echo "  hazelcast ticket caches (name pattern ticketsCache|usernameToTicketIdCache):"
        metrics_delta "$WORK/metrics_before" "$WORK/metrics_after" 'ticketsCache|usernameToTicketIdCache'
        echo "  owned entry counts (name pattern owned.?entr|entry.?count):"
        metrics_delta "$WORK/metrics_before" "$WORK/metrics_after" 'owned.?entr|entry.?count'
        echo "  tomcat and session metrics (name pattern tomcat|session):"
        metrics_delta "$WORK/metrics_before" "$WORK/metrics_after" 'tomcat|session'
        if ! grep -qiE 'ticketsCache|usernameToTicketIdCache' "$WORK/metrics_after"; then
            echo "  no metric mentions the ticket caches; hazelcast metric names present:"
            grep -v '^#' "$WORK/metrics_after" | grep -i hazelcast | sed 's/[{ ].*//' | sort -u | head -n 15 | sed 's/^/    /'
        fi
        # before F-004 every call added one entry to each ticket cache; other users may log in meanwhile, so the
        # limit is a tenth of the calls
        cache_delta="$(metrics_delta_sum "$WORK/metrics_before" "$WORK/metrics_after" \
            'ticketsCache|usernameToTicketIdCache' 'owned.?entr|entry.?count|entries|size')"
        if [ "$cache_delta" = none ]; then
            info "F-004 AC-9" "ticket cache check skipped, no entry count metric of ticketsCache or usernameToTicketIdCache"
        elif awk -v d="$cache_delta" -v n="$BEARER_CALLS" 'BEGIN { exit !(d < n / 10) }'; then
            pass "F-004 AC-9" "summed entry delta of the ticket caches after $BEARER_CALLS bearer calls: $cache_delta (limit: < $BEARER_CALLS/10, was +$BEARER_CALLS before F-004)"
        else
            fail "F-004 AC-9" "summed entry delta of the ticket caches after $BEARER_CALLS bearer calls: $cache_delta, expected < $BEARER_CALLS/10"
        fi
    elif [ "$have_metrics" = 1 ]; then
        info "measurement" "metrics after the calls could not be read"
    else
        info "F-004 AC-9" "ticket cache check skipped, no metrics"
    fi
fi

# --- 8b. a browser session sent along -----------------------------------------------------
step "8b) a browser session sent along with a REST bearer token"

VALIDATE_URL="$REPO_BASE/rest/authentication/v1/validateSession"

# prints "name=value" of the JSESSIONID of the last response, empty if it set none (the value is never printed by the script)
session_cookie() { grep -i '^set-cookie:' "$WORK/hdr" 2>/dev/null | grep -io 'JSESSIONID=[^;[:space:]]*' | tail -n 1; }

if [ "$HAVE_EX" != 1 ]; then
    info "F-004 AC-14" "skipped, no exchanged token"
else
    # a guest session without credentials: the call of step 7, else validateSession
    http_req -H "Accept: application/json" "$API_URL"
    COOKIE="$(session_cookie)"
    if [ -z "$COOKIE" ]; then
        http_req -H "Accept: application/json" "$VALIDATE_URL"
        COOKIE="$(session_cookie)"
    fi
    if [ -z "$COOKIE" ]; then
        info "F-004 AC-14" "skipped, the guest calls set no JSESSIONID cookie, no browser session to send along"
    else
        http_req -H "Cookie: $COOKIE" -H "Accept: application/json" "$VALIDATE_URL"
        cookie_status="$(body_json statusCode)"
        cookie_user="$(body_json authorityName)"
        info "F-004 AC-14" "cookie session alone: HTTP $H_STATUS statusCode=$cookie_status authorityName=$cookie_user"

        if [ $((EX_EXP - $(now))) -lt 20 ]; then
            fresh_exchange || fail "F-004 AC-14" "re-exchange failed"
        fi
        http_req -H "Cookie: $COOKIE" -H "Authorization: Bearer $EX_TOKEN" -H "Accept: application/json" "$VALIDATE_URL"
        both_status="$(body_json statusCode)"
        both_user="$(body_json authorityName)"
        both_cookie="$(session_cookie)"
        info "F-004 AC-14" "cookie and bearer token: HTTP $H_STATUS statusCode=$both_status authorityName=$both_user"
        # the user of the token is the one the REST call of step 5 answered with; without it the answer must at least
        # differ from the identity of the cookie session
        token_user="${who:-<missing>}"
        if [ "$token_user" != "<missing>" ]; then
            if [ "$both_status" = OK ] && [ "$both_user" = "$token_user" ]; then
                pass "F-004 AC-14" "cookie and bearer token are answered as the user of the token ($token_user)"
            else
                fail "F-004 AC-14" "cookie and bearer token: statusCode=$both_status authorityName=$both_user, expected OK and the token user '$token_user'"
            fi
        elif [ "$both_status" = OK ] && [ "$both_user" != "<missing>" ] && [ "$both_user" != "$cookie_user" ]; then
            pass "F-004 AC-14" "cookie and bearer token are answered as another user than the cookie session ($both_user instead of $cookie_user)"
        else
            fail "F-004 AC-14" "cookie and bearer token: statusCode=$both_status authorityName=$both_user, expected OK and not the cookie identity '$cookie_user'"
        fi
        if [ -z "$both_cookie" ]; then
            pass "F-004 AC-14" "the response to cookie and bearer token carries no Set-Cookie JSESSIONID"
        else
            fail "F-004 AC-14" "the response to cookie and bearer token carries Set-Cookie JSESSIONID"
        fi

        http_req -H "Cookie: $COOKIE" -H "Accept: application/json" "$VALIDATE_URL"
        after_status="$(body_json statusCode)"
        after_user="$(body_json authorityName)"
        if [ "$after_status" = "$cookie_status" ] && [ "$after_user" = "$cookie_user" ]; then
            pass "F-004 AC-14" "cookie session unchanged afterwards: statusCode=$after_status authorityName=$after_user"
        else
            fail "F-004 AC-14" "cookie session changed: before statusCode=$cookie_status authorityName=$cookie_user, after statusCode=$after_status authorityName=$after_user"
        fi
    fi
fi

# --- 8c. REST token outside the REST API ---------------------------------------------------
step "8c) REST token on preview, download and other paths, in the parameter, with a malformed header"

# a node id that need not exist: the check is about the authentication of the request, not about the content
PROBE_NODE="${PROBE_NODE:--home-}"
PREVIEW_URL="$REPO_BASE/preview?nodeId=$PROBE_NODE"
DOWNLOAD_URL="$REPO_BASE/eduservlet/download?nodeId=$PROBE_NODE"
OTHER_URL="$REPO_BASE/search"
RENDER_URL="$REPO_BASE/eduservlet/render?nodeId=$PROBE_NODE"

# the last response must be a 401 with the bearer challenge
expect_invalid_token() {
    local ac="$1" what="$2" challenge
    challenge="$(hdr_get www-authenticate)"
    if [ "$H_STATUS" = 401 ] && [ "$challenge" = 'Bearer error="invalid_token"' ]; then
        pass "$ac" "$what -> 401 $challenge"
    else
        fail "$ac" "$what: expected 401 and 'Bearer error=\"invalid_token\"', got status $H_STATUS, WWW-Authenticate '${challenge:-<absent>}'"
    fi
}

if [ "$HAVE_EX" != 1 ]; then
    info "F-008 AC-2" "skipped, no exchanged token"
else
    if [ $((EX_EXP - $(now))) -lt 20 ]; then
        fresh_exchange || fail "F-008 AC-2" "re-exchange failed"
    fi

    # the REST token in the header on /preview and /eduservlet/download: answered, without a session
    for target in "$PREVIEW_URL" "$DOWNLOAD_URL"; do
        http_req -H "Authorization: Bearer $EX_TOKEN" "$target"
        if [ "$H_STATUS" = 401 ]; then
            fail "F-008 AC-2" "REST token at ${target%%\?*} was refused with 401 (WWW-Authenticate '$(hdr_get www-authenticate)')"
        elif [ -n "$(session_cookie)" ]; then
            fail "F-008 AC-2" "the response from ${target%%\?*} to the REST token carries Set-Cookie JSESSIONID (status $H_STATUS)"
        else
            pass "F-008 AC-2" "REST token at ${target%%\?*} is answered (status $H_STATUS) without Set-Cookie JSESSIONID"
        fi
    done

    # every other path of the authentication filters refuses it
    for target in "$OTHER_URL" "$RENDER_URL"; do
        http_req -H "Authorization: Bearer $EX_TOKEN" "$target"
        expect_invalid_token "F-008 AC-4" "REST token at ${target%%\?*}"
    done

    # the REST token in the accessToken parameter, also on the two paths that accept it in the header
    for target in "$PREVIEW_URL" "$DOWNLOAD_URL" "$OTHER_URL?x=1"; do
        sep='?'; case "$target" in *\?*) sep='&' ;; esac
        http_req "$target${sep}accessToken=$EX_TOKEN"
        expect_invalid_token "F-008 AC-43" "REST token in the accessToken parameter at ${target%%\?*}"
    done

    # a bearer scheme without the space
    http_req -H "Authorization: Bearer$EX_TOKEN" -H "Accept: application/json" "$API_URL"
    expect_invalid_token "F-008 AC-8" "Bearer<token> without a space at the REST API"
    # a JSESSIONID may be set (empty container session of the filters before the login, as on any anonymous request);
    # it must not carry an identity: neither the test user nor a guest login made by the header
    malformed_cookie="$(session_cookie)"
    if [ -z "$malformed_cookie" ]; then
        pass "F-008 AC-8" "the response to a malformed bearer header sets no JSESSIONID, no session to inspect"
    else
        http_req -H "Cookie: $malformed_cookie" -H "Accept: application/json" "$VALIDATE_URL"
        malformed_status="$(body_json statusCode)"
        malformed_user="$(body_json authorityName)"
        case "$malformed_user" in
            ""|null|"<missing>")
                pass "F-008 AC-8" "a session made for a malformed bearer header carries no identity (statusCode=$malformed_status authorityName=$malformed_user)" ;;
            *)
                fail "F-008 AC-8" "a session made for a malformed bearer header carries an identity: statusCode=$malformed_status authorityName=$malformed_user" ;;
        esac
    fi
fi

# --- 9. revocation --------------------------------------------------------------------
step "9) revocation as $MCP_CLIENT_CONFIDENTIAL_ID and its cascade"

# token; no subshell, so H_STATUS (status of the introspection request itself) is available to the caller; sets INTROSPECT_ACTIVE
introspect_active() {
    oauth_post "$INTROSPECT_URL" server "token=$1" "token_type_hint=access_token"
    INTROSPECT_ACTIVE="$(body_json active)"
}

# an unknown random token introspected as the MCP server: RFC 7662 expects 200 and active=false
unknown_introspection() {
    introspect_active "unknown-$(python3 -I -c 'import os; print(os.urandom(8).hex())')"
    if [ "$H_STATUS" = 200 ] && [ "$INTROSPECT_ACTIVE" = false ]; then
        pass "introspection" "unknown token as $MCP_SERVER_ID -> 200 active=false"
    else
        fail "introspection" "unknown token as $MCP_SERVER_ID -> status $H_STATUS active=$INTROSPECT_ACTIVE, expected 200 active=false"
    fi
}

random_b64() { python3 -I -c 'import base64,os; print(base64.urlsafe_b64encode(os.urandom(int(__import__("sys").argv[1]))).decode().rstrip("="))' "$1"; }

# second authorization (PKCE, client_secret_basic at the token endpoint) as the confidential client, exchange of
# its access token by the MCP server, revocation of that access token by its own client
revocation_checks() {
    local verifier2 challenge2 authorize2 code2 conf_token conf_refresh ex_token ex_exp ex_resp active left

    verifier2="$(random_b64 32)"
    challenge2="$(python3 -I -c '
import base64, hashlib, sys
print(base64.urlsafe_b64encode(hashlib.sha256(sys.argv[1].encode()).digest()).decode().rstrip("="))
' "$verifier2")"
    state="$(random_b64 12)"
    authorize2="$AUTHORIZE_URL?response_type=code"
    authorize2+="&client_id=$(urlencode "$MCP_CLIENT_CONFIDENTIAL_ID")"
    authorize2+="&redirect_uri=$(urlencode "$REDIRECT_URI")"
    authorize2+="&scope=$(urlencode "$SCOPE")"
    authorize2+="&state=$state"
    authorize2+="&code_challenge=$challenge2&code_challenge_method=S256"
    authorize2+="&resource=$(urlencode "$MCP_RESOURCE")"

    echo "second login, as $MCP_CLIENT_CONFIDENTIAL_ID (the revoke endpoint needs an authenticated client):"
    await_redirect "$authorize2"
    if [ -z "$redirected" ]; then
        fail "F-002 AC-35" "no authorization response received for $MCP_CLIENT_CONFIDENTIAL_ID, revocation not checked"
        return
    fi
    if [ -n "$(qparam "$redirected" error)" ]; then
        fail "F-002 AC-35" "authorization of $MCP_CLIENT_CONFIDENTIAL_ID refused: error=$(qparam "$redirected" error) description=$(qparam "$redirected" error_description)"
        echo "  check the JSON of $MCP_CLIENT_CONFIDENTIAL_ID in the header of this script (resources, scopes, redirect uri)"
        return
    fi
    code2="$(qparam "$redirected" code)"
    if [ -z "$code2" ] || [ "$(qparam "$redirected" state)" != "$state" ]; then
        fail "F-002 AC-35" "no code or wrong state in the redirect for $MCP_CLIENT_CONFIDENTIAL_ID, revocation not checked"
        return
    fi

    token_post confidential "grant_type=authorization_code" "code=$code2" "redirect_uri=$REDIRECT_URI" \
        "code_verifier=$verifier2"
    conf_token="$(body_json access_token)"
    conf_refresh="$(body_json refresh_token)"
    if [ "$H_STATUS" != 200 ] || [ "$conf_token" = "<missing>" ]; then
        fail "F-002 AC-35" "code exchange as $MCP_CLIENT_CONFIDENTIAL_ID -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        return
    fi
    [ "$conf_refresh" = "<missing>" ] && conf_refresh=""
    info "F-002 AC-35" "code exchange as $MCP_CLIENT_CONFIDENTIAL_ID (client_secret_basic + PKCE) -> 200, aud $(claim "$conf_token" aud), refresh token: $([ -n "$conf_refresh" ] && echo yes || echo no)"

    exchange server "$conf_token"
    ex_token="$(body_json access_token)"
    if [ "$H_STATUS" != 200 ] || [ "$ex_token" = "<missing>" ]; then
        fail "F-002 AC-35" "exchange of the token of $MCP_CLIENT_CONFIDENTIAL_ID by $MCP_SERVER_ID -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        return
    fi
    ex_exp="$(claim "$ex_token" exp)"
    introspect_active "$ex_token"
    active="$INTROSPECT_ACTIVE"
    if [ "$H_STATUS" = 200 ] && [ "$active" = true ]; then
        info "F-002 AC-35" "before revocation: introspection of the exchanged token as $MCP_SERVER_ID -> active=true"
    else
        info "F-002 AC-35" "before revocation: introspection -> status $H_STATUS active=$active error=$(body_json error)"
    fi

    oauth_post "$REVOKE_URL" confidential "token=$conf_token" "token_type_hint=access_token"
    if [ "$H_STATUS" != 200 ]; then
        fail "F-002 AC-35" "revocation of the access token by $MCP_CLIENT_CONFIDENTIAL_ID -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        return
    fi
    info "F-002 AC-35" "access token revoked by $MCP_CLIENT_CONFIDENTIAL_ID -> 200"

    introspect_active "$ex_token"
    active="$INTROSPECT_ACTIVE"
    if [ "$H_STATUS" = 200 ] && [ "$active" = false ]; then
        pass "F-002 AC-35" "exchanged token is inactive after the revocation of its origin (cascade)"
    else
        fail "F-002 AC-35" "exchanged token after revocation: status $H_STATUS active=$active, expected active=false"
    fi

    exchange server "$conf_token"
    expect_error "F-002 AC-17" "exchange with the revoked subject token" invalid_grant

    http_req -H "Authorization: Bearer $ex_token" -H "Accept: application/json" "$API_URL"
    left=$((ex_exp - $(now)))
    info "revocation window" "REST call with the previously exchanged token -> $H_STATUS, ${left}s of lifetime left" \
        "(accepted: 200 until exp, at most 5 minutes)"

    # the refresh token variant of AC-35 (revoking the refresh token) would need a third browser login and is not run
    if [ -n "$conf_refresh" ]; then
        info "F-002 AC-35" "not checked: cascade when the refresh token is revoked instead of the access token"
    fi
}

if [ "$SKIP_REVOCATION" = 1 ]; then
    info "F-002 AC-35" "skipped, SKIP_REVOCATION=1"
elif [ "$NO_TOOLPERMISSION" = 1 ] || [ "$HAVE_EX" != 1 ]; then
    info "F-002 AC-35" "skipped, no exchanged token"
    unknown_introspection
else
    unknown_introspection
    info "F-002 AC-35" "known gap: a public client ($MCP_CLIENT_ID) cannot revoke at all, the revoke endpoint needs client authentication"
    revocation_checks
fi

# --- 10. Client ID Metadata Document client ---------------------------------------------
step "10) Client ID Metadata Document client (plays Claude Code): $CIMD_CLIENT_ID"

# authorize url of the CIMD client; args: client_id redirect_uri resource (empty = none) with_challenge (1/0) challenge
cimd_url() {
    local url="$AUTHORIZE_URL?response_type=code&client_id=$(urlencode "$1")&redirect_uri=$(urlencode "$2")&state=cimd-check"
    [ -n "$3" ] && url+="&resource=$(urlencode "$3")"
    [ "$4" = 1 ] && url+="&code_challenge=$5&code_challenge_method=S256"
    printf '%s' "$url"
}

# the request must be answered with 400 and no Location header (error page, no redirect); another answer, e.g. a redirect
# to the login page, is INFO because then the validation happens after the login
expect_error_page() { # url ac what
    http_req "$1"
    local loc
    loc="$(hdr_get location)"
    if [ "$H_STATUS" = 400 ] && [ -z "$loc" ]; then
        pass "$2" "$3 -> 400 without Location"
    elif [ "$H_STATUS" = 400 ]; then
        fail "$2" "$3 -> 400 but with Location: $loc"
    elif [[ "$H_STATUS" =~ ^3 ]] || [ "$H_STATUS" = 200 ]; then
        info "$2" "$3 -> $H_STATUS, Location: ${loc:-<none>} (not checked: validation seems to run after the login)"
    else
        fail "$2" "$3 -> $H_STATUS, expected 400 without Location"
    fi
}

# the request must be answered with a redirect to the redirect uri carrying error=$2 and iss=$ISSUER_CIMD
expect_error_redirect() { # url error ac_error ac_iss what
    http_req "$1"
    local loc err iss
    loc="$(hdr_get location)"
    if ! [[ "$H_STATUS" =~ ^3 ]]; then
        if [ "$H_STATUS" = 200 ]; then
            info "$3" "$5 -> 200 (not checked: validation seems to run after the login)"
        else
            fail "$3" "$5 -> $H_STATUS, expected a redirect with error=$2"
        fi
        return
    fi
    case "$loc" in
        "$REDIRECT_URI"*) ;;
        *) info "$3" "$5 -> $H_STATUS, Location: ${loc:-<none>} (not the redirect uri, not checked: validation seems to run after the login)"
           return ;;
    esac
    err="$(qparam "$loc" error)"
    iss="$(qparam "$loc" iss)"
    if [ "$err" = "$2" ]; then
        pass "$3" "$5 -> redirect with error=$err"
    else
        fail "$3" "$5 -> redirect with error='$err', expected $2"
    fi
    if [ "$iss" = "$ISSUER_CIMD" ]; then
        pass "$4" "$5 -> iss equals the issuer"
    else
        fail "$4" "$5 -> iss is '${iss:-<absent>}', expected '$ISSUER_CIMD'"
    fi
}

# introspection of a token as the MCP server after the authorization was revoked: active=false expected; INFO if the
# server may not introspect tokens of another client
expect_inactive() { # token what
    introspect_active "$1"
    if [ "$H_STATUS" = 200 ] && [ "$INTROSPECT_ACTIVE" = false ]; then
        pass "F-005 AC-51" "$2 -> introspection as $MCP_SERVER_ID: active=false"
    elif [ "$H_STATUS" = 200 ] && [ "$INTROSPECT_ACTIVE" = true ]; then
        fail "F-005 AC-51" "$2 -> introspection as $MCP_SERVER_ID: active=true, expected false"
    else
        info "F-005 AC-51" "$2 -> introspection as $MCP_SERVER_ID: status $H_STATUS active=$INTROSPECT_ACTIVE error=$(body_json error) (not checked)"
    fi
}

cimd_checks() {
    local flag methods cv cc url loc ctok crefresh cscope caud resp_scope ex rtok nrefresh nrefresh2 old_refresh etok

    # a) metadata
    http_req -H "Host: $HOST_HEADER" -H "Accept: application/json" "$DISC_URL"
    cp "$WORK/body" "$WORK/disc_cimd.json"
    ISSUER_CIMD="$(jp issuer <"$WORK/disc_cimd.json")"
    [ "$ISSUER_CIMD" = "<missing>" ] && ISSUER_CIMD="$ISSUER"
    flag="$(jp client_id_metadata_document_supported <"$WORK/disc_cimd.json")"
    methods="$(jp token_endpoint_auth_methods_supported <"$WORK/disc_cimd.json")"
    if [ "$flag" != true ]; then
        info "F-005 AC-56" "client_id_metadata_document_supported is $flag: no CIMD entry seems to be configured (REPOSITORY_SERVICE_OAUTH2_CIMD_*), rest of step 10 skipped"
        return
    fi
    pass "F-005 AC-56" "client_id_metadata_document_supported = true"
    case " $methods " in
        *" none "*) pass "F-005 AC-56" "token_endpoint_auth_methods_supported contains none ($methods)" ;;
        *) fail "F-005 AC-56" "token_endpoint_auth_methods_supported has no none ($methods)" ;;
    esac
    if [ "$(jp authorization_response_iss_parameter_supported <"$WORK/disc_cimd.json")" = true ]; then
        pass "F-005 AC-37" "authorization_response_iss_parameter_supported = true"
    else
        fail "F-005 AC-37" "authorization_response_iss_parameter_supported is $(jp authorization_response_iss_parameter_supported <"$WORK/disc_cimd.json"), expected true"
    fi

    cv="$(random_b64 32)"
    cc="$(python3 -I -c '
import base64, hashlib, sys
print(base64.urlsafe_b64encode(hashlib.sha256(sys.argv[1].encode()).digest()).decode().rstrip("="))
' "$cv")"

    # b) validation without a browser (curl does not follow redirects)
    echo "validation without login (an answer that redirects to the login page is INFO, the order of validation differs then):"
    expect_error_page "$(cimd_url "https://cimd-unlisted.example.org/client" "$REDIRECT_URI" "$MCP_RESOURCE" 1 "$cc")" \
        "F-005 AC-5, AC-31" "authorize with an https client_id that is not listed"
    expect_error_page "$(cimd_url "$CIMD_CLIENT_ID" "http://127.0.0.1:$CALLBACK_PORT/other" "$MCP_RESOURCE" 1 "$cc")" \
        "F-005 AC-28" "authorize with a redirect_uri path that the document does not list"
    expect_error_redirect "$(cimd_url "$CIMD_CLIENT_ID" "$REDIRECT_URI" "" 1 "$cc")" invalid_target "F-005 AC-30" "F-005 AC-36" \
        "authorize without resource"
    expect_error_redirect "$(cimd_url "$CIMD_CLIENT_ID" "$REDIRECT_URI" "$MCP_RESOURCE" 0 "")" invalid_request "F-005 AC-29" "F-005 AC-35" \
        "authorize without code_challenge"

    # c) browser flow: no scope parameter, the scopes of the entry apply
    state="$(random_b64 12)"
    url="$AUTHORIZE_URL?response_type=code&client_id=$(urlencode "$CIMD_CLIENT_ID")&redirect_uri=$(urlencode "$REDIRECT_URI")"
    url+="&state=$state&code_challenge=$cc&code_challenge_method=S256&resource=$(urlencode "$MCP_RESOURCE")"
    info "F-005 AC-33" "third login as the test user: please note whether the consent page appeared (the script cannot see it; it must appear every time, also after earlier consent)"
    await_redirect "$url"
    if [ -z "$redirected" ]; then
        fail "F-005 AC-32" "no authorization response received, rest of step 10 skipped"
        return
    fi
    if [ -n "$(qparam "$redirected" error)" ]; then
        fail "F-005 AC-32" "authorization without scope refused: error=$(qparam "$redirected" error) description=$(qparam "$redirected" error_description)"
        echo "  check REPOSITORY_SERVICE_OAUTH2_CIMD_* (clientId, resources, scopes) and outbound https to the host of $CIMD_CLIENT_ID"
        return
    fi
    pass "F-005 AC-32" "authorization without a scope parameter accepted"
    if [ "$(qparam "$redirected" iss)" = "$ISSUER_CIMD" ]; then
        pass "F-005 AC-34" "authorization response carries iss = the issuer"
    else
        fail "F-005 AC-34" "iss of the authorization response is '$(qparam "$redirected" iss)', expected '$ISSUER_CIMD'"
    fi
    code="$(qparam "$redirected" code)"
    if [ -z "$code" ] || [ "$(qparam "$redirected" state)" != "$state" ]; then
        fail "F-005 AC-34" "no code or wrong state in the redirect, rest of step 10 skipped"
        return
    fi
    info "F-005 AC-34" "code received, state ok"

    # d) code exchange without client authentication
    token_post none "grant_type=authorization_code" "client_id=$CIMD_CLIENT_ID" "code=$code" \
        "redirect_uri=$REDIRECT_URI" "code_verifier=$cv" "resource=$MCP_RESOURCE"
    ctok="$(body_json access_token)"
    crefresh="$(body_json refresh_token)"
    resp_scope="$(body_json scope)"
    if [ "$H_STATUS" != 200 ] || [ "$ctok" = "<missing>" ]; then
        fail "F-005 AC-43" "code exchange without client authentication -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        return
    fi
    pass "F-005 AC-43" "code exchange without client authentication (none, PKCE) -> 200, access token length ${#ctok}"
    echo "  claims:"
    show_claims "$ctok"
    caud="$(claim "$ctok" aud)"
    if [ "$caud" = "$MCP_RESOURCE" ]; then
        pass "F-005 AC-47" "aud is exactly $MCP_RESOURCE"
    else
        fail "F-005 AC-47" "aud is '$caud', expected only '$MCP_RESOURCE'"
    fi
    cscope="$(claim "$ctok" scope)"
    echo "  scope: $cscope (response: $resp_scope)"
    case " $cscope " in
        *" mcp:read "*) pass "F-005 AC-47" "scope '$cscope' contains mcp:read" ;;
        *) fail "F-005 AC-47" "scope '$cscope' does not contain mcp:read" ;;
    esac
    if [ "$crefresh" = "<missing>" ]; then
        fail "F-005 AC-49" "no refresh token in the code exchange response, refresh checks skipped"
        crefresh=""
    else
        pass "F-005 AC-49" "refresh token received"
    fi

    if [ -n "$crefresh" ]; then
        token_post none "grant_type=refresh_token" "client_id=$CIMD_CLIENT_ID" "refresh_token=$crefresh"
        expect_error "F-005 AC-46" "refresh without resource" invalid_target
    fi

    # e) token exchange by the MCP server
    etok=""
    if [ "$NO_TOOLPERMISSION" = 1 ]; then
        info "F-002 AC-8" "token exchange of the CIMD token skipped, NO_TOOLPERMISSION=1"
    else
        exchange server "$ctok"
        etok="$(body_json access_token)"
        if [ "$H_STATUS" = 200 ] && [ "$etok" != "<missing>" ]; then
            pass "F-002 AC-8" "exchange of the CIMD access token by $MCP_SERVER_ID -> 200"
            if [ "$(claim "$etok" aud)" = "$REST_AUDIENCE" ]; then
                pass "F-002 AC-9" "aud of the exchanged token is only $REST_AUDIENCE"
            else
                fail "F-002 AC-9" "aud of the exchanged token is '$(claim "$etok" aud)', expected only '$REST_AUDIENCE'"
            fi
        else
            etok=""
            fail "F-002 AC-8" "exchange of the CIMD access token -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        fi
    fi

    # f) refresh rotation and reuse detection
    if [ -z "$crefresh" ]; then
        info "F-005 AC-51" "skipped, no refresh token"
        return
    fi
    old_refresh="$crefresh"
    token_post none "grant_type=refresh_token" "client_id=$CIMD_CLIENT_ID" "refresh_token=$old_refresh" "resource=$MCP_RESOURCE"
    rtok="$(body_json access_token)"
    nrefresh="$(body_json refresh_token)"
    if [ "$H_STATUS" != 200 ] || [ "$rtok" = "<missing>" ]; then
        fail "F-005 AC-49" "refresh with resource -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        return
    fi
    ctok="$rtok"
    if [ "$nrefresh" != "<missing>" ] && [ "$nrefresh" != "$old_refresh" ]; then
        pass "F-005 AC-49" "refresh with resource -> 200, a new refresh token that differs from the old one (rotation)"
    else
        fail "F-005 AC-49" "refresh with resource -> 200, but the refresh token was not rotated"
        return
    fi
    # a second rotation, so that the token reused below is not the one rotated last (F-008 AC-12, AC-47: every rotated token is remembered)
    token_post none "grant_type=refresh_token" "client_id=$CIMD_CLIENT_ID" "refresh_token=$nrefresh" "resource=$MCP_RESOURCE"
    rtok="$(body_json access_token)"
    nrefresh2="$(body_json refresh_token)"
    if [ "$H_STATUS" != 200 ] || [ "$nrefresh2" = "<missing>" ]; then
        fail "F-005 AC-49" "second refresh -> $H_STATUS error=$(body_json error) description=$(body_json error_description)"
        return
    fi
    ctok="$rtok"
    token_post none "grant_type=refresh_token" "client_id=$CIMD_CLIENT_ID" "refresh_token=$old_refresh" "resource=$MCP_RESOURCE"
    expect_error "F-008 AC-47" "refresh with a refresh token that was rotated twice ago" invalid_grant
    token_post none "grant_type=refresh_token" "client_id=$CIMD_CLIENT_ID" "refresh_token=$nrefresh2" "resource=$MCP_RESOURCE"
    expect_error "F-005 AC-51" "refresh with the current refresh token after the reuse (authorization revoked)" invalid_grant
    expect_inactive "$ctok" "CIMD access token after the reuse"
    [ -n "$etok" ] && expect_inactive "$etok" "token exchanged from the CIMD token after the reuse"
}

if [ "$SKIP_CIMD" = 1 ]; then
    info "F-005 AC-56" "step 10 skipped, SKIP_CIMD=1"
else
    cimd_checks
fi

# --- summary -----------------------------------------------------------------------
echo
hr
echo "summary: $PASSES passed, $FAILS failed, $INFOS info"
hr
echo "not covered (need a browser session or other client configurations): revocation of the refresh token, F-001 AC-5 to AC-7, AC-24, AC-25, AC-11 (authorization and"
echo "token request errors), F-001 AC-19, AC-21, AC-22, AC-23, F-002 AC-19, AC-20, AC-14/15/37 with DPoP proofs, F-003 AC-2, AC-4, AC-5, AC-10,"
echo "F-005 AC-1 to AC-4, AC-6 to AC-27 (fetcher, document validation, cache, persistence), AC-44, AC-45, AC-48, AC-50, AC-52 to AC-58."
[ "$FAILS" -gt 255 ] && FAILS=255
exit "$FAILS"
