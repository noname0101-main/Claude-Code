#!/usr/bin/env bash
#
# Installerer Idéklods på en Ubuntu- eller Debian-VPS.
#
# Siden bliver vist af Caddy, der selv skaffer et HTTPS-certifikat. Første gang
# spørger scriptet, hvordan siden skal bruges:
#
#   1. Åben for alle: hver bruger skriver sin egen OpenRouter-nøgle, og
#      browseren sender den direkte til OpenRouter.
#   2. Med en fælles nøgle: OpenRouter-nøglen ligger på serveren, og siden
#      kræver brugernavn og adgangskode. Caddy sætter nøglen på, når den sender
#      beskederne videre til OpenRouter, så browseren ser den aldrig.
#
# Kør på VPS'en:
#   curl -fsSL https://raw.githubusercontent.com/noname0101-main/Claude-Code/claude/jolly-clarke-7osb4r/ideklods/deploy/installer.sh | sudo bash
#
# Med dit eget domæne (peg det på VPS'ens IP-adresse først):
#   curl -fsSL ... | sudo DOMAENE=ideklods.dk bash
#
# Kør den samme kommando igen for at hente den nyeste udgave af siden. Svarene
# bliver husket. Vil du skifte nøgle, adgangskode eller måde, så kør med SKIFT=1.

set -euo pipefail

REPO="noname0101-main/Claude-Code"
GREN="${GREN:-claude/jolly-clarke-7osb4r}"
MAPPE="/var/www/ideklods"
CADDYFIL="/etc/caddy/Caddyfile"
OPLYSNINGER="/etc/ideklods"
NOEGLEFIL="$OPLYSNINGER/noegle.env"
DROPIN="/etc/systemd/system/caddy.service.d/ideklods.conf"
MAERKE="# Idéklods: lavet af deploy/installer.sh"

info() { printf '\n==> %s\n' "$*"; }
fejl() { printf '\nFejl: %s\n' "$*" >&2; exit 1; }
har_terminal() { (: </dev/tty) 2>/dev/null; }
# spoerg VARIABEL "spørgsmål" [skjult]: læser fra terminalen, også når scriptet kommer fra curl
spoerg() {
  local svar=""
  if [ "${3:-}" = skjult ]; then
    IFS= read -rs -p "$2" svar </dev/tty; printf '\n' >/dev/tty
  else
    IFS= read -r -p "$2" svar </dev/tty
  fi
  printf -v "$1" '%s' "$svar"
}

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

umask 022
mkdir -p "$OPLYSNINGER"
chmod 700 "$OPLYSNINGER"

# ── Spørg, hvordan siden skal bruges ──────────────────────────

TILSTAND="$(cat "$OPLYSNINGER/tilstand" 2>/dev/null || true)"
SPOERG_OM_ALT=0
if [ -z "$TILSTAND" ] || [ "${SKIFT:-}" = 1 ]; then
  SPOERG_OM_ALT=1
  if har_terminal; then
    cat >/dev/tty <<'EOF'

Hvordan skal Idéklods bruges?

  1) Åben for alle. Hver bruger skriver sin egen OpenRouter-nøgle.
     Der ligger ingen nøgle på serveren, så det koster dig ingenting.

  2) Med en fælles OpenRouter-nøgle på serveren. Siden kræver brugernavn
     og adgangskode, så kun dem, der kender koden, kan bruge nøglen.

EOF
    spoerg VALG "Vælg 1 eller 2 [1]: "
    case "$VALG" in
      "" | 1) TILSTAND=aaben ;;
      2) TILSTAND=noegle ;;
      *) fejl "Skriv 1 eller 2." ;;
    esac
  else
    TILSTAND=aaben
  fi
else
  if [ "$TILSTAND" = noegle ]; then
    echo "Bruger de gemte valg: fælles nøgle med adgangskode (brugernavn: $(cat "$OPLYSNINGER/bruger" 2>/dev/null))."
  else
    echo "Bruger de gemte valg: åben for alle, hver bruger skriver sin egen nøgle."
  fi
  echo "Kør med SKIFT=1 foran bash for at ændre dem."
fi

