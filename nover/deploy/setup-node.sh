#!/usr/bin/env bash
# Sets up (or updates) a NOVER VPN node on a fresh Ubuntu 24.04 server:
# nover server in managed mode, its key and the unbound resolver for clients.
# The steps are the ones in docs/DEPLOYMENT.md and docs/OVH-VPS.da.md.
#
#   sudo bash setup-node.sh API_DOMAIN SERVER_ID COUNTRY_CODE COUNTRY CITY LATITUDE LONGITUDE
#   sudo bash setup-node.sh api.example.com fr-gra-1 FR France Gravelines 50.9869 2.1281
#
# COUNTRY and CITY are shown in the apps (in English). LATITUDE/LONGITUDE
# are those of the city the data centre is in; they place the server on the
# apps' world map.
#
# The first run prepares everything, prints the command that registers the
# node on the API host and asks for the node token it prints. Run it again
# to update NOVER. Messages are in Danish, like docs/OVH-VPS.da.md.
set -euo pipefail

REPO_URL=${NOVER_REPO_URL:-https://github.com/noname0101-main/Claude-Code.git}
BRANCH=${NOVER_BRANCH:-claude/inspiring-dirac-c7d3b4}
BASE=${NOVER_BASE:-/opt/nover}
SRC=$BASE/src
PORT=51443

say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
ok() { printf '\033[32m ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33m !! %s\033[0m\n' "$*" >&2; }
die() {
	printf '\033[31mFEJL: %s\033[0m\n' "$*" >&2
	exit 1
}

usage() {
	cat >&2 <<'EOF'
Brug: sudo bash setup-node.sh API_DOMÆNE SERVER_ID LANDEKODE LAND BY BREDDEGRAD LÆNGDEGRAD
  fx: sudo bash setup-node.sh api.eksempel.dk fr-gra-1 FR France Gravelines 50.9869 2.1281
EOF
	exit 2
}

[ $# -eq 7 ] || usage
API_DOMAIN=$1 SERVER_ID=$2 CC=$3 COUNTRY=$4 CITY=$5 LAT=$6 LON=$7
[[ $API_DOMAIN =~ ^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$ ]] ||
	die "\"$API_DOMAIN\" er ikke et domænenavn (fx api.eksempel.dk)."
[[ $SERVER_ID =~ ^[a-z0-9][a-z0-9-]{1,30}[a-z0-9]$ ]] ||
	die "SERVER_ID skal være 3-32 tegn: små bogstaver, tal og bindestreg (fx fr-gra-1)."
[[ $CC =~ ^[A-Z]{2}$ ]] || die "LANDEKODE skal være to store bogstaver (fx FR)."
[ -n "$COUNTRY" ] && [ -n "$CITY" ] || die "LAND og BY må ikke være tomme."
num='^-?[0-9]{1,3}(\.[0-9]+)?$'
[[ $LAT =~ $num ]] && [[ $LON =~ $num ]] || die "BREDDEGRAD og LÆNGDEGRAD skal være decimalgrader (fx 50.9869 2.1281)."
awk -v a="$LAT" -v o="$LON" 'BEGIN { exit !(a >= -90 && a <= 90 && o >= -180 && o <= 180) }' ||
	die "Koordinaterne ligger uden for -90..90 / -180..180."
[ "$(id -u)" -eq 0 ] || die "Kør scriptet med sudo: sudo bash $0 ..."

# ------------------------------------------------------------------ helpers

check_os() {
	. /etc/os-release
	if [ "${ID:-}" != ubuntu ] || [ "${VERSION_ID:-}" != 24.04 ]; then
		warn "Scriptet er lavet til Ubuntu 24.04 (fundet: ${PRETTY_NAME:-ukendt}). Fortsætter."
	fi
}

go_arch() {
	case $(uname -m) in
	x86_64) echo amd64 ;;
	aarch64 | arm64) echo arm64 ;;
	*) die "Ukendt processortype: $(uname -m)" ;;
	esac
}

install_packages() {
	export DEBIAN_FRONTEND=noninteractive NEEDRESTART_MODE=a
	apt-get update -q
	apt-get install -y -q "$@"
}

