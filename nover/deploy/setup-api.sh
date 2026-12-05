#!/usr/bin/env bash
# Sets up (or updates) the NOVER API host on a fresh Ubuntu 24.04 server:
# PostgreSQL, nover-api, Caddy (HTTPS) and the first administrator.
# The steps are the ones in docs/DEPLOYMENT.md and docs/OVH-VPS.da.md.
#
#   sudo bash setup-api.sh API_DOMAIN ADMIN_EMAIL
#   sudo bash setup-api.sh api.example.com you@example.com
#
# Run it again to update NOVER: it rebuilds from the latest source and
# restarts the service, and leaves existing settings and data alone.
#
# NOVER_FREE_ACCESS=true or false in the environment sets that setting in
# /etc/nover/api.env: with true, every account without a subscription can
# connect, free (an administrator can override it in the dashboard).
#   sudo NOVER_FREE_ACCESS=true bash setup-api.sh api.example.com you@example.com
# NOVER_WEBSITE_URL sets the website's address (default: the API domain
# without "api.", e.g. https://example.com). In an existing api.env the
# script changes nothing else, but adds settings that newer versions need.
#
# The admin dashboard is served at https://API_DOMAIN/admin/ and needs
# two-step sign-in (sudo napi admin-2fa -email ...). Card payments are set
# up afterwards with: sudo nover-api stripe-setup
#
# The API must run on its own host, never on a VPN node (see
# docs/DEPLOYMENT.md). Messages are in Danish, like docs/OVH-VPS.da.md.
set -euo pipefail

REPO_URL=${NOVER_REPO_URL:-https://github.com/noname0101-main/Claude-Code.git}
BRANCH=${NOVER_BRANCH:-claude/inspiring-dirac-c7d3b4}
BASE=${NOVER_BASE:-/opt/nover}
SRC=$BASE/src

say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
ok() { printf '\033[32m ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33m !! %s\033[0m\n' "$*" >&2; }
die() {
	printf '\033[31mFEJL: %s\033[0m\n' "$*" >&2
	exit 1
}

usage() {
	cat >&2 <<'EOF'
Brug: sudo bash setup-api.sh API_DOMÆNE ADMIN_EMAIL
  fx: sudo bash setup-api.sh api.eksempel.dk dig@eksempel.dk
EOF
	exit 2
}

API_DOMAIN=${1:-}
ADMIN_EMAIL=${2:-}
FREE_ACCESS=${NOVER_FREE_ACCESS:-}
WEBSITE_URL=${NOVER_WEBSITE_URL:-}
[ $# -eq 2 ] || usage
case $FREE_ACCESS in
'' | true | false) ;;
*) die "NOVER_FREE_ACCESS skal være true eller false (ikke \"$FREE_ACCESS\")." ;;
esac
[[ $API_DOMAIN =~ ^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$ ]] ||
	die "\"$API_DOMAIN\" er ikke et domænenavn (fx api.eksempel.dk)."
[[ $ADMIN_EMAIL =~ ^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$ ]] ||
	die "\"$ADMIN_EMAIL\" er ikke en e-mailadresse."
if [ -z "$WEBSITE_URL" ] && [[ $API_DOMAIN == api.* ]]; then
	WEBSITE_URL="https://${API_DOMAIN#api.}"