NOEGLE=""
KODE=""
KODE2=""
BRUGER="$(cat "$OPLYSNINGER/bruger" 2>/dev/null || true)"
TILFAELDIG_KODE=0
if [ "$TILSTAND" = noegle ] && { [ "$SPOERG_OM_ALT" = 1 ] || [ ! -s "$NOEGLEFIL" ] || [ ! -s "$OPLYSNINGER/hash" ]; }; then
  har_terminal || fejl "Kør scriptet i en terminal, så det kan spørge om nøglen og adgangskoden."
  echo
  spoerg NOEGLE "Indsæt OpenRouter-nøglen (den bliver ikke vist): " skjult
  NOEGLE="$(printf '%s' "$NOEGLE" | tr -d '[:space:]')"
  [[ "$NOEGLE" =~ ^sk-or-[A-Za-z0-9_-]{20,}$ ]] \
    || fejl "Det ligner ikke en OpenRouter-nøgle. Den starter med sk-or- og findes på https://openrouter.ai/settings/keys."

  spoerg BRUGER "Vælg et brugernavn [ideklods]: "
  BRUGER="${BRUGER:-ideklods}"
  [[ "$BRUGER" =~ ^[A-Za-z0-9._-]{1,32}$ ]] || fejl "Brugernavnet må kun have bogstaver (a-z), tal, punktum, bindestreg og understreg."

  spoerg KODE "Vælg en adgangskode på mindst 10 tegn (tryk Enter for at få en tilfældig): " skjult
  if [ -z "$KODE" ]; then
    KODE="$(tr -dc 'A-HJ-NP-Za-km-z2-9' </dev/urandom | head -c 16 || true)"
    TILFAELDIG_KODE=1
  else
    [ "${#KODE}" -ge 10 ] || fejl "Adgangskoden skal have mindst 10 tegn."
    spoerg KODE2 "Skriv adgangskoden igen: " skjult
    [ "$KODE" = "$KODE2" ] || fejl "De to adgangskoder er ikke ens."
  fi
fi

export DEBIAN_FRONTEND=noninteractive

info "Installerer curl og gnupg"
apt-get update -q
apt-get install -y -q curl ca-certificates gnupg tar iproute2

# ── Tjek nøglen ───────────────────────────────────────────────

if [ -n "$NOEGLE" ]; then
  info "Tjekker nøglen hos OpenRouter"
  # Nøglen går ind via stdin, så den ikke kan ses i listen over kørende programmer
  SVAR="$(printf 'Authorization: Bearer %s\n' "$NOEGLE" \
    | curl -sS --max-time 20 -w '\n%{http_code}' -H @- https://openrouter.ai/api/v1/key || true)"
  STATUS="${SVAR##*$'\n'}"
  case "$STATUS" in
    200) echo "Nøglen virker." ;;
    401 | 403) fejl "OpenRouter kender ikke nøglen. Tjek, at den er kopieret helt." ;;
    *) fejl "Kunne ikke tjekke nøglen hos OpenRouter (svar: ${STATUS:-intet}). Prøv igen om lidt." ;;
  esac
  if printf '%s' "$SVAR" | grep -q '"limit":null'; then
    echo "Tip: Nøglen har intet loft. Sæt et beløb under 'Credit limit' på https://openrouter.ai/settings/keys, så den aldrig kan bruge mere end det."
  fi
fi

# ── Find adressen ─────────────────────────────────────────────

if [ -z "${DOMAENE:-}" ]; then
  DOMAENE="$(cat "$OPLYSNINGER/domaene" 2>/dev/null || true)"
fi
if [ -z "$DOMAENE" ]; then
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

# ── Gem nøgle og adgangskode ──────────────────────────────────

GENSTART=0
if [ "$TILSTAND" = noegle ]; then
  if [ -n "$NOEGLE" ]; then
    # Kun root kan læse filen. systemd giver nøglen videre til Caddy, når den starter.
    (umask 077; printf 'OPENROUTER_API_KEY=%s\n' "$NOEGLE" > "$NOEGLEFIL")
    GENSTART=1
  fi
  if [ -n "$KODE" ]; then
    HASH="$(printf '%s\n' "$KODE" | caddy hash-password)"
    [ -n "$HASH" ] || fejl "Caddy kunne ikke lave en hash af adgangskoden."
    (umask 077; printf '%s\n' "$BRUGER" > "$OPLYSNINGER/bruger"; printf '%s\n' "$HASH" > "$OPLYSNINGER/hash")
  fi
  BRUGER="$(cat "$OPLYSNINGER/bruger")"
  HASH="$(cat "$OPLYSNINGER/hash")"
  if [ ! -f "$DROPIN" ] || ! grep -qF "$NOEGLEFIL" "$DROPIN"; then
    mkdir -p "$(dirname "$DROPIN")"
    printf '[Service]\nEnvironmentFile=%s\n' "$NOEGLEFIL" > "$DROPIN"
    GENSTART=1
  fi
