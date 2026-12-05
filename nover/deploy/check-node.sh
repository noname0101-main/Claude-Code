#!/usr/bin/env bash
# Checks a NOVER VPN node set up by setup-node.sh, for when an app connects
# (the handshake works) but reports that the traffic could not be verified.
# It changes nothing on the server.
#
#   sudo bash check-node.sh
#
# It checks the services, forwarding, NAT and the DNS resolver for clients,
# runs the connection check from the node itself, and then watches the
# tunnel interface for 25 seconds while you press Connect in the app, and
# says what arrived and what was answered. Messages are in Danish, like
# docs/OVH-VPS.da.md.
set -uo pipefail

IFACE=nover0
DNS4=10.64.0.1
WATCH=${NOVER_CHECK_SECONDS:-25}

ok() { printf '\033[32m ok\033[0m %s\n' "$*"; }
bad() { printf '\033[31m !! %s\033[0m\n' "$*"; }
info() { printf '    %s\n' "$*"; }
say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }

[ "$(id -u)" -eq 0 ] || {
	echo "Kør scriptet med sudo: sudo bash $0"
	exit 1
}

API_URL=$(sed -n 's/^api_url *= *"\(https:\/\/[^"]*\)".*/\1/p' /etc/nover/server.toml 2>/dev/null | head -1)
API_HOST=${API_URL#https://}
API_HOST=${API_HOST%%/*}

# dns_query SERVER NAME TYPE prints "rcode address..." or "timeout".
dns_query() {
	python3 -I - "$@" <<'EOF'
import random, socket, struct, sys
server, name, qtype = sys.argv[1], sys.argv[2], {"A": 1, "AAAA": 28}[sys.argv[3]]
tid = random.randrange(65536)
qname = b"".join(bytes([len(p)]) + p.encode() for p in name.rstrip(".").split(".")) + b"\0"
packet = struct.pack(">HHHHHH", tid, 0x0100, 1, 0, 0, 0) + qname + struct.pack(">HH", qtype, 1)
s = socket.socket(socket.AF_INET6 if ":" in server else socket.AF_INET, socket.SOCK_DGRAM)
s.settimeout(4)
try:
    s.sendto(packet, (server, 53))
    data, _ = s.recvfrom(4096)
except OSError:
    print("timeout")
    sys.exit(0)
flags, qd, an = struct.unpack(">HHH", data[2:8])
def skip(off):
    while True:
        n = data[off]
        if n == 0:
            return off + 1
        if n & 0xC0 == 0xC0:
            return off + 2
        off += n + 1
off = 12
for _ in range(qd):
    off = skip(off) + 4
out = []
for _ in range(an):
    off = skip(off)
    t, _, _, rdlen = struct.unpack(">HHIH", data[off:off + 10])
    off += 10
    rd = data[off:off + rdlen]
    off += rdlen
    if t == 1 and rdlen == 4:
        out.append(socket.inet_ntop(socket.AF_INET, rd))
    elif t == 28 and rdlen == 16:
        out.append(socket.inet_ntop(socket.AF_INET6, rd))
rcodes = {0: "NOERROR", 2: "SERVFAIL", 3: "NXDOMAIN", 5: "REFUSED"}
print(" ".join([rcodes.get(flags & 0xF, "rcode%d" % (flags & 0xF))] + out))
EOF
}

say "Tjenester"
for svc in nover-server unbound; do
	if systemctl is-active -q "$svc"; then ok "$svc kører"; else bad "$svc kører ikke: journalctl -u $svc -n 30"; fi
done
if ip -4 addr show dev "$IFACE" 2>/dev/null | grep -q "inet $DNS4/"; then
	ok "$IFACE har $DNS4"
else
	bad "$IFACE findes ikke eller mangler adressen $DNS4"
fi

say "Videresendelse og NAT"
[ "$(sysctl -n net.ipv4.ip_forward 2>/dev/null)" = 1 ] && ok "IPv4-videresendelse er slået til" || bad "net.ipv4.ip_forward er ikke 1"
if nft list ruleset 2>/dev/null | grep -q 'masquerade'; then
	ok "NAT (masquerade) er sat op"
	nft list ruleset 2>/dev/null | grep 'masquerade' | sed 's/^[[:space:]]*/    /'
else
	bad "ingen masquerade-regel i nftables"
fi
if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q '^Status: active'; then
	bad "ufw er slået til; den kan blokere DNS og videresendelse fra $IFACE"
	ufw status 2>/dev/null | sed 's/^/    /' | head -15
else
	ok "ufw er ikke slået til"
fi
if command -v iptables >/dev/null && iptables -S FORWARD 2>/dev/null | grep -q '^-P FORWARD DROP'; then
	info "iptables FORWARD-politik er DROP (nover-server tilføjer selv en undtagelse)"
fi
drops=$(nft list ruleset 2>/dev/null | grep -c 'policy drop')
[ "$drops" -gt 0 ] && info "nftables har $drops kæde(r) med policy drop:" && nft list ruleset 2>/dev/null | grep -B3 'policy drop' | sed 's/^[[:space:]]*/    /' | head -12

say "DNS til appen (unbound på $DNS4)"
if ss -Hlun 2>/dev/null | grep -q "$DNS4:53 "; then ok "unbound lytter på $DNS4:53"; else bad "intet lytter på $DNS4:53 (UDP)"; fi
if [ -n "$API_HOST" ]; then
	r=$(dns_query "$DNS4" "$API_HOST" A)
	case $r in
	"NOERROR "*) ok "$DNS4 svarer: $API_HOST -> ${r#NOERROR }" ;;
	*) bad "$DNS4 kunne ikke slå $API_HOST op (svar: $r)" ;;
	esac
	r6=$(dns_query "$DNS4" "$API_HOST" AAAA)
	case $r6 in
	"NOERROR "*:*) bad "$API_HOST har også en IPv6-adresse (AAAA): ${r6#NOERROR }. Appen kan bruge den i stedet for IPv4." ;;
	NOERROR*) ok "$API_HOST har ingen IPv6-adresse (godt)" ;;
	*) info "AAAA-opslag: $r6" ;;
	esac
