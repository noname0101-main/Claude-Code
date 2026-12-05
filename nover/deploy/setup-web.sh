#!/usr/bin/env bash
# Sets up (or updates) the NOVER website (nover/web) with Caddy and HTTPS on
# Ubuntu 24.04. It can run on a VPN node or any other host; the site is
# static and reads the live server list from the API.
#
#   sudo bash setup-web.sh DOMAIN API_DOMAIN [CONTACT_EMAIL]
#   sudo bash setup-web.sh example.com api.example.com kontakt@example.com
#
# DOMAIN and www.DOMAIN need A records pointing at this server; www
# redirects to DOMAIN. Optional:
#   NOVER_WEB_OWNER="Name"  named as the data controller in the privacy policy
#   /opt/nover/downloads/   NOVER-Setup-*.exe and *.apk placed here are
#                           offered on the download page (size and SHA-256)
#
# Run it again after changing any of these, or to update the site. Messages
# are in Danish, like docs/OVH-VPS.da.md.
set -euo pipefail

REPO_URL=${NOVER_REPO_URL:-https://github.com/noname0101-main/Claude-Code.git}
BRANCH=${NOVER_BRANCH:-claude/inspiring-dirac-c7d3b4}
BASE=${NOVER_BASE:-/opt/nover}
SRC=$BASE/src
WEBROOT=${NOVER_WEBROOT:-/var/www/nover}
DOWNLOADS=$BASE/downloads
OWNER=${NOVER_WEB_OWNER:-}

say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
ok() { printf '\033[32m ok\033[0m %s\n' "$*"; }
warn() { printf '\033[33m !! %s\033[0m\n' "$*" >&2; }
die() {
	printf '\033[31mFEJL: %s\033[0m\n' "$*" >&2
	exit 1
}

usage() {
	cat >&2 <<'EOF'
Brug: sudo bash setup-web.sh DOMÆNE API_DOMÆNE [KONTAKT_EMAIL]
  fx: sudo bash setup-web.sh eksempel.dk api.eksempel.dk kontakt@eksempel.dk
EOF
	exit 2
}

DOMAIN=${1:-}
API_DOMAIN=${2:-}
CONTACT=${3:-}
[ $# -ge 2 ] && [ $# -le 3 ] || usage
DOMAIN=${DOMAIN,,}
API_DOMAIN=${API_DOMAIN,,}
name_re='^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$'
[[ $DOMAIN =~ $name_re ]] || die "\"$DOMAIN\" er ikke et domænenavn (fx eksempel.dk)."
[[ $DOMAIN != www.* ]] || die "Brug domænet uden www (fx ${DOMAIN#www.}); www sender scriptet selv videre."
[[ $API_DOMAIN =~ $name_re ]] || die "\"$API_DOMAIN\" er ikke et domænenavn (fx api.eksempel.dk)."
[ "$API_DOMAIN" != "$DOMAIN" ] || die "Hjemmesiden og API'en skal have hver sit navn (fx eksempel.dk og api.eksempel.dk)."
if [ -n "$CONTACT" ]; then
	[[ $CONTACT =~ ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$ ]] || die "\"$CONTACT\" er ikke en e-mailadresse."
fi
[ "$(id -u)" -eq 0 ] || die "Kør scriptet med sudo: sudo bash $0 $*"

# ------------------------------------------------------------------ helpers

check_os() {
	. /etc/os-release
	if [ "${ID:-}" != ubuntu ] || [ "${VERSION_ID:-}" != 24.04 ]; then
		warn "Scriptet er lavet til Ubuntu 24.04 (fundet: ${PRETTY_NAME:-ukendt}). Fortsætter."
	fi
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

public_ipv4() {
	{ ip -4 route get 1.1.1.1 2>/dev/null || true; } | sed -n 's/.* src \([0-9.]*\).*/\1/p' | head -1
}

check_dns() {
	local name=$1 ip
	ip=$({ getent ahostsv4 "$name" || true; } | awk 'NR == 1 { print $1 }')
	if [ -z "$ip" ]; then
		warn "$name findes ikke i DNS endnu. Opret en A-post: $name -> ${MYIP:-denne servers IPv4}."
		return 1
	elif [ -n "$MYIP" ] && [ "$ip" != "$MYIP" ]; then
		warn "$name peger på $ip, men denne server har $MYIP. Ret A-posten."
		return 1
	fi
	ok "$name -> $ip"
}

# --------------------------------------------------------------------- main

check_os

say "Pakker (git, Caddy, Python)"
install_packages git curl ca-certificates caddy python3

say "NOVER-kode"
get_source

say "Hjemmesiden"
mkdir -p "$DOWNLOADS"
python3 -I "$SRC/nover/web/render.py" --out "$WEBROOT.new" --domain "$DOMAIN" \
	--api "https://$API_DOMAIN" --contact "$CONTACT" --owner "$OWNER" --downloads "$DOWNLOADS"
chown -R root:root "$WEBROOT.new"
chmod -R u=rwX,go=rX "$WEBROOT.new"
rm -rf "$WEBROOT.old"
[ -d "$WEBROOT" ] && mv "$WEBROOT" "$WEBROOT.old"
mv "$WEBROOT.new" "$WEBROOT"
rm -rf "$WEBROOT.old"
ok "lagt i $WEBROOT"
[ -n "$CONTACT" ] || warn "Ingen kontakt-e-mail: siden viser ingen kontaktadresse."
if ! ls "$DOWNLOADS"/NOVER-Setup-*.exe "$DOWNLOADS"/*.apk >/dev/null 2>&1; then
	ok "ingen filer i $DOWNLOADS: downloadsiden siger, at testudgaver gives på forespørgsel"
fi

say "DNS"
MYIP=$(public_ipv4)
dns_ok=1
check_dns "$DOMAIN" || dns_ok=
check_dns "www.$DOMAIN" || dns_ok=

say "Webserver (Caddy)"
if [ -f /etc/caddy/Caddyfile ] && ! grep -q 'setup-web.sh' /etc/caddy/Caddyfile; then
	if grep -qE '^[^#[:space:]].*\{' /etc/caddy/Caddyfile && ! grep -qE '^:80[[:space:]]*\{' /etc/caddy/Caddyfile; then
		die "/etc/caddy/Caddyfile bruges allerede til noget andet (fx API'en). Hjemmesiden og API'en skal ikke dele Caddyfile med dette script; kør det på en anden server, eller flet filen selv."
	fi
	cp /etc/caddy/Caddyfile /etc/caddy/Caddyfile.before-nover
fi
install -d -m 0755 /etc/caddy
CSP="default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src https://$API_DOMAIN; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
cat >/etc/caddy/Caddyfile.new <<EOF
# The NOVER website. Written by deploy/setup-web.sh; running it again
# rewrites this file. Caddy writes no access log unless a site asks for one,
# and none does here.

www.$DOMAIN {
	redir https://$DOMAIN{uri} permanent
}

$DOMAIN {
	root * $WEBROOT
	encode zstd gzip
	header {
		Strict-Transport-Security "max-age=63072000"
		X-Content-Type-Options "nosniff"
		X-Frame-Options "DENY"
		Referrer-Policy "no-referrer"
		Permissions-Policy "camera=(), microphone=(), geolocation=(), interest-cohort=()"
		Cross-Origin-Opener-Policy "same-origin"
		Content-Security-Policy "$CSP"
		-Server
	}
	@assets path /assets/*
	header @assets Cache-Control "public, max-age=3600"
	@files path /filer/*
	header @files Content-Disposition "attachment"
	try_files {path} {path}.html
	file_server
	handle_errors {
		rewrite * /404.html
		file_server
	}
}
EOF
if command -v caddy >/dev/null && ! caddy validate --adapter caddyfile --config /etc/caddy/Caddyfile.new >/tmp/nover-caddy.log 2>&1; then
	cat /tmp/nover-caddy.log >&2
	rm -f /etc/caddy/Caddyfile.new
	die "Caddy kunne ikke læse den nye opsætning (se ovenfor). Den gamle er ikke ændret."
fi
mv /etc/caddy/Caddyfile.new /etc/caddy/Caddyfile
if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q '^Status: active'; then
	ufw allow 80/tcp >/dev/null
	ufw allow 443/tcp >/dev/null
	ok "ufw: port 80 og 443 åbnet"
fi
systemctl enable -q caddy
systemctl reload-or-restart caddy
ok "Caddy kører"

say "Tjek"
site_ok=
for _ in $(seq 1 45); do
	if curl -fsS -o /dev/null "https://$DOMAIN/" 2>/dev/null; then
		site_ok=1
		break
	fi
	sleep 2
done
if [ -n "$site_ok" ]; then
	ok "https://$DOMAIN svarer"
else
	warn "https://$DOMAIN svarer ikke endnu. Typisk er DNS-posterne ikke slået igennem, eller port 80/443 er lukket i OVH's firewall."
	warn "Caddy prøver selv igen. Se: journalctl -u caddy -n 50 --no-pager"
fi
code=$(curl -s -o /dev/null -w '%{http_code}' "https://$API_DOMAIN/v1/public/servers" 2>/dev/null || true)
case $code in
200) ok "serverlisten hentes fra https://$API_DOMAIN" ;;
404) warn "API'en kender ikke serverlisten endnu. Opdater API-serveren: kør setup-api.sh igen dér." ;;
*) warn "https://$API_DOMAIN/v1/public/servers svarer ikke (${code:-intet svar}). Siden viser så, at listen ikke kunne hentes." ;;
esac

say "Færdig"
cat <<EOF
Hjemmesiden:   https://$DOMAIN  (https://www.$DOMAIN sender videre)
Filer:         $WEBROOT
Downloads:     læg NOVER-Setup-*.exe og/eller en .apk i $DOWNLOADS og kør scriptet igen
Opdatering:    kør scriptet igen med de samme argumenter
EOF
[ -n "$dns_ok" ] || echo "Husk DNS-posterne ovenfor; Caddy henter certifikaterne, så snart de peger hertil."
