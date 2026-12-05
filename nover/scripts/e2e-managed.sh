#!/usr/bin/env bash
# End-to-end test of the managed NOVER stack in Linux network namespaces.
# Needs root, PostgreSQL on 127.0.0.1:5432 (NOVER_E2E_PG, default
# postgres://nover:nover-dev@127.0.0.1:5432), ip, nft, openssl, curl, jq,
# python3.
#
#   nve-cli (noverd) ---- nve-rtr ---- nve-srv (nover server, managed)
#                            |
#                        nve-inet (nover-api, https://198.51.100.1:8443)
#
# Everything is real: TLS with certificate verification, the API and its
# database, peer sync and heartbeats, the NOVER tunnel, the kill switch.
# Covers: sign-up and device registration from noverd (production build),
# no_subscription, granting a subscription, connect -> "connected" only
# after the handshake and the connection check through the tunnel, the exit
# IP, no packet leaving the client outside the tunnel, server loss ->
# "reconnecting" with the kill switch blocking, recovery with
# re-verification, disconnect cleanup and logout removing the device.
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d /tmp/nover-e2e.XXXXXX)
chmod 755 "$WORK"
PG=${NOVER_E2E_PG:-postgres://nover:nover-dev@127.0.0.1:5432}
DB=nover_e2e
API=https://198.51.100.1:8443
NS_C=nve-cli NS_R=nve-rtr NS_S=nve-srv NS_I=nve-inet
PASS=0 FAIL=0
PIDS=()
IPC="python3 $ROOT/scripts/noverd-ipc.py $WORK/run/daemon.sock"

c() { ip netns exec "$NS_C" "$@"; }
s() { ip netns exec "$NS_S" "$@"; }
r() { ip netns exec "$NS_R" "$@"; }
i() { ip netns exec "$NS_I" "$@"; }
ok() { echo "  PASS  $*"; PASS=$((PASS + 1)); }
bad() { echo "  FAIL  $*"; FAIL=$((FAIL + 1)); }
check() {
	local d=$1; shift
	if "$@" >/dev/null 2>&1; then ok "$d"; else bad "$d"; fi
}
check_not() {
	local d=$1; shift
	if "$@" >/dev/null 2>&1; then bad "$d"; else ok "$d"; fi
}
wait_until() {
	local t=$1; shift
	local end=$((SECONDS + t))
	while ((SECONDS < end)); do
		"$@" >/dev/null 2>&1 && return 0
		sleep 0.3
	done
	return 1
}
api_cli() { NOVER_DATABASE_URL="$PG/$DB" "$WORK/nover-api" "$@"; }
leaks() { r nft list counter inet e2e leak | awk '/packets/ {print $2}'; }
reset_leaks() { r nft reset counter inet e2e leak >/dev/null; }

cleanup() {
	set +e
	for p in "${PIDS[@]}"; do kill "$p" 2>/dev/null; done
	for p in "${PIDS[@]}"; do wait "$p" 2>/dev/null; done
	c "$WORK/noverd" cleanup >/dev/null 2>&1
	for ns in $NS_C $NS_R $NS_S $NS_I; do ip netns del "$ns" 2>/dev/null; done
	rm -rf /etc/netns/$NS_C
	psql "$PG/postgres" -qc "DROP DATABASE IF EXISTS $DB" >/dev/null 2>&1
	if [ "${KEEP:-0}" = 1 ]; then echo "logs kept in $WORK"; else rm -rf "$WORK"; fi
}
trap cleanup EXIT

echo "== build"
(cd "$ROOT" &&
	CGO_ENABLED=0 go build -trimpath -o "$WORK/nover" ./cmd/nover &&
	CGO_ENABLED=0 go build -trimpath -o "$WORK/nover-api" ./cmd/nover-api &&
	CGO_ENABLED=0 go build -trimpath -ldflags "-X main.version=e2e -X main.apiBase=$API" -o "$WORK/noverd" ./cmd/noverd) || exit 1
chmod 755 "$WORK"/nover*
# Talk to the namespaces directly, never through a proxy from the environment.
unset HTTPS_PROXY HTTP_PROXY ALL_PROXY https_proxy http_proxy all_proxy

echo "== topology"
for ns in $NS_C $NS_R $NS_S $NS_I; do ip netns del "$ns" 2>/dev/null; ip netns add "$ns"; done
ip link add c0 netns $NS_C type veth peer name r-c netns $NS_R
ip link add s0 netns $NS_S type veth peer name r-s netns $NS_R
ip link add i0 netns $NS_I type veth peer name r-i netns $NS_R
c ip addr add 10.0.1.2/24 dev c0
r ip addr add 10.0.1.1/24 dev r-c
s ip addr add 10.0.2.2/24 dev s0
r ip addr add 10.0.2.1/24 dev r-s
i ip addr add 198.51.100.1/24 dev i0
r ip addr add 198.51.100.254/24 dev r-i
for ns in $NS_C $NS_R $NS_S $NS_I; do ip -n "$ns" link set lo up; done
c ip link set c0 up; s ip link set s0 up; i ip link set i0 up
r ip link set r-c up; r ip link set r-s up; r ip link set r-i up
c ip route add default via 10.0.1.1
s ip route add default via 10.0.2.1
i ip route add default via 198.51.100.254
r sysctl -qw net.ipv4.ip_forward=1
mkdir -p /etc/netns/$NS_C
echo "nameserver 192.0.2.53" >/etc/netns/$NS_C/resolv.conf
# Every packet the client sends through the router that is not the tunnel
# (UDP to the server's NOVER port) is a leak.
r nft -f - <<EOF
table inet e2e {
	counter leak {
	}
	chain leaks {
		type filter hook forward priority 0;
		iifname "r-c" ip daddr 10.0.2.2 udp dport 51443 accept
		iifname "r-c" counter name "leak"
	}
}
EOF
check "underlay: client reaches the internet host directly" c ping -c1 -W2 198.51.100.1
check "leak counter sees traffic outside the tunnel" test "$(leaks)" -gt 0

echo "== TLS certificate for the API"
umask 077
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 2 -subj "/CN=NOVER e2e CA" \
	-keyout "$WORK/ca.key" -out "$WORK/ca.pem" >/dev/null 2>&1
openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -subj "/CN=198.51.100.1" \
	-keyout "$WORK/api.key" -out "$WORK/api.csr" >/dev/null 2>&1
printf 'subjectAltName=IP:198.51.100.1\nextendedKeyUsage=serverAuth\n' >"$WORK/ext.cnf"
openssl x509 -req -in "$WORK/api.csr" -CA "$WORK/ca.pem" -CAkey "$WORK/ca.key" -CAcreateserial -days 2 \
	-extfile "$WORK/ext.cnf" -out "$WORK/api.pem" >/dev/null 2>&1
umask 022
chmod 644 "$WORK/ca.pem"

echo "== database and API"
psql "$PG/postgres" -qc "DROP DATABASE IF EXISTS $DB" >/dev/null && psql "$PG/postgres" -qc "CREATE DATABASE $DB" >/dev/null || exit 1
api_cli migrate >/dev/null || exit 1
# The API runs in nve-inet; PostgreSQL listens on the host's loopback, so a
# small relay (started outside the namespaces) bridges a unix socket to it.
mkdir -m 700 "$WORK/pg"
python3 - "$WORK/pg/.s.PGSQL.5432" >"$WORK/pgrelay.log" 2>&1 <<'EOF' &
import asyncio, sys
async def pipe(r, w):
    try:
        while data := await r.read(65536):
            w.write(data); await w.drain()
    finally:
        w.close()
async def handle(cr, cw):
    ur, uw = await asyncio.open_connection("127.0.0.1", 5432)
    await asyncio.gather(pipe(cr, uw), pipe(ur, cw), return_exceptions=True)
async def main():
    srv = await asyncio.start_unix_server(handle, path=sys.argv[1])
    async with srv:
        await srv.serve_forever()
asyncio.run(main())
EOF
PIDS+=($!)
wait_until 5 test -S "$WORK/pg/.s.PGSQL.5432"
PGUSERPASS=${PG#postgres://}; PGUSERPASS=${PGUSERPASS%@*}
ip netns exec $NS_I env NOVER_ENV=production NOVER_DATABASE_URL="postgres://$PGUSERPASS@/$DB?host=$WORK/pg" \
	NOVER_PUBLIC_URL=$API NOVER_LISTEN=198.51.100.1:8443 NOVER_ADMIN_LISTEN=off \
	NOVER_TLS_CERT="$WORK/api.pem" NOVER_TLS_KEY="$WORK/api.key" NOVER_LOG_LEVEL=debug \
	"$WORK/nover-api" serve >>"$WORK/api.log" 2>&1 &
PIDS+=($!)
if wait_until 15 c curl -sf --cacert "$WORK/ca.pem" $API/v1/health; then ok "API is up (HTTPS)"; else bad "API did not start"; cat "$WORK/api.log"; exit 1; fi
check_not "API certificate is verified (no CA -> refused)" c curl -sf $API/v1/health

echo "== NOVER server in managed mode"
SK=$("$WORK/nover" genkey); SP=$(echo "$SK" | "$WORK/nover" pubkey)
TOKEN=$(api_cli server add -id dk-e2e-1 -country-code DK -country Denmark -city Copenhagen \
	-endpoint 10.0.2.2:51443 -public-key "$SP" -exit-ipv4 10.0.2.2 -dns 10.64.0.1 -allow-private-exit | grep -o 'nvn_[A-Za-z0-9_-]*')
if [ -n "$TOKEN" ]; then ok "server registered, node token issued"; else bad "server add failed"; exit 1; fi
mkdir -m 700 "$WORK/run"
umask 077
echo "$TOKEN" >"$WORK/node.token"
cat >"$WORK/server.toml" <<EOF
[server]
private_key = "$SK"
listen_port = 51443
interface = "nves0"
address = ["10.64.0.1/10", "fd6e:6f76:6572::1/64"]
nat = "masquerade"
user = "nobody"
control_socket = "$WORK/run/server.sock"
log_level = "debug"

[managed]
api_url = "$API"
node_token_file = "$WORK/node.token"
ca_file = "$WORK/ca.pem"
sync_interval = 5
heartbeat_interval = 5
EOF
umask 022
SRV_PID=""
start_server() {
	ip netns exec "$NS_S" "$WORK/nover" server -c "$WORK/server.toml" >>"$WORK/server.log" 2>&1 &
	SRV_PID=$!
	PIDS+=($SRV_PID)
	wait_until 10 s "$WORK/nover" status -socket "$WORK/run/server.sock"
}
if start_server; then ok "server started"; else bad "server did not start"; cat "$WORK/server.log"; exit 1; fi
if wait_until 20 sh -c "NOVER_DATABASE_URL='$PG/$DB' '$WORK/nover-api' server list | grep dk-e2e-1 | grep -q online"; then
	ok "heartbeat: server is online in the API"
else
	bad "server never came online"; api_cli server list
fi

echo "== noverd (production build)"
ip netns exec $NS_C env SSL_CERT_FILE="$WORK/ca.pem" "$WORK/noverd" run -state "$WORK/state/state.json" \
	-socket "$WORK/run/daemon.sock" -log-level debug >>"$WORK/noverd.log" 2>&1 &
PIDS+=($!)
if wait_until 10 $IPC status; then ok "noverd started"; else bad "noverd did not start"; cat "$WORK/noverd.log"; exit 1; fi
check "IPC socket is not world-accessible" sh -c "stat -c %a '$WORK/run/daemon.sock' | grep -Eq '^6[06]0$'"
check "hello reports production" sh -c "$IPC hello | jq -e '.environment == \"production\" and .api_base == \"$API\"'"
check_not "api_base cannot be changed in production" $IPC settings_set '{"api_base":"https://evil.example"}'

ACCT=$($IPC register '{"email":"e2e@example.com","password":"correct horse battery"}')
check "sign-up registers this computer as a device" sh -c "echo '$ACCT' | jq -e '.device.id != null and .device.platform == \"linux\"'"
check "state file is private" sh -c "stat -c %a '$WORK/state/state.json' | grep -q '^600$'"

$IPC connect '{}' >/dev/null
ST=$($IPC wait error,connected 20)
check "connect without a subscription fails with no_subscription" sh -c "echo '$ST' | jq -e '.state == \"error\" and .error.code == \"no_subscription\" and .protected == false'"

api_cli grant -email e2e@example.com -days 30 -note e2e >/dev/null && ok "subscription granted" || bad "grant failed"
sleep 6 # one peer sync interval
$IPC connect '{"server_id":"dk-e2e-1"}' >/dev/null
ST=$($IPC wait connected,error 60)
if echo "$ST" | jq -e '.state == "connected" and .protected == true' >/dev/null; then ok "connected and verified"; else bad "not connected: $ST"; fi
check "exit IP reported by the check is the server's" sh -c "echo '$ST' | jq -e '.exit_ip == \"10.0.2.2\"'"
check "tunnel address from the API pool" sh -c "echo '$ST' | jq -e '.tunnel_ipv4 == \"10.64.0.2\"'"
check "kill switch engaged" sh -c "echo '$ST' | jq -e '.kill_switch_active == true'"
check "kill switch firewall installed" c nft list table inet nover_killswitch
check "internet host sees the server's address" sh -c "ip netns exec $NS_C curl -sf --cacert '$WORK/ca.pem' $API/v1/connection/check | jq -e '.nover == true and .ip == \"10.0.2.2\" and .server_id == \"dk-e2e-1\"'"
reset_leaks
check "ping through the tunnel" c ping -c3 -i0.2 -W2 198.51.100.1
check "DNS points to the NOVER resolver" grep -q "nameserver 10.64.0.1" /etc/netns/$NS_C/resolv.conf
c ping -c2 -W1 192.0.2.53 >/dev/null 2>&1
c curl -s -m 3 http://198.51.100.1:9/ >/dev/null 2>&1
check "no packet left the client outside the tunnel" test "$(leaks)" = 0
check_not "server log holds no client IP address" grep -q "10\.0\.1\.2" "$WORK/server.log"
check "server log shows the peer, with its address hidden" grep -q "peer connected.*endpoint=hidden" "$WORK/server.log"

echo "== server loss"
kill -TERM "$SRV_PID"; wait "$SRV_PID" 2>/dev/null
ST=$($IPC wait reconnecting 90)
if echo "$ST" | jq -e '.state == "reconnecting" and .protected == false and .kill_switch_active == true' >/dev/null; then
	ok "tunnel loss -> reconnecting, not protected, kill switch still on"
else
	bad "unexpected state after server loss: $ST"
fi
reset_leaks
check_not "kill switch blocks traffic while reconnecting" c ping -c2 -W1 198.51.100.1
check_not "kill switch blocks HTTPS while reconnecting" c curl -s -m 3 --cacert "$WORK/ca.pem" $API/v1/health
check "nothing leaked while reconnecting" test "$(leaks)" = 0
if start_server; then ok "server restarted"; else bad "server restart failed"; fi
ST=$($IPC wait connected 90)
if echo "$ST" | jq -e '.state == "connected" and .protected == true' >/dev/null; then ok "recovered and re-verified"; else bad "did not recover: $ST"; fi
grep -q "reconnected" "$WORK/noverd.log" && ok "recovery went through the connection check" || bad "no re-verification logged"

echo "== disconnect and logout"
$IPC disconnect >/dev/null
ST=$($IPC wait disconnected 20)
check "disconnected" sh -c "echo '$ST' | jq -e '.state == \"disconnected\" and .protected == false and .kill_switch_active == false'"
check "direct traffic works again" c ping -c1 -W2 198.51.100.1
check_not "client kill switch firewall removed" c nft list table inet nover_killswitch
check "DNS restored" grep -q "nameserver 192.0.2.53" /etc/netns/$NS_C/resolv.conf
check "logout" $IPC logout
check "device removed from the account at logout" sh -c "psql '$PG/$DB' -Atc \"select count(*) from devices\" | grep -qx 0"
check "signed out" sh -c "$IPC status | jq -e '.logged_in == false'"

echo
echo "== $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
