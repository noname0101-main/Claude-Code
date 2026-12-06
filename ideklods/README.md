# Idéklods

En hjemmeside med en AI, der hjælper dig med at lave Roblox-spil. Den finder på idéer, skriver Luau-kode og forklarer, hvor koden skal ligge i Roblox Studio. Den kan også meget mere.

![Forsiden af Idéklods: mørk og enkel, med overskriften "Fra idé til spil i Roblox Studio"](skaermbillede.png)

Idéklods bruger [OpenRouter](https://openrouter.ai), der giver adgang til hundredvis af AI-modeller gennem én nøgle. Som standard bruger den Claude Sonnet 5.5, men du kan vælge en billigere model eller en gratis.

## Det kan Idéklods

| Værktøj | Hvad du får |
| --- | --- |
| **Spilidé** | En hel idé til et spil: gameplay, funktioner, progression, butik og de første 5 skridt i Studio. Eller tre korte idéer at vælge mellem. Tryk **Overrask mig**, hvis du ikke ved, hvad du vil lave. |
| **Luau-script** | Kode, der virker, en forklaring på hvad du skal oprette i Studio, og hvordan du tester det. Koden håndterer penge, point og køb på serveren, så den er svær at snyde i. |
| **Navn og spilside** | 10 navne, en beskrivelse til spilsiden og idéer til ikon og thumbnails |
| **Bane og kort** | Områder, forhindringer, et lille kort tegnet med tegn, lys og hemmeligheder |
| **Gamepasses og butik** | Gamepasses og Developer Products med Robux-priser, gratis belønninger og kode til MarketplaceService |
| **Opdatering og events** | Den næste store nyhed, et event, koder og en færdig opdateringslog |
| **Historie og figurer** | En verden, NPC'er med replikker, quests og dialog |
| **Fejlfinding** | Sæt din kode og fejlbesked ind, så finder AI'en fejlen og retter den |
| **Spørg om alt** | Spørg om Roblox Studio, Luau, eller hvordan du får flere spillere |

Under hvert svar kan du **bygge videre** ("Gør den mere vild", "Skriv scriptet til hovedmekanikken") eller skrive din egen besked. Du kan også kopiere svaret, downloade det som en fil, eller gemme det i **Idébanken**, hvor du kan åbne det igen senere og arbejde videre.

Under **Indstillinger** vælger du model og sprog (dansk eller engelsk). Der kan du også bestemme, hvor meget **fantasi** AI'en skal bruge.

## Kom i gang

Du skal bruge en OpenRouter-nøgle. Lav en på <https://openrouter.ai/settings/keys>, og køb credits på <https://openrouter.ai/settings/credits>. Har du ingen credits, kan du vælge **Gratis model** under Indstillinger.

Du kan bruge Idéklods på tre måder.

### A. Med serveren (nøglen bliver på din computer)

Du skal bruge [Node.js](https://nodejs.org) 18 eller nyere. Idéklods har ingen andre afhængigheder.

```sh
export OPENROUTER_API_KEY="din-nøgle"    # macOS og Linux
setx OPENROUTER_API_KEY "din-nøgle"      # Windows (åbn derefter en ny terminal)

cd ideklods
npm start
```

Åbn <http://localhost:3333>. Browseren ser aldrig nøglen: den taler kun med serveren, og serveren taler med OpenRouter.

Du kan sætte en anden standardmodel med `IDEKLODS_MODEL` og en anden port med `PORT`:

```sh
IDEKLODS_MODEL="anthropic/claude-haiku-5.5" PORT=8080 npm start
```

### B. Uden server

Åbn `public/index.html` direkte i browseren, eller læg mappen `public/` på en hjemmeside, fx GitHub Pages. Siden beder om din nøgle og gemmer den kun i din egen browser. Browseren sender den direkte til OpenRouter.

Gør det kun på din egen computer. Alle, der bruger samme browser, kan se nøglen. Del aldrig din nøgle med andre.

### C. På din egen VPS

Har du en VPS med Ubuntu eller Debian, kan du lægge Idéklods på nettet med én kommando. Log ind på VPS'en med SSH (fx `ssh root@din-ip-adresse`), og kør:

```sh
curl -fsSL https://raw.githubusercontent.com/noname0101-main/Claude-Code/claude/jolly-clarke-7osb4r/ideklods/deploy/installer.sh | sudo bash
```

Første gang spørger scriptet, hvordan siden skal bruges:

1. **Åben for alle.** Hver bruger skriver sin egen OpenRouter-nøgle. Den bliver gemt i brugerens browser og sendt direkte til OpenRouter, så det koster dig ikke noget, når andre bruger siden.
2. **Fælles nøgle med adgangskode.** Du indsætter en OpenRouter-nøgle og vælger et brugernavn og en adgangskode. Siden beder om dem, før den vises. Caddy sætter nøglen på, når beskederne går videre til OpenRouter, så browseren aldrig ser den. Nøglen ligger i `/etc/ideklods/noegle.env`, som kun root kan læse, og adgangskoden bliver kun gemt som en hash.

Scriptet installerer webserveren [Caddy](https://caddyserver.com), henter siden fra GitHub og sætter HTTPS op. Til sidst skriver det adressen, fx `https://203-0-113-7.sslip.io`, som er din IP-adresse med bindestreger. [sslip.io](https://sslip.io) sender den adresse videre til din IP, så siden kan få et HTTPS-certifikat uden et domæne.

Har du et domæne, så lav en A-record, der peger på VPS'ens IP-adresse, og sæt `DOMAENE` foran `bash`:

```sh
curl -fsSL https://raw.githubusercontent.com/noname0101-main/Claude-Code/claude/jolly-clarke-7osb4r/ideklods/deploy/installer.sh | sudo DOMAENE=ideklods.dk bash
```

- **Opdatering:** Kør den samme kommando igen. Scriptet husker dine valg og henter den nyeste udgave af siden.
- **Skift nøgle, adgangskode eller måde:** Sæt `SKIFT=1` foran `bash`, så spørger scriptet forfra.
- **Sæt et loft på nøglen:** Bruger I en fælles nøgle, så sæt et beløb under "Credit limit" på <https://openrouter.ai/settings/keys>. Så kan nøglen aldrig bruge mere end det, heller ikke hvis adgangskoden slipper ud.
- **Sikkerhed:** Caddy sender headere med, der kun lader siden hente sine egne filer og tale med OpenRouter. Beskeder til OpenRouter får hverken brugerens login, cookies eller IP-adresse med.
- **Siden svarer ikke:** Tjek, at port 80 og 443 er åbne i din VPS-udbyders firewall, og se Caddys log med `journalctl -u caddy -n 50`.

## Hvad koster det?

Du betaler OpenRouter for den tekst, modellen læser og skriver. Under hvert svar står, hvad det kostede. Under Indstillinger kan du se, hvad et typisk svar koster med hver model.

Målt med den rigtige OpenRouter, da Idéklods blev bygget:

| Spørgsmål | Model | Pris |
| --- | --- | --- |
| En hel spilidé med "Overrask mig" | Claude Haiku 5.5 | 0,0023 dollar |
| "Find på 10 navne" til den samme idé | Claude Haiku 5.5 | 0,0007 dollar |
| "Hvad er et LocalScript?" | Claude Haiku 5.5 | 0,0002 dollar |

Skønnene under Indstillinger regner med cirka 2.500 tokens ind og 2.000 ud. Ud fra det koster et svar med Claude Sonnet 5.5 omkring 0,025 dollar og med Opus 5.5 omkring 0,05 dollar. Lange svar med meget kode koster mere. Et svar kan højst være 8.000 tokens.

## Sådan virker det

```
Browser  ⇄  server.js (din nøgle)  ⇄  OpenRouter  ⇄  modellen
Browser  ⇄  OpenRouter  ⇄  modellen                     (uden server)
```

Når du trykker på knappen, bygger siden en besked ud fra felterne i formularen og sender den til modellen sammen med instruktionerne i `vaerksted.js`. Instruktionerne beder fx om moderne Luau, kode, der er sikker mod snyd, de rigtige navne fra Roblox Studio og indhold, der passer til Roblox' regler. Svaret kommer tilbage stykke for stykke, så du kan læse med, mens det bliver skrevet.

| Fil | Hvad den gør |
| --- | --- |
| `public/vaerksted.js` | Værktøjerne, felterne og beskederne til AI'en. Her tilføjer du et nyt værktøj. |
| `public/openrouter.js` | Modellerne, danske fejlbeskeder og læsning af svaret, mens det bliver skrevet |
| `public/markdown.js` | Viser svarene pænt og farvelægger Luau-kode. Alt bliver escapet først, så et svar ikke kan indsætte HTML eller scripts. |
| `public/app.js` | Siden: formularer, svar, idébank og indstillinger |
| `public/index.html`, `public/stil.css` | Udseendet: mørkt og enkelt, uden emojis, og det virker også på mobil. Ikonerne er små SVG-tegninger i `app.js`. |
| `server.js` | Viser siden og sender beskeder videre til OpenRouter med nøglen |
| `deploy/installer.sh` | Lægger siden på en Ubuntu- eller Debian-VPS med Caddy og HTTPS, åben for alle eller med fælles nøgle og adgangskode |
| `test/` | Tests med en falsk OpenRouter, så de ikke koster noget |

Idéer, tråde, indstillinger og nøgle (uden server) bliver gemt i browserens `localStorage`. Intet bliver gemt på serveren.

**Sikkerhed:**
- Serveren lytter kun på din egen computer (127.0.0.1) og svarer kun på forespørgsler til `localhost`. Det beskytter mod andre hjemmesider, der prøver at bruge din nøgle (DNS rebinding).
- Serveren sender kun model, beskeder og temperatur videre, og den bestemmer selv den maksimale længde på et svar.
- Sætter du `HOST=0.0.0.0`, kan alle på dit netværk bruge din nøgle. Gør det kun, hvis du ved, hvad du gør.

## Tests

```sh
npm test
```

## Hvis noget går galt

- **"OpenRouter kunne ikke genkende din API-nøgle"**: Tjek nøglen under Indstillinger med knappen **Tjek**. Med serveren skal `OPENROUTER_API_KEY` være sat i den terminal, hvor du starter den.
- **"Der er ikke flere credits"**: Fyld op på <https://openrouter.ai/settings/credits>, eller vælg **Gratis model**.
- **"OpenRouter kender ikke modellen"**: Vælg en model fra listen under Indstillinger.
- **"For mange forespørgsler"**: Gratis modeller har ofte travlt. Vent lidt, eller vælg en anden.
- **Svaret stopper midt i en sætning**: Skriv "Fortsæt" i feltet under svaret.

## Idéer til næste skridt

- Et værktøj, der laver GUI-design med farver og layout
- Del en idé med en ven via et link
- Lad AI'en lave billeder til ikonet og thumbnails
