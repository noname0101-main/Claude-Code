#!/usr/bin/env bash
# End-to-end test of NOVER in Linux network namespaces (needs root, ip,
# nft, ping, iperf3, python3).
#
#   vxt-cli (client) --- vxt-rtr (router) --- vxt-srv (VPS / server)
#                            |
#                        vxt-inet ("internet" host 198.51.100.1)
#
# The client sends everything through the tunnel; traffic leaves the server
# NATed to its own address (10.0.2.2), which the internet host observes.
# Covers: config permission check, privilege drop, handshake, ping, DNS,
# NAT exit, iperf3 throughput, roaming, server restart + auto-reconnect,
# path MTU discovery, kill switch (incl. fail-closed after a crash) and
# cleanup of every firewall/route/DNS change.
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d /tmp/nover-netns.XXXXXX)
chmod 755 "$WORK" # the unprivileged packet engine must be able to exec the binary
BIN=$WORK/nover
NS_C=vxt-cli NS_R=vxt-rtr NS_S=vxt-srv NS_I=vxt-inet
PASS=0 FAIL=0
SRV_PID="" CLI_PID=""

c() { ip netns exec "$NS_C" "$@"; }
s() { ip netns exec "$NS_S" "$@"; }
r() { ip netns exec "$NS_R" "$@"; }
i() { ip netns exec "$NS_I" "$@"; }

ok() { echo "  PASS  $*"; PASS=$((PASS + 1)); }
bad() { echo "  FAIL  $*"; FAIL=$((FAIL + 1)); }
check() { # check "description" command...
	local d=$1; shift
	if "$@" >/dev/null 2>&1; then ok "$d"; else bad "$d"; fi
}
check_not() {
	local d=$1; shift
	if "$@" >/dev/null 2>&1; then bad "$d"; else ok "$d"; fi
}
wait_until() { # wait_until SECONDS command...
	local t=$1; shift
	local end=$((SECONDS + t))
	while ((SECONDS < end)); do
		"$@" >/dev/null 2>&1 && return 0
		sleep 0.2
	done
	return 1
}

cleanup() {
	set +e
	[ -n "$CLI_PID" ] && kill "$CLI_PID" 2>/dev/null && wait "$CLI_PID" 2>/dev/null
	[ -n "$SRV_PID" ] && kill "$SRV_PID" 2>/dev/null && wait "$SRV_PID" 2>/dev/null
	c "$BIN" cleanup >/dev/null 2>&1
	pkill -f "iperf3 -s" 2>/dev/null
	for ns in $NS_C $NS_R $NS_S $NS_I; do ip netns del "$ns" 2>/dev/null; done
	rm -rf /etc/netns/$NS_C
	if [ "${KEEP:-0}" = 1 ]; then echo "logs kept in $WORK"; else rm -rf "$WORK"; fi
}
trap cleanup EXIT

echo "== build"
(cd "$ROOT" && CGO_ENABLED=0 go build -trimpath -o "$BIN" ./cmd/nover) || exit 1
chmod 755 "$BIN"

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
check "underlay: client reaches internet host directly" c ping -c1 -W2 198.51.100.1

echo "== keys and configs"
SK=$("$BIN" genkey); CK=$("$BIN" genkey)
SP=$(echo "$SK" | "$BIN" pubkey); CP=$(echo "$CK" | "$BIN" pubkey)
mkdir -m 700 "$WORK/run"
umask 077
cat >"$WORK/server.toml" <<EOF
[server]
private_key = "$SK"
listen_port = 51443
interface = "vxs0"
address = ["10.77.0.1/24"]
nat = "masquerade"
user = "nobody"
control_socket = "$WORK/run/server.sock"
log_level = "debug"

[[peer]]
name = "laptop"
public_key = "$CP"
allowed_ips = ["10.77.0.2/32"]
EOF
write_client() { # write_client KILL_SWITCH
	cat >"$WORK/client.toml" <<EOF
[client]
private_key = "$CK"
address = ["10.77.0.2/32"]
dns = ["9.9.9.9"]
routes = ["0.0.0.0/0"]
interface = "vxc0"
kill_switch = $1
allow_lan = false
control_socket = "$WORK/run/client.sock"
log_level = "debug"

[server]
public_key = "$SP"
endpoint = "10.0.2.2:51443"
keepalive = 5
EOF
}
write_client false
umask 022