get_source() {
	if [ -d "$SRC/.git" ]; then
		git -C "$SRC" fetch -q --depth 1 origin "$BRANCH"
		git -C "$SRC" reset -q --hard FETCH_HEAD
	else
		mkdir -p "$BASE"
		git clone -q --depth 1 -b "$BRANCH" "$REPO_URL" "$SRC"
	fi
	ok "kode: $(git -C "$SRC" log -1 --format='%h %s')"
}

install_go() {
	local want have
	want=go$(awk '/^go /{print $2}' "$SRC/nover/go.mod")
	have=$( [ -x /usr/local/go/bin/go ] && /usr/local/go/bin/go env GOVERSION || true)
	if [ -n "$have" ] && [ "$(printf '%s\n%s\n' "$want" "$have" | sort -V | head -1)" = "$want" ]; then
		ok "Go: $have"
		return
	fi
	curl -fsSLo /tmp/nover-go.tgz "https://go.dev/dl/$want.linux-$ARCH.tar.gz"
	rm -rf /usr/local/go
	tar -C /usr/local -xzf /tmp/nover-go.tgz
	rm -f /tmp/nover-go.tgz
	ok "Go: $(/usr/local/go/bin/go env GOVERSION)"
}

build() {
	(
		cd "$SRC/nover"
		export PATH=/usr/local/go/bin:$PATH GOPATH=$BASE/go GOCACHE=$BASE/go-cache
		scripts/build.sh "linux/$ARCH" >/dev/null
	)
	ok "bygget: $(ls "$SRC/nover/dist" | tr '\n' ' ')"
}

public_ipv4() {
	{ ip -4 route get 1.1.1.1 2>/dev/null || true; } | sed -n 's/.* src \([0-9.]*\).*/\1/p' | head -1
}

# connection_check prints the API's answer to /v1/connection/check, or
# nothing if the API cannot be reached.
connection_check() {
	curl -4 -fsS --max-time 10 "https://$API_DOMAIN/v1/connection/check" 2>/dev/null || true
}

json_field() { sed -n "s/.*\"$1\":\"\{0,1\}\([^\",}]*\).*/\1/p"; }

# --------------------------------------------------------------------- main

ARCH=$(go_arch)
check_os

say "Pakker (git, nftables, unbound)"
install_packages git curl ca-certificates nftables unbound

say "NOVER-kode og Go"
get_source
install_go

say "Bygger NOVER"
build

say "Program og nøgle"
install -m 0755 "$SRC/nover/dist/nover-linux-$ARCH" /usr/local/bin/nover
install -d -m 0700 /etc/nover
if [ ! -s /etc/nover/server.key ]; then
	/usr/local/bin/nover genkey -o /etc/nover/server.key
	ok "ny nøgle i /etc/nover/server.key"
else
	ok "nøglen findes allerede"
fi
PUBKEY=$(/usr/local/bin/nover pubkey </etc/nover/server.key)
ok "offentlig nøgle: $PUBKEY"

say "Adresse"
EXIT_IP=$(public_ipv4)
CHECK=$(connection_check)
if [ -n "$CHECK" ]; then
	SEEN=$(json_field ip <<<"$CHECK")
	if [ -n "$SEEN" ] && [ "$SEEN" != "$EXIT_IP" ]; then
		warn "Serveren har $EXIT_IP, men API'en ser $SEEN. Bruger $SEEN som udgangsadresse."
		EXIT_IP=$SEEN
	fi
else
	warn "https://$API_DOMAIN svarer ikke. Sæt API-serveren op først (setup-api.sh); denne server gøres klar imens."
fi
[[ $EXIT_IP =~ ^[0-9]+(\.[0-9]+){3}$ ]] || die "Kunne ikke finde serverens offentlige IPv4-adresse."
ok "offentlig IPv4: $EXIT_IP"