fi
[ -z "$WEBSITE_URL" ] || [[ $WEBSITE_URL =~ ^https://[A-Za-z0-9.-]+$ ]] ||
	die "NOVER_WEBSITE_URL skal være https://domæne (ikke \"$WEBSITE_URL\")."
[ "$(id -u)" -eq 0 ] || die "Kør scriptet med sudo: sudo bash $0 $*"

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

pg() { (cd / && runuser -u postgres -- "$@"); }

# --------------------------------------------------------------------- main

ARCH=$(go_arch)
check_os

say "Pakker (git, PostgreSQL, Caddy)"
install_packages git curl ca-certificates openssl postgresql caddy

say "NOVER-kode og Go"
get_source
install_go

say "Bygger NOVER"
build

say "Bruger, program og mappe"
id nover-api >/dev/null 2>&1 || useradd --system --home /nonexistent --shell /usr/sbin/nologin nover-api
install -m 0755 "$SRC/nover/dist/nover-api-linux-$ARCH" /usr/local/bin/nover-api
install -d -m 0750 -g nover-api /etc/nover
ok "/usr/local/bin/nover-api ($(/usr/local/bin/nover-api version))"

say "Database"
if [ ! -s /etc/nover/database-url ]; then
	pass=$(openssl rand -hex 24)
	if pg psql -tAc "SELECT 1 FROM pg_roles WHERE rolname = 'nover'" | grep -q 1; then
		pg psql -q -c "ALTER ROLE nover LOGIN PASSWORD '$pass'"
	else
		pg psql -q -c "CREATE ROLE nover LOGIN PASSWORD '$pass'"
	fi
	install -m 0600 -o nover-api /dev/null /etc/nover/database-url
	echo "postgres://nover:$pass@127.0.0.1:5432/nover?sslmode=disable" >/etc/nover/database-url
	unset pass
	ok "databasebruger oprettet; adgangskoden ligger kun i /etc/nover/database-url"
else
	ok "/etc/nover/database-url findes allerede"
fi
if ! pg psql -tAc "SELECT 1 FROM pg_database WHERE datname = 'nover'" | grep -q 1; then
	pg createdb --owner nover nover
	ok "database \"nover\" oprettet"
fi

say "Indstillinger (/etc/nover/api.env)"
if [ ! -s /etc/nover/api.env ]; then
	install -m 0600 /dev/null /etc/nover/api.env
	cat >/etc/nover/api.env <<EOF
NOVER_ENV=production
NOVER_PUBLIC_URL=https://$API_DOMAIN
NOVER_LISTEN=127.0.0.1:8080
NOVER_TRUSTED_PROXIES=127.0.0.1,::1
NOVER_ADMIN_LISTEN=127.0.0.1:8081
# The admin dashboard also at https://$API_DOMAIN/admin/, with two-step
# sign-in required (sudo napi admin-2fa -email ...).
NOVER_ADMIN_PUBLIC=true
NOVER_WEBSITE_URL=$WEBSITE_URL
NOVER_DATABASE_URL_FILE=/etc/nover/database-url
NOVER_DNS=10.64.0.1
NOVER_ALLOW_REGISTRATION=true
# Set to true once mail (below) works.
NOVER_REQUIRE_VERIFIED_EMAIL=false
NOVER_TRIAL_DAYS=0
# true: every account without a subscription can connect, free.
NOVER_FREE_ACCESS=false
NOVER_DEFAULT_MAX_DEVICES=5
NOVER_LOG_LEVEL=info

# Mail for verification and password reset codes. Remove the # and fill in
# when you have an SMTP account; put its password into
# /etc/nover/smtp-password (mode 0600, owner nover-api).
#NOVER_SMTP_HOST=smtp.example.com
#NOVER_SMTP_PORT=587
#NOVER_SMTP_USER=nover@example.com
#NOVER_SMTP_PASSWORD_FILE=/etc/nover/smtp-password
#NOVER_SMTP_FROM=NOVER <no-reply@example.com>
EOF
	ok "skrevet"
else
	grep -qxF "NOVER_PUBLIC_URL=https://$API_DOMAIN" /etc/nover/api.env ||
		warn "/etc/nover/api.env findes allerede med en anden NOVER_PUBLIC_URL; den er ikke ændret."
	ok "findes allerede"
	# Settings that newer versions need, added once.
	if ! grep -q '^NOVER_ADMIN_PUBLIC=' /etc/nover/api.env; then
		printf '\n# The admin dashboard also at %s/admin/, with two-step sign-in required.\nNOVER_ADMIN_PUBLIC=true\n' "https://$API_DOMAIN" >>/etc/nover/api.env
		ok "tilføjet: NOVER_ADMIN_PUBLIC=true (dashboardet på https://$API_DOMAIN/admin/)"
	fi
	if [ -n "$WEBSITE_URL" ] && ! grep -q '^NOVER_WEBSITE_URL=' /etc/nover/api.env; then
		printf '\n# The public website (links from the customer panel and Stripe).\nNOVER_WEBSITE_URL=%s\n' "$WEBSITE_URL" >>/etc/nover/api.env
		ok "tilføjet: NOVER_WEBSITE_URL=$WEBSITE_URL"
	fi
fi
if [ -n "$FREE_ACCESS" ]; then
	if grep -q '^NOVER_FREE_ACCESS=' /etc/nover/api.env; then
		sed -i "s/^NOVER_FREE_ACCESS=.*/NOVER_FREE_ACCESS=$FREE_ACCESS/" /etc/nover/api.env
	else
		printf '\n# true: every account without a subscription can connect, free.\nNOVER_FREE_ACCESS=%s\n' "$FREE_ACCESS" >>/etc/nover/api.env
	fi
fi
if grep -qx 'NOVER_FREE_ACCESS=true' /etc/nover/api.env; then
	ok "gratis adgang: slået til (alle konti kan forbinde uden abonnement)"
else
	ok "gratis adgang: slået fra (adgang kræver et abonnement, fx sudo napi grant)"
fi

say "API-tjeneste"
install -m 0644 "$SRC/nover/deploy/nover-api.service" /etc/systemd/system/nover-api.service
systemctl daemon-reload
systemctl enable -q nover-api
systemctl restart nover-api
for _ in $(seq 1 30); do
	curl -fsS -o /dev/null http://127.0.0.1:8080/v1/health 2>/dev/null && break
	sleep 1
done
if ! curl -fsS -o /dev/null http://127.0.0.1:8080/v1/health 2>/dev/null; then
	journalctl -u nover-api -n 30 --no-pager || true
	die "nover-api startede ikke (se loggen ovenfor)."
fi
ok "nover-api kører"

# Admin commands as the service user: sudo napi server list, sudo napi grant ...
cat >/usr/local/sbin/napi <<'EOF'
#!/bin/sh
# Runs a nover-api command as the nover-api user with its settings.
exec systemd-run --quiet --pipe --wait -p User=nover-api -p EnvironmentFile=/etc/nover/api.env /usr/local/bin/nover-api "$@"
EOF
chmod 0755 /usr/local/sbin/napi

say "HTTPS (Caddy)"
MYIP=$(public_ipv4)
DNSIP=$({ getent ahostsv4 "$API_DOMAIN" || true; } | awk 'NR == 1 { print $1 }')
if [ -z "$DNSIP" ]; then
	warn "$API_DOMAIN findes ikke i DNS endnu. Opret en A-post: $API_DOMAIN -> ${MYIP:-denne servers IPv4}."
elif [ -n "$MYIP" ] && [ "$DNSIP" != "$MYIP" ]; then
	warn "$API_DOMAIN peger på $DNSIP, men denne server har $MYIP. Ret A-posten."
fi
if ! grep -qF "$API_DOMAIN {" /etc/caddy/Caddyfile 2>/dev/null; then
	[ -f /etc/caddy/Caddyfile ] && cp /etc/caddy/Caddyfile "/etc/caddy/Caddyfile.before-nover"
	printf '%s {\n\treverse_proxy 127.0.0.1:8080\n}\n' "$API_DOMAIN" >/etc/caddy/Caddyfile
fi
systemctl enable -q caddy
systemctl reload-or-restart caddy
https_ok=
for _ in $(seq 1 45); do
	if curl -fsS -o /dev/null "https://$API_DOMAIN/v1/health" 2>/dev/null; then
		https_ok=1
		break
	fi
	sleep 2
done
if [ -n "$https_ok" ]; then
	ok "https://$API_DOMAIN svarer"
else
	warn "https://$API_DOMAIN svarer ikke endnu. Typisk er DNS-posten ikke slået igennem, eller port 80/443 er lukket i OVH's firewall."
	warn "Caddy prøver selv igen. Se: journalctl -u caddy -n 50 --no-pager"
fi

say "Administrator"
if [ -e /etc/nover/.admin-created ]; then
	ok "en administrator er allerede oprettet af dette script"
else
	if out=$(napi create-admin -email "$ADMIN_EMAIL" </dev/null 2>&1); then
		: >/etc/nover/.admin-created
		printf '%s\n' "$out"
		printf '\033[1mGem adgangskoden ovenfor nu. Den vises kun én gang.\033[0m\n'
	elif grep -q "exists" <<<"$out"; then
		: >/etc/nover/.admin-created
		ok "$ADMIN_EMAIL findes allerede"
	else
		printf '%s\n' "$out" >&2
		die "administratoren kunne ikke oprettes"
	fi
fi

say "Færdig"
if grep -qx 'NOVER_ADMIN_PUBLIC=true' /etc/nover/api.env; then
	DASH="https://$API_DOMAIN/admin/  (kræver totrinslogin: sudo napi admin-2fa -email $ADMIN_EMAIL)"
else
	DASH="kør på din pc: ssh -L 8081:127.0.0.1:8081 ${SUDO_USER:-ubuntu}@${MYIP:-API_IP} og åbn http://localhost:8081/admin/"
fi
if [ -d /etc/nover/stripe ] && grep -q '^NOVER_STRIPE_DIR=' /etc/nover/api.env; then
	PAY="sat op (kør sudo nover-api stripe-setup igen for at skifte nøgle, fx fra test til live)"
else
	PAY="ikke sat op endnu: sudo nover-api stripe-setup"
fi
cat <<EOF
API'en:        https://$API_DOMAIN
Kundepanel:    https://$API_DOMAIN/konto/
Dashboard:     $DASH
Kortbetaling:  $PAY
Kommandoer:    sudo napi server list
               sudo napi grant -email bruger@eksempel.dk -days 30
Gratis adgang: slås til og fra i dashboardet under Settings
Næste skridt:  kør setup-node.sh på VPN-serveren (se docs/OVH-VPS.da.md).
EOF