start_server() {
	# Not through the helper function: $! must be the nover process itself.
	ip netns exec "$NS_S" "$BIN" server -c "$WORK/server.toml" >>"$WORK/server.log" 2>&1 &
	SRV_PID=$!
	wait_until 10 s "$BIN" status -socket "$WORK/run/server.sock"
}
stop_server() {
	[ -n "$SRV_PID" ] || return 0
	kill -TERM "$SRV_PID"; wait "$SRV_PID"; local rc=$?
	SRV_PID=""
	return $rc
}
start_client() {
	ip netns exec "$NS_C" "$BIN" up -c "$WORK/client.toml" >>"$WORK/client.log" 2>&1 &
	CLI_PID=$!
	wait_until 10 c "$BIN" status -socket "$WORK/run/client.sock"
}
client_connected() { c "$BIN" status -json -socket "$WORK/run/client.sock" | grep -q '"connected": true'; }
stop_client() {
	[ -n "$CLI_PID" ] || return 0
	c "$BIN" down -socket "$WORK/run/client.sock" >/dev/null; wait "$CLI_PID"; local rc=$?
	CLI_PID=""
	return $rc
}
iperf() { # iperf NS_FUNC HOST [extra args] -> prints Gbit/s
	local fn=$1 host=$2; shift 2
	$fn iperf3 -c "$host" -t 4 -O 1 -J "$@" 2>/dev/null |
		python3 -c 'import json,sys; d=json.load(sys.stdin); print("%.2f" % (d["end"]["sum_received"]["bits_per_second"]/1e9))'
}
rtt() { # rtt NS_FUNC HOST -> average ms
	local fn=$1 host=$2
	$fn ping -c 20 -i 0.05 -q "$host" 2>/dev/null | awk -F/ '/rtt|round-trip/ {print $5}'
}

echo "== baseline (no tunnel)"
i iperf3 -s -D --logfile "$WORK/iperf-inet.log"
sleep 0.5
BASE_TP=$(iperf c 198.51.100.1)
BASE_RTT=$(rtt c 198.51.100.1)
echo "  direct: ${BASE_TP} Gbit/s, rtt ${BASE_RTT} ms"

echo "== config file permissions"
chmod 644 "$WORK/server.toml"
if out=$(s "$BIN" server -c "$WORK/server.toml" 2>&1); then bad "server started with a 0644 config"; else
	echo "$out" | grep -q "permissions" && ok "server refuses a world-readable config" || bad "unexpected error: $out"
fi
chmod 600 "$WORK/server.toml"

echo "== server"
FWD0=$(s sysctl -n net.ipv4.ip_forward) # new namespaces may start with 0 or 1
if start_server; then ok "server started"; else bad "server did not start"; cat "$WORK/server.log"; exit 1; fi
WPID=$(pgrep -f "__server-worker" | head -1)
if [ -n "$WPID" ]; then
	check "packet engine runs as nobody" test "$(ps -o user= -p "$WPID")" = nobody
	check "packet engine has no capabilities" grep -q "^CapEff:[[:space:]]*0000000000000000" "/proc/$WPID/status"
	check "packet engine has no_new_privs" grep -q "^NoNewPrivs:[[:space:]]*1" "/proc/$WPID/status"
else
	bad "packet engine process not found"
fi
check "server nft table installed" s nft list table inet nover
check "server enabled IPv4 forwarding" test "$(s sysctl -n net.ipv4.ip_forward)" = 1

echo "== client"
if start_client; then ok "client started"; else bad "client did not start"; cat "$WORK/client.log"; exit 1; fi
if wait_until 10 client_connected; then ok "handshake completed"; else bad "no handshake"; fi
check "ping server tunnel address" c ping -c3 -i0.2 -W2 10.77.0.1
check "ping internet host through the tunnel" c ping -c3 -i0.2 -W2 198.51.100.1
check "DNS points to the tunnel resolver" grep -q "nameserver 9.9.9.9" /etc/netns/$NS_C/resolv.conf
check "client policy routing rule present" sh -c "ip netns exec $NS_C ip rule | grep -q 'lookup 20054'"
c "$BIN" status -socket "$WORK/run/client.sock" | sed 's/^/    /'
s "$BIN" status -socket "$WORK/run/server.sock" | sed 's/^/    /'

echo "== throughput and latency through the tunnel"
s iperf3 -s -D -B 10.77.0.1 --logfile "$WORK/iperf-srv.log"
sleep 0.5
: >"$WORK/iperf-inet.log"
TUN_TP=$(iperf c 198.51.100.1)
TUN_TP_R=$(iperf c 198.51.100.1 -R)
TUN_TP_S=$(iperf c 10.77.0.1)
TUN_TP_P=$(iperf c 198.51.100.1 -P 4)
TUN_RTT=$(rtt c 198.51.100.1)
echo "  client -> internet (NAT exit): ${TUN_TP} Gbit/s"
echo "  internet -> client (reverse):  ${TUN_TP_R} Gbit/s"
echo "  client -> server tunnel IP:    ${TUN_TP_S} Gbit/s"
echo "  client -> internet, 4 streams: ${TUN_TP_P} Gbit/s"
echo "  rtt through tunnel: ${TUN_RTT} ms (direct ${BASE_RTT} ms)"
check "traffic exits from the server's address (NAT)" grep -q "Accepted connection from 10.0.2.2" "$WORK/iperf-inet.log"
check_not "internet host never saw the client's real address" grep -q "from 10.0.1.2" "$WORK/iperf-inet.log"
[ -n "$TUN_TP" ] && ok "iperf3 through the tunnel" || bad "iperf3 through the tunnel"