else
  # Åben side: ingen nøgle eller adgangskode på serveren
  if [ -f "$DROPIN" ]; then rm -f "$DROPIN"; GENSTART=1; fi
  rm -f "$NOEGLEFIL" "$OPLYSNINGER/hash" "$OPLYSNINGER/bruger"
fi
printf '%s\n' "$TILSTAND" > "$OPLYSNINGER/tilstand"
printf '%s\n' "$DOMAENE" > "$OPLYSNINGER/domaene"
[ "$GENSTART" = 1 ] && systemctl daemon-reload

# ── Opsætning af Caddy ────────────────────────────────────────

info "Sætter Caddy op til https://$DOMAENE"
if [ -f "$CADDYFIL" ] && ! grep -qF "$MAERKE" "$CADDYFIL"; then
  KOPI="$CADDYFIL.foer-ideklods-$(date +%Y%m%d%H%M%S)"
  cp "$CADDYFIL" "$KOPI"
  echo "Den gamle Caddyfile er gemt som $KOPI"
fi

# Caddy 2.8 omdøbte basicauth til basic_auth
CADDY_VERSION="$(caddy version | grep -oE '[0-9]+\.[0-9]+' | head -n 1)"
if printf '%s\n2.8\n' "$CADDY_VERSION" | sort -V -C && [ "$CADDY_VERSION" != 2.8 ]; then
  BASICAUTH=basicauth
else
  BASICAUTH=basic_auth
fi

if [ "$TILSTAND" = noegle ]; then
  STATUS_JSON='{"app":"ideklods","noegle":true,"model":null}'
  ADGANG="
	# Kun dem, der kender brugernavn og adgangskode, kan se siden og bruge nøglen
	$BASICAUTH {
		$BRUGER $HASH
	}
"
  CHAT="
	# Beskeder til AI'en går videre til OpenRouter med nøglen fra serveren
	@chat {
		method POST
		path /api/chat
	}
	handle @chat {
		request_body {
			max_size 2MB
		}
		rewrite * /api/v1/chat/completions
		reverse_proxy https://openrouter.ai {
			header_up Host openrouter.ai
			header_up Authorization \"Bearer {env.OPENROUTER_API_KEY}\"
			header_up X-Title Ideklods
			header_up HTTP-Referer https://$DOMAENE
			header_up -Cookie
			header_up -X-Forwarded-For
			header_up -X-Forwarded-Host
			header_up -X-Forwarded-Proto
			header_down -Set-Cookie
		}
	}
"
else
  STATUS_JSON='{"app":"ideklods","noegle":false,"model":null}'
  ADGANG=""
  CHAT=""
fi

cat > "$CADDYFIL.ny" <<EOF
$MAERKE
# Kør installer.sh igen for at opdatere siden. Med SKIFT=1 kan du ændre nøgle og adgangskode.

$DOMAENE {
	root * $MAPPE
$ADGANG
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

	# Fortæller siden, om der ligger en nøgle på serveren
	handle /api/status {
		header Content-Type "application/json"
		respond \`$STATUS_JSON\` 200
	}
$CHAT
	handle /api/* {
		respond 404
	}

	handle {
		encode zstd gzip
		file_server
	}
}
EOF
chmod 644 "$CADDYFIL.ny"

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
if [ "$GENSTART" = 1 ] || ! systemctl is-active --quiet caddy; then
  systemctl restart caddy
else
  systemctl reload caddy
fi

info "Venter på HTTPS-certifikatet (op til 2 minutter)"
for _ in $(seq 1 24); do
  # 401 betyder, at siden kører og beder om adgangskoden
  KODE_SVAR="$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "https://$DOMAENE/" 2>/dev/null || true)"
  if [ "$KODE_SVAR" = 200 ] || [ "$KODE_SVAR" = 401 ]; then
    printf '\nIdéklods kører nu på https://%s\n\n' "$DOMAENE"
    if [ "$TILSTAND" = noegle ]; then
      echo "Log ind med brugernavnet: $BRUGER"
      if [ "$TILFAELDIG_KODE" = 1 ]; then
        echo "og adgangskoden:          $KODE"
        echo "Skriv adgangskoden ned nu. Den bliver ikke vist igen."
      else
        echo "og den adgangskode, du valgte."
      fi
      echo "Del kun adgangskoden med dem, der må bruge nøglen."
    else
      echo "Hver bruger skriver sin egen OpenRouter-nøgle. Den bliver gemt i deres browser og sendt direkte til OpenRouter."
    fi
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
