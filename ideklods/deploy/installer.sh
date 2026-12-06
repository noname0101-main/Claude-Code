#!/usr/bin/env bash
#
# Installerer Idéklods på en Ubuntu- eller Debian-VPS.
#
# Siden bliver vist af Caddy, der selv skaffer et HTTPS-certifikat. Der ligger
# ingen OpenRouter-nøgle på serveren: hver bruger skriver sin egen nøgle, og
# browseren sender den direkte til OpenRouter.
#
# Kør på VPS'en:
#   curl -fsSL https://raw.githubusercontent.com/noname0101-main/Claude-Code/claude/jolly-clarke-7osb4r/ideklods/deploy/installer.sh | sudo bash
#
# Med dit eget domæne (peg det på VPS'ens IP-adresse først):
#   curl -fsSL ... | sudo DOMAENE=ideklods.dk bash
#
# Kør den samme kommando igen for at hente den nyeste udgave af siden.

set -euo pipefail

REPO="noname0101-main/Claude-Code"
GREN="${GREN:-claude/jolly-clarke-7osb4r}"
MAPPE="/var/www/ideklods"
CADDYFIL="/etc/caddy/Caddyfile"
MAERKE="# Idéklods: lavet af deploy/installer.sh"

info() { printf '\n==> %s\n' "$*"; }
fejl() { printf '\nFejl: %s\n' "$*" >&2; exit 1; }

# ── Tjek systemet ─────────────────────────────────────────────

[ "$(id -u)" -eq 0 ] || fejl "Kør scriptet som root, fx med sudo foran bash."
[ -r /etc/os-release ] || fejl "Kunne ikke se, hvilket styresystem det er."
# shellcheck disable=SC1091
. /etc/os-release
case " ${ID:-} ${ID_LIKE:-} " in
  *" debian "* | *" ubuntu "*) ;;
  *) fejl "Scriptet virker kun på Ubuntu og Debian. Det her er ${PRETTY_NAME:-et ukendt system}." ;;
esac
command -v systemctl >/dev/null || fejl "systemd mangler, så Caddy kan ikke køre som tjeneste."

export DEBIAN_FRONTEND=noninteractive

info "Installerer curl og gnupg"
apt-get update -q
apt-get install -y -q curl ca-certificates gnupg tar iproute2

# ── Find adressen ─────────────────────────────────────────────