say "Indstillinger (/etc/nover/server.toml)"
install -m 0600 /dev/null /etc/nover/server.toml.new
cat >/etc/nover/server.toml.new <<EOF
# Written by deploy/setup-node.sh; running it again rewrites this file.
[server]
private_key_file = "/etc/nover/server.key"
listen_port = $PORT
interface = "nover0"
# The node's tunnel addresses. They lie in the API's address pools; clients
# get addresses from the same pools.
address = ["10.64.0.1/10", "fd6e:6f76:6572::1/64"]
nat = "masquerade"
user = "nobody"

[managed]
api_url = "https://$API_DOMAIN"
node_token_file = "/etc/nover/node-token"
EOF
mv /etc/nover/server.toml.new /etc/nover/server.toml
ok "skrevet"

say "DNS til brugerne (unbound på 10.64.0.1)"
install -m 0644 "$SRC/nover/deploy/unbound-nover.conf" /etc/unbound/unbound.conf.d/nover.conf
systemctl enable -q unbound
systemctl restart unbound
ok "unbound kører"

say "Registrering i API'en"
if [ ! -s /etc/nover/node-token ]; then
	cat <<EOF
Kør denne kommando på API-serveren (den udskriver et node-token, der starter med nvn_):

  sudo napi server add -id $SERVER_ID -country-code $CC -country $(printf '%q' "$COUNTRY") -city $(printf '%q' "$CITY") \\
      -endpoint $EXIT_IP:$PORT -public-key $PUBKEY \\
      -exit-ipv4 $EXIT_IP -latitude $LAT -longitude $LON

EOF
	token=${NOVER_NODE_TOKEN:-}
	if [ -z "$token" ]; then
		if [ -z "$CHECK" ] || ! { : </dev/tty; } 2>/dev/null; then
			echo "Når API-serveren kører, og du har tokenet, så kør dette script igen."
			exit 0
		fi
		read -r -p "Indsæt node-tokenet her (eller tryk Enter for at stoppe): " token </dev/tty
	fi
	token=$(printf '%s' "$token" | tr -d '[:space:]')
	[ -n "$token" ] || {
		echo "Ingen token. Kør scriptet igen, når du har det."
		exit 0
	}
	[[ $token =~ ^nvn_[A-Za-z0-9_-]{20,}$ ]] || die "Det ligner ikke et node-token (det starter med nvn_)."
	install -m 0600 /dev/null /etc/nover/node-token
	printf '%s\n' "$token" >/etc/nover/node-token
	unset token
	ok "token gemt i /etc/nover/node-token"
else
	ok "/etc/nover/node-token findes allerede"
fi

say "VPN-tjeneste"
install -m 0644 "$SRC/nover/deploy/nover-server.service" /etc/systemd/system/nover-server.service
systemctl daemon-reload
systemctl enable -q nover-server
systemctl restart nover-server
for _ in $(seq 1 15); do
	ip link show nover0 >/dev/null 2>&1 && break
	sleep 1
done
if ! systemctl is-active -q nover-server || ! ip link show nover0 >/dev/null 2>&1; then
	journalctl -u nover-server -n 30 --no-pager || true
	die "nover-server startede ikke (se loggen ovenfor)."
fi
ok "nover-server kører, UDP-port $PORT"

say "Tjek"
# The API caches the answer for an address for 10 seconds, so a check made
# just before the registration can still say "no" for a moment.
for _ in $(seq 1 10); do
	CHECK=$(connection_check)
	[ "$(json_field nover <<<"$CHECK")" = true ] && break
	sleep 3
done
if [ -z "$CHECK" ]; then
	warn "https://$API_DOMAIN svarer ikke, så registreringen kan ikke tjekkes."
elif [ "$(json_field nover <<<"$CHECK")" = true ] && [ "$(json_field server_id <<<"$CHECK")" = "$SERVER_ID" ]; then
	ok "API'en genkender $EXIT_IP som $SERVER_ID: appens forbindelsestjek vil virke"
else
	warn "API'en genkender ikke $EXIT_IP som $SERVER_ID (svar: $CHECK)."
	warn "Tjek -exit-ipv4 og -id i registreringen på API-serveren (sudo napi server list)."
fi

say "Færdig"
cat <<EOF
Tjek på API-serveren, at serveren står som online:  sudo napi server list
Log på denne server:                                 journalctl -u nover-server -f
EOF
