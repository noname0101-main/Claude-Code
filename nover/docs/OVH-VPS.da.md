# NOVER på OVHcloud, trin for trin

*(Danish step-by-step guide. The reference in English is
[DEPLOYMENT.md](DEPLOYMENT.md).)*

Denne guide sætter NOVER op på to OVHcloud-servere:

| Server | OVH-plan | Hvad den kører |
|---|---|---|
| **API-serveren** | VPS-1 | NOVER-API'en, databasen (PostgreSQL), admin-dashboardet og HTTPS (Caddy) |
| **VPN-serveren** | VPS-3 (2 Gbit/s) | Selve VPN'en (`nover server`) og DNS til brugerne (unbound) |

**Hvorfor to servere?** Appen kalder kun forbindelsen "Beskyttet", når API'en
kan se, at brugerens trafik kommer ud fra VPN-serverens adresse. Kører API'en
på samme maskine som VPN'en, forlader trafikken til API'en aldrig
serveren. API'en ser så brugerens tunneladresse eller rigtige adresse i
stedet for VPN-serverens, og hver forbindelse ender med
"verification_failed". API'en skal derfor have sin egen server. Det er samtidig mere sikkert, fordi brugerdatabasen så
ikke ligger på den maskine, som alle brugernes trafik går igennem.

Regn med cirka en time første gang.

---

## Det skal du bruge

- En OVHcloud-konto.
- **Et skriftligt ja fra OVH** til, at du må drive en VPN-tjeneste, som andre
  bruger. Spørg deres support, før du bestiller.
- Et domæne, hvor du kan oprette DNS-poster, fx `eksempel.dk`. API'en får
  adressen `api.eksempel.dk`.
- En SSH-nøgle på din pc (trin 1).
- En SMTP-konto (mailserver) til bekræftelses- og nulstillingsmails. Den kan
  vente til efter første test.

I guiden står `api.eksempel.dk`, `API_IP` og `NODE_IP`. Erstat dem med dit
eget domæne og dine egne IP-adresser.

Alle kommandoer på serverne køres som root. Log ind, og skriv `sudo -i`
først.

---

## Den hurtige vej: to scripts

Trin 3–5 nedenfor er samlet i to scripts, som gør det hele og tjekker
undervejs:

- `deploy/setup-api.sh` til API-serveren.
- `deploy/setup-node.sh` til VPN-serveren.