if [ -z "${DOMAENE:-}" ]; then
  IP="$(curl -4 -fsS --max-time 10 https://api.ipify.org 2>/dev/null || curl -4 -fsS --max-time 10 https://ifconfig.me 2>/dev/null || true)"
  [[ "$IP" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] \
    || fejl "Kunne ikke finde VPS'ens offentlige IPv4-adresse. Kør igen med DOMAENE=dit-domæne foran bash."
  # sslip.io peger 1-2-3-4.sslip.io på 1.2.3.4, så siden kan få HTTPS uden et domæne
  DOMAENE="${IP//./-}.sslip.io"
fi
DOMAENE="$(printf '%s' "$DOMAENE" | tr '[:upper:]' '[:lower:]')"
DOMAENE="${DOMAENE#http://}"; DOMAENE="${DOMAENE#https://}"; DOMAENE="${DOMAENE%%/*}"
[[ "$DOMAENE" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]] \
  || fejl "\"$DOMAENE\" er ikke et gyldigt domæne."

# ── Caddy ─────────────────────────────────────────────────────

if ! command -v caddy >/dev/null; then
  info "Installerer Caddy (webserver med automatisk HTTPS)"
  if curl -1sLf --max-time 30 https://dl.cloudsmith.io/public/caddy/stable/gpg.key \
       | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg \
     && curl -1sLf --max-time 30 https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt \
       -o /etc/apt/sources.list.d/caddy-stable.list; then
    chmod o+r /usr/share/keyrings/caddy-stable-archive-keyring.gpg /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -q
  else
    echo "Caddys egen pakkekilde svarede ikke. Bruger systemets Caddy-pakke i stedet."
    rm -f /etc/apt/sources.list.d/caddy-stable.list
  fi
  apt-get install -y -q caddy
fi

# Port 80 og 443 skal være ledige, ellers kan Caddy ikke få et certifikat
ANDRE="$(ss -Hltnp 'sport = :80 or sport = :443' 2>/dev/null | grep -v '"caddy"' || true)"
if [ -n "$ANDRE" ]; then
  printf '%s\n' "$ANDRE"
  fejl "Et andet program (fx nginx eller apache2) bruger port 80 eller 443. Stop det med 'systemctl disable --now nginx' eller 'systemctl disable --now apache2', og kør scriptet igen."
fi

# ── Hent siden ────────────────────────────────────────────────

info "Henter Idéklods fra GitHub"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
if ! curl -fsSL --max-time 60 "https://codeload.github.com/$REPO/tar.gz/refs/heads/$GREN" -o "$TMP/kilde.tgz"; then
  echo "Grenen $GREN findes ikke. Bruger repoets standardgren i stedet."
  curl -fsSL --max-time 60 "https://github.com/$REPO/archive/HEAD.tar.gz" -o "$TMP/kilde.tgz" \
    || fejl "Kunne ikke hente Idéklods fra GitHub."
fi
tar -xzf "$TMP/kilde.tgz" -C "$TMP" --wildcards '*/ideklods/public/*' \
  || fejl "Kunne ikke finde mappen ideklods/public i det, der blev hentet."
KILDE="$(find "$TMP" -type d -path '*/ideklods/public' | head -n 1)"
[ -f "$KILDE/index.html" ] || fejl "index.html mangler i det, der blev hentet."

# Skift den gamle udgave ud på én gang, så siden aldrig er halvt opdateret
mkdir -p "$(dirname "$MAPPE")"
rm -rf "$MAPPE.ny" "$MAPPE.gammel"
cp -r "$KILDE" "$MAPPE.ny"
chmod -R u=rwX,go=rX "$MAPPE.ny"
[ -d "$MAPPE" ] && mv "$MAPPE" "$MAPPE.gammel"
mv "$MAPPE.ny" "$MAPPE"
rm -rf "$MAPPE.gammel"

# ── Opsætning af Caddy ────────────────────────────────────────

info "Sætter Caddy op til https://$DOMAENE"
if [ -f "$CADDYFIL" ] && ! grep -qF "$MAERKE" "$CADDYFIL"; then
  KOPI="$CADDYFIL.foer-ideklods-$(date +%Y%m%d%H%M%S)"
  cp "$CADDYFIL" "$KOPI"
  echo "Den gamle Caddyfile er gemt som $KOPI"
fi

cat > "$CADDYFIL.ny" <<EOF
$MAERKE
# Kør installer.sh igen for at opdatere siden eller skifte domæne.

$DOMAENE {
	root * $MAPPE
	encode zstd gzip

	# Der ligger ingen OpenRouter-nøgle her. Det fortæller siden, at hver bruger skal skrive sin egen.
	handle /api/status {
		header Content-Type "application/json"
		respond \`{"app":"ideklods","noegle":false,"model":null}\` 200
	}
	handle /api/* {
		respond 404
	}

	header {
		# Siden må kun hente sine egne filer og tale med OpenRouter
		Content-Security-Policy "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self' https://openrouter.ai; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
		Strict-Transport-Security "max-age=31536000"
		X-Content-Type-Options "nosniff"
		Referrer-Policy "strict-origin-when-cross-origin"
		Permissions-Policy "camera=(), microphone=(), geolocation=()"
		Cross-Origin-Opener-Policy "same-origin"
		# Browseren spørger efter nye filer, hver gang siden åbnes, så en opdatering ses med det samme
		Cache-Control "no-cache"
		-Server
	}

	handle {
		file_server
	}
}
EOF

caddy validate --adapter caddyfile --config "$CADDYFIL.ny" >/dev/null 2>&1 \
  || { caddy validate --adapter caddyfile --config "$CADDYFIL.ny"; fejl "Caddyfile er ikke gyldig."; }
mv "$CADDYFIL.ny" "$CADDYFIL"

# ── Firewall ──────────────────────────────────────────────────

if command -v ufw >/dev/null && ufw status 2>/dev/null | grep -q "Status: active"; then
  info "Åbner port 80 og 443 i ufw"
  ufw allow 80/tcp >/dev/null
  ufw allow 443/tcp >/dev/null
fi

# ── Start ─────────────────────────────────────────────────────

info "Starter Caddy"
systemctl enable caddy >/dev/null 2>&1 || true
if systemctl is-active --quiet caddy; then systemctl reload caddy; else systemctl start caddy; fi

info "Venter på HTTPS-certifikatet (op til 2 minutter)"
for _ in $(seq 1 24); do
  if curl -fsS --max-time 5 -o /dev/null "https://$DOMAENE/"; then
    printf '\nIdéklods kører nu på https://%s\n\n' "$DOMAENE"
    echo "Hver bruger skriver sin egen OpenRouter-nøgle. Den bliver gemt i deres browser og sendt direkte til OpenRouter."
    echo "Opdatér siden senere ved at køre den samme kommando igen."
    exit 0
  fi
  sleep 5
done

cat <<EOF

Caddy kører, men https://$DOMAENE svarer ikke endnu. Det skyldes oftest:
  - En firewall hos din VPS-udbyder, der lukker port 80 og 443. Åbn dem i udbyderens kontrolpanel.
  - Et domæne, der ikke peger på VPS'ens IP-adresse endnu (gælder kun, hvis du har sat DOMAENE).

Se, hvad Caddy siger, med:  journalctl -u caddy --no-pager -n 50
Kør scriptet igen, når det er rettet.
EOF
exit 1