else
	bad "kunne ikke læse api_url i /etc/nover/server.toml"
fi

say "Forbindelsestjek fra serveren selv"
if [ -n "$API_URL" ]; then
	check=$(curl -4 -fsS --max-time 10 "$API_URL/v1/connection/check" 2>&1)
	if printf '%s' "$check" | grep -q '"nover":true'; then ok "API'en genkender serveren: $check"; else bad "svar: $check"; fi
fi
egress=$(ip -4 route show default 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "dev") print $(i + 1); exit}')
[ -n "$egress" ] && info "udgående interface: $egress, MTU $(cat /sys/class/net/"$egress"/mtu 2>/dev/null)"

say "Trafik fra appen (${WATCH} sekunder)"
if ! command -v tcpdump >/dev/null; then
	bad "tcpdump mangler. Installér det med: sudo apt-get install -y tcpdump, og kør scriptet igen."
else
	API_IP=$(getent ahostsv4 "$API_HOST" 2>/dev/null | awk 'NR == 1 { print $1 }')
	echo "Tryk på Forbind i appen NU. Jeg lytter på $IFACE i ${WATCH} sekunder ..."
	cap=$(mktemp)
	timeout "$WATCH" tcpdump -l -n -q -i "$IFACE" -c 400 >"$cap" 2>/dev/null
	total=$(grep -c ' IP6\? ' "$cap")
	dnsq=$(grep -c "> $DNS4\.53:" "$cap")
	dnsa=$(grep -c "^.* IP $DNS4\.53 >" "$cap")
	apiq=0
	apia=0
	if [ -n "$API_IP" ]; then
		apiq=$(grep -c "> $API_IP\.443:" "$cap")
		apia=$(grep -c " IP $API_IP\.443 >" "$cap")
	fi
	v6=$(grep -c ' IP6 ' "$cap")
	echo
	[ "$total" -gt 0 ] && ok "$total pakker i tunnelen" || bad "ingen pakker i tunnelen. Nåede appen at forbinde, mens jeg lyttede?"
	info "DNS-forespørgsler til $DNS4: $dnsq, svar: $dnsa"
	info "pakker til API'en ($API_IP:443): $apiq, svar: $apia"
	info "IPv6-pakker: $v6"
	if [ "$total" -gt 0 ]; then
		if [ "$dnsq" -gt 0 ] && [ "$dnsa" -eq 0 ]; then bad "DNS-forespørgsler får intet svar: unbound svarer ikke appen"; fi
		if [ "$apiq" -gt 0 ] && [ "$apia" -eq 0 ]; then bad "pakker til API'en får intet svar: videresendelse eller NAT virker ikke"; fi
		if [ "$apiq" -gt 0 ] && [ "$apia" -gt 0 ]; then ok "API'en svarer gennem tunnelen"; fi
		if [ "$dnsq" -eq 0 ] && [ "$apiq" -eq 0 ]; then info "appen sendte hverken DNS eller noget til API'en gennem tunnelen"; fi
	fi
	echo "    De første linjer:"
	head -12 "$cap" | sed -E 's/^[0-9:.]+ //; s/^/    /'
	rm -f "$cap"
fi

say "Seneste linjer i nover-server-loggen"
journalctl -u nover-server -n 12 --no-pager -o cat 2>/dev/null | sed 's/^/    /'