Hjemmesiden sættes op med et tredje script, `deploy/setup-web.sh` (se
[trin 11](#11-hjemmeside)).

Begge kan køres igen senere for at opdatere NOVER. Dine indstillinger og
data bliver ikke rørt.

Lav først trin 1 (bestilling) og trin 2 (DNS). Kør så:

**På API-serveren** (`ssh ubuntu@API_IP`):

```sh
curl -fsSLO https://raw.githubusercontent.com/noname0101-main/Claude-Code/refs/heads/claude/inspiring-dirac-c7d3b4/nover/deploy/setup-api.sh
sudo bash setup-api.sh api.eksempel.dk din@mail.dk
```

Scriptet udskriver administratorens adgangskode én gang. Gem den.

**På VPN-serveren** (`ssh ubuntu@NODE_IP`). Eksemplet er Gravelines; brug
dit eget id, land, by og koordinater (se trin 5.2):

```sh
curl -fsSLO https://raw.githubusercontent.com/noname0101-main/Claude-Code/refs/heads/claude/inspiring-dirac-c7d3b4/nover/deploy/setup-node.sh
sudo bash setup-node.sh api.eksempel.dk fr-gra-1 FR France Gravelines 50.9869 2.1281
```

VPN-scriptet stopper og viser en `sudo napi server add …`-kommando.

1. Kør den på API-serveren, gerne i et andet SSH-vindue. Den udskriver et
   node-token, der starter med `nvn_`.
2. Indsæt tokenet i VPN-scriptet. Scriptet starter så VPN'en og tjekker, at
   API'en genkender serveren.

Fortsæt derefter med trin 6 (brugere og abonnement). Stopper et script med
en fejl, står årsagen på skærmen, og de manuelle trin nedenfor forklarer,
hvad scriptet gør.

---

## 1. SSH-nøgle og bestilling

**SSH-nøgle** (PowerShell på Windows, eller Terminal på Mac/Linux):

```powershell
ssh-keygen -t ed25519
type $env:USERPROFILE\.ssh\id_ed25519.pub
```

Kopiér linjen, der starter med `ssh-ed25519`. Den indsætter du hos OVH.

**Bestil to VPS'er hos OVH:**

1. **VPS-3** til VPN'en:
   - Vælg et europæisk datacenter tæt på dine brugere.
   - Noter, hvilken by datacentret ligger i. Den skal bruges til kortet i trin 5.2.
2. **VPS-1** til API'en: et datacenter i Europa (gerne det samme).
   Er VPS-1 udsolgt, kan du vælge et andet datacenter, en VPS-2 eller en
   lille Ubuntu 24.04-server hos en anden udbyder. API-serveren sender ikke
   VPN-trafik, så den behøver hverken være hurtig eller ligge hos OVH. Brug
   **ikke** en ekstra IP-adresse på VPS-3 i stedet: API'en skal ligge på en
   anden maskine end VPN'en.

Til begge:

- **Billede (OS):** Ubuntu 24.04.
- **SSH-nøgle:** indsæt nøglen fra før.

Når serverne er klar, sender OVH en mail med hver servers **IPv4-adresse** og
**brugernavn** (normalt `ubuntu`). Skriv adresserne ned:

- `API_IP` = VPS-1's IPv4-adresse
- `NODE_IP` = VPS-3's IPv4-adresse

Log ind fra din pc med:

```powershell
ssh ubuntu@API_IP
```

Har du slået OVH's netværksfirewall til i kontrolpanelet (den er slået fra
som standard), skal disse porte være åbne:

- TCP 22, 80 og 443 til API-serveren.
- TCP 22 og UDP 51443 til VPN-serveren.

---

## 2. DNS

Opret hos din domæneudbyder en **A-post**:

| Navn | Type | Værdi |
|---|---|---|
| `api` | A | `API_IP` |

Opret **ikke** en AAAA-post (IPv6) til `api`. Så går forbindelsestjekket
altid over IPv4, og du behøver ikke registrere VPN-serverens IPv6-adresse.

Kontrollér det fra din pc (det kan tage op til en time, før posten virker):

```powershell
nslookup api.eksempel.dk
```

---

## 3. Byg NOVER (på begge servere)

Gør dette på **både** API-serveren og VPN-serveren:

```sh
ssh ubuntu@API_IP        # og senere: ssh ubuntu@NODE_IP
sudo -i

apt update && apt -y upgrade
apt install -y git curl

# Hent koden. Indtil pull request #3 er merget, ligger den på denne branch;
# derefter kan du udelade "-b ...".
git clone --depth 1 -b claude/inspiring-dirac-c7d3b4 https://github.com/noname0101-main/Claude-Code.git
cd ~/Claude-Code/nover

# Installér den Go-version, som projektet kræver (står i go.mod).
GOVER=$(awk '/^go /{print $2}' go.mod)
curl -fsSLo /tmp/go.tgz "https://go.dev/dl/go${GOVER}.linux-amd64.tar.gz"
rm -rf /usr/local/go && tar -C /usr/local -xzf /tmp/go.tgz
export PATH=$PATH:/usr/local/go/bin
go version

# Byg serverprogrammerne. De havner i dist/.
scripts/build.sh linux/amd64
ls dist/
```

`dist/` indeholder bl.a. `nover-api-linux-amd64` (API'en) og
`nover-linux-amd64` (VPN-serveren).

Spørger `apt` i en blå boks, om tjenester skal genstartes, så tryk Enter.
Har opgraderingen installeret en ny kernel, så genstart serveren med
`reboot` og log ind igen.

---

## 4. API-serveren (VPS-1)

Log ind på API-serveren, skriv `sudo -i`, og sæt dit domæne én gang:

```sh
API_DOMAIN=api.eksempel.dk
cd ~/Claude-Code/nover
```

Variablen forsvinder, hvis du logger ud. Sæt den igen, hvis du fortsætter
senere.

### 4.1 Pakker

```sh
apt install -y postgresql caddy
```

### 4.2 Bruger, mappe og database

```sh
useradd --system --home /nonexistent --shell /usr/sbin/nologin nover-api
install -m 0755 dist/nover-api-linux-amd64 /usr/local/bin/nover-api
install -d -m 0750 -g nover-api /etc/nover

# Database med en tilfældig adgangskode, som kun gemmes i en fil, der kun
# nover-api kan læse.
DBPASS=$(openssl rand -hex 24)
sudo -u postgres psql -q -c "CREATE ROLE nover LOGIN PASSWORD '$DBPASS'"
sudo -u postgres createdb --owner nover nover
install -m 0600 -o nover-api /dev/null /etc/nover/database-url
echo "postgres://nover:$DBPASS@127.0.0.1:5432/nover?sslmode=disable" >/etc/nover/database-url
unset DBPASS
```

### 4.3 Indstillinger

```sh
install -m 0600 /dev/null /etc/nover/api.env
cat >/etc/nover/api.env <<EOF
NOVER_ENV=production
NOVER_PUBLIC_URL=https://$API_DOMAIN
NOVER_LISTEN=127.0.0.1:8080
NOVER_TRUSTED_PROXIES=127.0.0.1,::1
NOVER_ADMIN_LISTEN=127.0.0.1:8081
NOVER_DATABASE_URL_FILE=/etc/nover/database-url
NOVER_DNS=10.64.0.1
NOVER_ALLOW_REGISTRATION=true
# Sæt til true, når mail (nedenfor) virker.
NOVER_REQUIRE_VERIFIED_EMAIL=false
NOVER_TRIAL_DAYS=0
# true: alle konti uden abonnement kan forbinde gratis.
NOVER_FREE_ACCESS=false
NOVER_DEFAULT_MAX_DEVICES=5
NOVER_LOG_LEVEL=info

# Mail til bekræftelses- og nulstillingskoder. Fjern # og udfyld, når du har
# en SMTP-konto. Læg adgangskoden i /etc/nover/smtp-password (se nedenfor).
#NOVER_SMTP_HOST=smtp.eksempel.dk
#NOVER_SMTP_PORT=587
#NOVER_SMTP_USER=nover@eksempel.dk
#NOVER_SMTP_PASSWORD_FILE=/etc/nover/smtp-password
#NOVER_SMTP_FROM=NOVER <no-reply@eksempel.dk>
EOF
```

Når du senere slår mail til, gemmer du SMTP-adgangskoden sådan:

```sh
install -m 0600 -o nover-api /dev/null /etc/nover/smtp-password
nano /etc/nover/smtp-password       # skriv adgangskoden, gem med Ctrl+O, luk med Ctrl+X
systemctl restart nover-api
```

### 4.4 HTTPS med Caddy

Caddy henter selv et gratis certifikat fra Let's Encrypt. Det kræver, at
DNS-posten fra trin 2 virker.

```sh
cat >/etc/caddy/Caddyfile <<EOF
$API_DOMAIN {
    reverse_proxy 127.0.0.1:8080
}
EOF
systemctl reload caddy
```

### 4.5 Start API'en

```sh
install -m 0644 deploy/nover-api.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now nover-api
systemctl status nover-api --no-pager
curl -s https://$API_DOMAIN/v1/health; echo
```

Svaret skal indeholde `"status":"ok"`. Hvis curl melder
en certifikatfejl, så vent et minut, til Caddy har hentet certifikatet, og
prøv igen. Se `journalctl -u caddy -n 50`, hvis det bliver ved.

### 4.6 Genvej til admin-kommandoer

API'ens kommandolinje skal køre som `nover-api`-brugeren med indstillingerne.
Lav en genvej (skal laves igen, hvis du logger ud):

```sh
napi() { systemd-run --quiet --pipe --wait -p User=nover-api -p EnvironmentFile=/etc/nover/api.env /usr/local/bin/nover-api "$@"; }
```

### 4.7 Administrator og dashboard

```sh
napi create-admin -email din@mail.dk </dev/null
```

Kommandoen udskriver en genereret adgangskode. Gem den i din
adgangskodemanager.

**Ny adgangskode** til en konto (også din egen), fx hvis du har glemt den.
Uden SMTP kan man ikke nulstille den via mail. Skriv adgangskoden, når der
står "Ny adgangskode:". Den vises ikke, og den gemmes ikke i historikken.
Kontoen bliver logget ud alle steder.

```sh
read -rsp 'Ny adgangskode: ' PW; echo
printf '%s\n' "$PW" | napi set-password -email din@mail.dk; unset PW
```

Dashboardet ligger på **https://api.eksempel.dk/admin/**, når
`NOVER_ADMIN_PUBLIC=true` står i `/etc/nover/api.env` (det sætter
`setup-api.sh`). Der kræver det **totrinslogin**: din adgangskode og en kode
fra en godkendelsesapp på telefonen. Se afsnit 12.

Det kan også nås gennem SSH, uden totrinslogin. På din pc:

```powershell
ssh -L 8081:127.0.0.1:8081 ubuntu@API_IP
```

Lad vinduet stå åbent, og åbn **http://localhost:8081/admin/** i Firefox,
Chrome eller Edge.

---

## 5. VPN-serveren (VPS-3)

Log ind på VPN-serveren (`ssh ubuntu@NODE_IP`), skriv `sudo -i`, og sæt
dit domæne:

```sh
API_DOMAIN=api.eksempel.dk
cd ~/Claude-Code/nover
```

### 5.1 Pakker, program og nøgle

```sh
apt install -y nftables unbound
install -m 0755 dist/nover-linux-amd64 /usr/local/bin/nover
install -d -m 0700 /etc/nover
nover genkey -o /etc/nover/server.key
nover pubkey </etc/nover/server.key
```

Den sidste kommando udskriver serverens **offentlige nøgle**. Kopiér den.

Tjek, at serveren selv bruger den adresse, du har skrevet ned:

```sh
curl -s https://$API_DOMAIN/v1/connection/check; echo
```

`"ip"` i svaret skal være `NODE_IP`. Hvis ikke, så brug den adresse, der står
der, som `NODE_IP` i resten af guiden.

### 5.2 Hvor ligger datacentret?

Find byen for det datacenter, du valgte i trin 1 (det står i
OVH-kontrolpanelet). Slå byens koordinater op i decimalgrader, fx på
Wikipedia eller OpenStreetMap (Frankfurt er fx 50.1109 og 8.6821). Koordinaterne bestemmer, hvor serveren
står på kortet i appen. Brug den rigtige by: appen viser placeringen, som du
skriver den.

### 5.3 Registrér serveren i API'en

Dette gøres på **API-serveren** (med `napi`-genvejen fra trin 4.6).
Eksemplet er et datacenter i Frankfurt. Erstat id, land, by, IP, nøgle og
koordinater med dine egne:

```sh
napi server add -id de-fra-1 -country-code DE -country Germany -city Frankfurt \
    -endpoint NODE_IP:51443 -public-key NODENS_OFFENTLIGE_NØGLE \
    -exit-ipv4 NODE_IP -latitude 50.1109 -longitude 8.6821
```

- `-id` er et fast navn, du selv vælger, fx land-by-nummer.
- `-country` og `-city` skrives på engelsk, som de vises i appen.
- `-exit-ipv4` **skal** være VPN-serverens offentlige adresse. API'en bruger
  den til at genkende NOVER-trafik.

Kommandoen udskriver et **node-token** (starter med `nvn_`). Det vises kun
én gang. Kopiér det.

Du kan også oprette serveren i dashboardet under **Servers → Add server**.

### 5.4 Token og indstillinger (på VPN-serveren)

```sh
install -m 0600 /dev/null /etc/nover/node-token
nano /etc/nover/node-token          # indsæt nvn_…-tokenet, gem med Ctrl+O, luk med Ctrl+X

install -m 0600 /dev/null /etc/nover/server.toml
cat >/etc/nover/server.toml <<EOF
[server]
private_key_file = "/etc/nover/server.key"
listen_port = 51443
interface = "nover0"
# Serverens adresser i tunnelen. Brugerne får adresser fra samme net.
address = ["10.64.0.1/10", "fd6e:6f76:6572::1/64"]
nat = "masquerade"
user = "nobody"

[managed]
api_url = "https://$API_DOMAIN"
node_token_file = "/etc/nover/node-token"
EOF
```

### 5.5 DNS til brugerne

Brugerne slår domænenavne op via VPN-serveren (adressen `10.64.0.1` inde i
tunnelen). Indstillingen svarer kun brugere i tunnelen og logger ingen
opslag:

```sh
install -m 0644 deploy/unbound-nover.conf /etc/unbound/unbound.conf.d/nover.conf
systemctl restart unbound
systemctl status unbound --no-pager
```

### 5.6 Start VPN'en

```sh
install -m 0644 deploy/nover-server.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now nover-server
journalctl -u nover-server -n 30 --no-pager
```

NOVER opsætter selv NAT og videresendelse og fjerner dem igen, når den
stopper. Ubuntu på OVH har ingen aktiv firewall, så der er ikke mere at åbne.
Slår du selv `ufw` til, skal VPN-porten og DNS i tunnelen åbnes:

```sh
ufw allow OpenSSH
ufw allow 51443/udp
ufw allow in on nover0 to any port 53
```

Tjek fra **API-serveren**, at VPN-serveren melder sig:

```sh
napi server list
```

Serveren skal stå som **online** inden for et halvt minut. Kør så
forbindelsestjekket igen fra **VPN-serveren**:

```sh
curl -s https://$API_DOMAIN/v1/connection/check; echo
```

Nu skal der stå `"nover":true` og serverens id. Det betyder, at API'en
genkender VPN-serverens adresse, og appens forbindelsestjek vil virke.

---

## 6. Brugere og abonnement

Brugere opretter selv en konto i appen eller på **https://api.eksempel.dk/konto/**.
De kan først forbinde, når de har et aktivt abonnement. Det køber de selv
med kort på kontosiden, når du har sat betaling op (afsnit 12), eller de
indløser en kode, du har lavet i dashboardet. Du kan også give abonnementer
på **API-serveren**:

```sh
napi grant -email bruger@mail.dk -days 30     # 30 dage
napi grant -email dig@mail.dk -forever        # uden udløb
napi grant -email bruger@mail.dk -cancel      # stop
```

Det samme kan gøres i dashboardet. Vil du give alle nye konti en prøveperiode,
så sæt `NOVER_TRIAL_DAYS=7` i `/etc/nover/api.env` og kør
`systemctl restart nover-api`.

**Gratis adgang for alle**, fx mens NOVER er under udvikling: Så kan alle,
der opretter en konto, forbinde med det samme, uden abonnement. Slå det til
og fra i dashboardet under **Settings → Free access**. Slår du det fra,
mister konti uden abonnement adgangen inden for et minut, mens dem med et
betalt abonnement, en kode eller et abonnement fra dig beholder den. Hjemmesiden spørger API'en og skriver selv, om
NOVER er gratis lige nu. Husk, at alle med appen så kan bruge din
VPN-server, og at trafikken kommer fra din servers IP-adresse.

---

## 7. Apps med din adresse

Apps skal bygges med din API-adresse. Ellers er de udviklingsudgaver og
viser "Udviklingstilstand".

**Uden at bygge selv:** Skriv din adresse i `NOVER_RELEASE_API_BASE` øverst i
`.github/workflows/nover.yml`. Så bygger GitHub et Windows-installationsprogram
(`nover-windows-installer`) og en Android-APK (`nover-android-test-apk`),
som du henter under **Actions** → kørslen → **Artifacts** (kræver login på
GitHub). Når alle test er bestået, lægges de også i udgivelsen
**nover-nyeste** under **Releases**, hvor alle kan hente dem, også fra en
telefon.
- Installationsprogrammet er ikke kodesigneret, så Windows viser en advarsel
  ("Windows beskyttede din pc" → **Flere oplysninger** → **Kør alligevel**).
- APK'en er signeret med en nøgle, der skifter for hver build. Afinstallér
  den gamle, før du installerer en nyere. Til Google Play skal Android-appen
  signeres med din egen nøgle (se nedenfor).

**Windows** (på en Windows-pc med .NET 8 SDK, Go og Inno Setup 6):

```powershell
cd Claude-Code\nover
powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1 -BuildService -ApiBase https://api.eksempel.dk
# Læg wintun.dll (amd64, fra https://www.wintun.net) i apps\windows\out\service, og kør så:
powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1 -BuildService -Installer -ApiBase https://api.eksempel.dk
```

Installationsprogrammet ender i `apps\windows\out\installer`.

**Android** (med Android SDK og NDK, se [DEVELOPMENT.md](../DEVELOPMENT.md)):

```sh
cd apps/android
scripts/build-engine.sh
./gradlew assembleRelease -Pnover.apiBaseUrl=https://api.eksempel.dk
```

Release-APK'en skal signeres med din egen nøgle, før den kan installeres.

---

## 8. Første test

1. Installér appen, opret en konto, og giv kontoen et abonnement (trin 6).
2. Tryk **Forbind**.
   - Appen viser "Forbinder", mens tunnelen sættes op, og trafikken bliver
     tjekket.
   - **"Beskyttet"** vises kun, når tunnelen er oppe, og API'en har bekræftet,
     at trafikken kommer ud fra VPN-serveren.
3. Serveren står på kortet i den by, du indtastede. ↓/↑ viser trafikken
   gennem tunnelen lige nu.

**Hvis noget ikke virker**

Siger appen "Tunnelen er oprettet, men trafikken kunne ikke bekræftes", så
kør tjekket på VPN-serveren og tryk **Forbind** i appen, mens det lytter.
Det ændrer ingenting og siger, hvor trafikken stopper:

```sh
curl -fsSLO https://raw.githubusercontent.com/noname0101-main/Claude-Code/refs/heads/claude/inspiring-dirac-c7d3b4/nover/deploy/check-node.sh
sudo bash check-node.sh
```

Android-appen skriver også, hvor tjekket stoppede, efter beskeden:

| Android-appen siger | Det betyder |
|---|---|
| Navneopslag (DNS) gennem tunnelen mislykkedes. | unbound på VPN-serveren svarer ikke på 10.64.0.1. Se `systemctl status unbound` og check-node.sh. |
| Der kunne ikke oprettes forbindelse til NOVER gennem tunnelen. | VPN-serveren sender ikke trafikken videre (videresendelse eller NAT). check-node.sh viser hvilken. |
| Forbindelsen gennem tunnelen gik i stå under krypteringen (TLS). | Små pakker kommer igennem, store gør ikke. Typisk netværket mellem enheden og VPN-serveren (MTU). Prøv et andet netværk, fx mobildata i stedet for wi-fi. |
| NOVER svarede ikke gennem tunnelen. | API-serveren svarer ikke. Se `systemctl status nover-api` på API-serveren. |
| Tjekket så trafikken komme fra *adresse*, som ikke er en NOVER-server. | Trafikken kom ud fra en anden adresse end den, VPN-serveren er registreret med. Er adressen VPN-serverens IPv6, eller en helt anden, så send den til udvikleren. |
| Trafikken kom ud gennem en anden NOVER-server end den, du valgte. | To VPN-servere har samme udgangsadresse. |
| Tjekket svarede med HTTP-fejl 429. | For mange tjek på kort tid. Vent et minut. |

| Det du ser | Typisk årsag |
|---|---|
| `verification_failed` | `-exit-ipv4` er ikke VPN-serverens adresse (tjek `curl …/v1/connection/check` fra VPN-serveren), eller API'en kører på samme IP som VPN-serveren. |
| Serveren står ikke som online | Forkert token i `/etc/nover/node-token`, eller forkert `api_url`. Se `journalctl -u nover-server`. |
| Forbundet, men ingen hjemmesider åbner | unbound kører ikke (`systemctl status unbound`), eller UDP 51443 er lukket i OVH's firewall. |
| `no_subscription` | Kontoen har ikke noget abonnement (trin 6). |
| Certifikatfejl på `api.eksempel.dk` | DNS-posten peger ikke på API_IP endnu, eller port 80/443 er lukket. Se `journalctl -u caddy`. |

---

## 9. Opdatering

På hver server, når der er ny kode:

```sh
sudo -i
export PATH=$PATH:/usr/local/go/bin
cd ~/Claude-Code && git pull && cd nover && scripts/build.sh linux/amd64

# API-serveren (databasen opdateres automatisk ved start):
install -m 0755 dist/nover-api-linux-amd64 /usr/local/bin/nover-api && systemctl restart nover-api

# VPN-serveren (forbundne brugere genopretter selv forbindelsen):
install -m 0755 dist/nover-linux-amd64 /usr/local/bin/nover && systemctl restart nover-server
```

---

## 10. Drift

- **Backup af databasen** (på API-serveren). Gem filen et andet sted end på
  serveren:

  ```sh
  sudo -u postgres pg_dump nover >/root/nover-$(date +%F).sql
  ```

  VPN-serverens nøgle ligger kun på VPN-serveren. Mister du den, opretter du
  bare serveren igen med en ny nøgle.
- **Misbrugsklager:** OVH sender klager over trafik fra VPN-serverens adresse
  til dig. Svar hurtigt.
- **Ingen "no-logs"-løfte:** NOVER gemmer ikke brugernes trafik, og
  VPN-serveren skriver ikke brugernes IP-adresser i loggen. Men OVH, Caddy og
  Ubuntu kan logge, og ingen uafhængig revision har fundet sted. Hvad NOVER
  gemmer, står i [SECURITY.md](../SECURITY.md).
- **Flere byer:** Gentag trin 3 og 5 med en ny VPS-3 og et nyt `-id`. Hver
  server får sin egen prik på kortet.
- **Hvor meget kan VPN-serveren klare?** Kør på VPN-serveren:

  ```sh
  nover bench -download URL-TIL-EN-STOR-FIL
  ```

  Den måler, hvor meget krypteret trafik CPU'en kan nå, hvor mange nye
  forbindelser den kan tage i sekundet, hvor meget hukommelse hver enhed
  bruger og (med `-download`) hvor hurtigt serveren henter fra internettet.
  Til sidst står et skøn over, hvor mange brugere der kan være på samtidig.
  Den ændrer intet, men bruger alle CPU-kerner i ca. 20 sekunder, så kør den
  helst, når få er forbundet. Uden `-download` mangler den vigtigste grænse:
  den hastighed, OVH giver VPS'en.

---

## 11. Hjemmeside

Hjemmesiden (`web/`) viser, hvad NOVER kan, den rigtige serverliste med kort,
download, spørgsmål og svar og en privatlivspolitik. Den sætter ingen cookies
og henter intet fra andre. Den kan ligge på VPN-serveren, men ikke i samme
Caddy-opsætning som API'en.

1. **Opdatér API-serveren**, så den kan levere serverlisten til siden. Kør
   det samme som i "Den hurtige vej" igen. Dine data bliver ikke rørt:

   ```sh
   curl -fsSLO https://raw.githubusercontent.com/noname0101-main/Claude-Code/refs/heads/claude/inspiring-dirac-c7d3b4/nover/deploy/setup-api.sh
   sudo bash setup-api.sh api.eksempel.dk din@mail.dk
   ```

2. **DNS** hos din domæneudbyder. Opret to A-poster til **VPN-serverens** IP:

   | Type | Navn | Peger på |
   |---|---|---|
   | A | `@` (selve domænet) | VPN-serverens IPv4 |
   | A | `www` | VPN-serverens IPv4 |

   Slet andre A- og AAAA-poster for `@` og `www`, fx udbyderens
   standardside. `api` skal blive ved med at pege på API-serveren.
3. **Kontakt-e-mail:** Opret adressen (fx `kontakt@eksempel.dk`) som
   mailboks eller videresendelse hos din domæneudbyder. Den står på siden.
4. **På VPN-serveren:**

   ```sh
   curl -fsSLO https://raw.githubusercontent.com/noname0101-main/Claude-Code/refs/heads/claude/inspiring-dirac-c7d3b4/nover/deploy/setup-web.sh
   sudo bash setup-web.sh eksempel.dk api.eksempel.dk kontakt@eksempel.dk
   ```

   Scriptet tjekker DNS, sætter HTTPS op og åbner port 80 og 443 i `ufw`,
   hvis den er slået til. `www.eksempel.dk` sender videre til `eksempel.dk`.

**Downloads på siden:** Scriptet henter selv de nyeste app-filer
(Windows-installationsprogrammet og Android-APK'en) og lægger dem på
downloadsiden og som knapper på forsiden. GitHub bygger dem, hver gang koden
ændres og alle test er bestået, og lægger dem i udgivelsen **nover-nyeste** under **Releases**
i dit repository. Kør scriptet igen for at få en nyere udgave på siden. Du
behøver ikke kopiere noget fra din pc.

Vil du hellere lægge filerne på selv, så kopiér dem til
`/opt/nover/downloads/` på VPN-serveren og kør scriptet med
`NOVER_WEB_RELEASE=` foran (så henter det ingenting).

Siden viser filernes størrelse og SHA-256, så brugerne kan tjekke dem.

**Dataansvarlig:** Privatlivspolitikken nævner "NOVER" som dataansvarlig.
Skriv dit eget navn (eller firmanavn) ind, før du sælger noget:

```sh
sudo NOVER_WEB_OWNER="Dit Navn" bash setup-web.sh eksempel.dk api.eksempel.dk kontakt@eksempel.dk
```

Når du har et CVR-nummer, skal firmanavn, adresse og CVR også stå på siden.

---

## 12. Salg: priser, betaling og dashboard

NOVER kan sælge abonnementer selv: kunderne betaler med kort på
**https://api.eksempel.dk/konto/**, og abonnementet fornyes automatisk, indtil
de opsiger det. Betalingen går gennem **Stripe**; NOVER ser aldrig kortnumre.
Fra start er der to planer: 49 kr. om måneden og 449 kr. om året, begge med
5 enheder og alle servere. Priserne ændrer du i dashboardet.

Gør det i denne rækkefølge. Intet bliver solgt, før du selv åbner for salget
i trin 5.

1. **Opdatér API-serveren**, som i afsnit 11, trin 1. Scriptet tilføjer
   `NOVER_ADMIN_PUBLIC=true` og `NOVER_WEBSITE_URL` i `/etc/nover/api.env`.
   Opdatér også hjemmesiden med `setup-web.sh`, så den viser priserne.

2. **Totrinslogin til dashboardet.** Installér en godkendelsesapp på
   telefonen (fx Google Authenticator, Microsoft Authenticator, 1Password,
   Bitwarden eller Aegis). Kør på API-serveren:

   ```sh
   sudo napi admin-2fa -email din@mail.dk
   ```

   Scan QR-koden i terminalen med appen (eller skriv nøglen under den ind),
   og skriv den 6-cifrede kode, appen viser. Nu kan du logge ind på
   **https://api.eksempel.dk/admin/** med adgangskode og kode. Mister du
   telefonen, så kør kommandoen igen (ny nøgle), eller med `-off`.

3. **Stripe-konto.** Opret en konto på stripe.com. Du kan teste med det
   samme; før du kan tage imod rigtige penge, skal Stripe have dine
   oplysninger (CPR eller CVR og bankkonto). Find den **hemmelige nøgle** i
   Stripes dashboard under *Developers → API keys*. Start med
   **testnøglen** (`sk_test_...`).

   Kør på API-serveren:

   ```sh
   sudo nover-api stripe-setup
   ```

   Sæt nøglen ind, når den spørger. Den vises ikke, mens du skriver, og den
   skal **aldrig** sendes i en mail eller chat. Kommandoen opretter selv
   webhooken og kundeportalen i Stripe, gemmer nøglerne, så kun API'en kan
   læse dem, og genstarter API'en.

4. **I dashboardet** (**https://api.eksempel.dk/admin/**):
   - **Settings → Seller:** dit navn (eller firmanavn), adresse og e-mail, og
     CVR-nummer, hvis du har et. Det står i handelsbetingelserne, som
     kunderne skal acceptere.
   - **Plans & prices:** tjek priserne. En prisændring gælder nye køb;
     dem, der allerede betaler, beholder deres pris.
   - Læs **handelsbetingelserne** på https://api.eksempel.dk/konto/vilkaar.
     De passer til, hvordan NOVER virker, men er en skabelon: få dem
     gennemlæst af en, der kender reglerne, før du sælger.

5. **Åbn for salget** under **Settings → Sales**. Prøv et køb på
   kontosiden med testkortet **4242 4242 4242 4242** (en vilkårlig fremtidig
   udløbsdato og CVC). Abonnementet dukker op under **Payments** i
   dashboardet og i appen. Prøv også at opsige under **Betaling** på
   kontosiden.

6. **Slå gratis adgang fra** under **Settings → Free access**, når du vil
   have, at man skal betale.

7. **Gå live:** kør `sudo nover-api stripe-setup` igen med den rigtige nøgle
   (`sk_live_...`) og skriv `LIVE`, når den spørger. Hjemmesiden og
   kontosiden holder op med at skrive "testtilstand".

**Koder:** Under **Codes** i dashboardet laver du koder, der giver et antal
dage på en plan, fx til konkurrencer eller venner. Koderne vises kun én gang,
når du laver dem; kopiér dem straks. Kunderne indløser dem på kontosiden.
Har en kunde både en kode og køber et abonnement, starter betalingen først,
når kodens dage er brugt.

**Moms:** Priserne er de samlede priser, kunderne betaler. NOVER lægger ikke
moms til. Skal din virksomhed opkræve moms, skal den være med i prisen; spørg
en revisor, hvis du er i tvivl. Stripe sender kvitteringer på mail, hvis du
slår det til i Stripes dashboard under *Settings → Customer emails*.

**Bogføring:** Betalingerne står i Stripe og under **Payments** i
dashboardet. De skal gemmes i fem år.