echo "== roaming (client address changes)"
c ip addr flush dev c0
c ip addr add 10.0.1.3/24 dev c0
c ip route add default via 10.0.1.1
check "ping after the client's address changed" wait_until 15 c ping -c1 -W1 10.77.0.1
check "server learned the new endpoint" wait_until 5 sh -c "ip netns exec $NS_S $BIN status -socket $WORK/run/server.sock | grep -q 'endpoint: 10.0.1.3:'"

echo "== server restart and automatic reconnect"
if stop_server; then ok "server stopped cleanly"; else bad "server exit status"; fi
check_not "server nft table removed" s nft list table inet nover
check "IPv4 forwarding restored" test "$(s sysctl -n net.ipv4.ip_forward)" = "$FWD0"
check_not "server tunnel interface removed" s ip link show vxs0
start_server >/dev/null || bad "server restart"
if wait_until 45 c ping -c1 -W1 10.77.0.1; then ok "client reconnected after server restart"; else bad "client did not reconnect"; fi

echo "== client shutdown and cleanup"
if stop_client; then ok "client stopped cleanly"; else bad "client exit status"; fi
check_not "client policy rules removed" sh -c "ip netns exec $NS_C ip rule | grep -q 20054"
check_not "client tunnel interface removed" c ip link show vxc0
check "resolv.conf restored" grep -q "nameserver 192.0.2.53" /etc/netns/$NS_C/resolv.conf
check "direct internet access restored" c ping -c1 -W2 198.51.100.1

echo "== path MTU discovery (underlay MTU 1400)"
r ip link set r-s mtu 1400
s ip link set s0 mtu 1400
start_client >/dev/null || bad "client start"
wait_until 10 client_connected
sleep 3
MTU=$(c cat /sys/class/net/vxc0/mtu 2>/dev/null)
echo "  tunnel MTU after probing: $MTU (path allows at most 1340)"
if [ -n "$MTU" ] && [ "$MTU" -le 1340 ] && [ "$MTU" -ge 1280 ]; then ok "MTU lowered to fit the path"; else bad "MTU not adjusted ($MTU)"; fi
check "full-size ping (DF) through the tunnel" c ping -c2 -W2 -M do -s $((MTU - 28)) 10.77.0.1
PMTU_TP=$(iperf c 198.51.100.1)
[ -n "$PMTU_TP" ] && ok "iperf3 with reduced path MTU: ${PMTU_TP} Gbit/s" || bad "iperf3 with reduced path MTU"
stop_client
r ip link set r-s mtu 1500
s ip link set s0 mtu 1500

echo "== kill switch"
write_client true
start_client >/dev/null || bad "client start (kill switch)"
wait_until 10 client_connected
check "kill switch table installed" c nft list table inet nover_killswitch
check "tunnel works with kill switch" c ping -c2 -W2 198.51.100.1
check_not "traffic bypassing the tunnel is blocked" c ping -c1 -W1 -I c0 198.51.100.1
stop_server
check_not "no leak while the server is down" c ping -c1 -W1 198.51.100.1
start_server >/dev/null
kill -9 "$CLI_PID"; wait "$CLI_PID" 2>/dev/null; CLI_PID=""
check_not "fail-closed after a client crash" c ping -c1 -W1 198.51.100.1
c "$BIN" cleanup >/dev/null 2>&1
check "cleanup removes the kill switch" c ping -c1 -W2 198.51.100.1
check_not "kill switch table gone" c nft list table inet nover_killswitch
check "resolv.conf restored after crash cleanup" grep -q "nameserver 192.0.2.53" /etc/netns/$NS_C/resolv.conf
write_client false

echo "== reconnect with kill switch off after crash"
start_client >/dev/null || bad "client start"
if wait_until 10 client_connected; then ok "client connects again"; else bad "client reconnect"; fi
stop_client
stop_server

echo "== secrets"
check_not "logs never contain a private key" grep -qF -e "$SK" -e "$CK" "$WORK/server.log" "$WORK/client.log"

echo
echo "RESULTS: $PASS passed, $FAIL failed"
echo "THROUGHPUT: direct ${BASE_TP} Gbit/s | tunnel ${TUN_TP} up / ${TUN_TP_R} down / ${TUN_TP_P} (4 streams) Gbit/s | rtt ${TUN_RTT} ms vs ${BASE_RTT} ms"
[ "$FAIL" -eq 0 ]
