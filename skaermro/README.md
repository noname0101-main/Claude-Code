<p align="center"><img src="logo.png" width="160" alt="Skærmros logo: et skjold med en voksen, et barn med en tablet og en lås"></p>

# Skærmro

Forældrekontrol til Android uden server. Fra din egen telefon kan du se børnenes skærmtid, sætte grænser, give sengetid og pause, spærre apps og se, hvor telefonen er. Du logger ind med Google, e-mail eller telefonnummer, og den anden forælder kan også være med.

Der er ingen server, intet abonnement og ingen reklamer. Telefonerne taler sammen gennem jeres **eget, gratis Firebase-projekt** hos Google. Det opretter I én gang, og det tager cirka 10 minutter (se [Kom i gang](#kom-i-gang)).

<p>
<img src="skaermbilleder/03-boern.png" width="200" alt="Børnene">
<img src="skaermbilleder/04-barnet.png" width="200" alt="Et barn">
<img src="skaermbilleder/10-barn-spaerret.png" width="200" alt="Spærret app på barnets telefon">
<img src="skaermbilleder/13-barn-forside.png" width="200" alt="Barnets forside">
</p>

<p>
<img src="skaermbilleder/29-boern-pause.png" width="200" alt="Alle børn er på pause, med nedtælling">
<img src="skaermbilleder/30-boern-tablet.png" width="640" alt="Forsiden på en tablet">
</p>

<p>
<img src="skaermbilleder/31-kort.png" width="200" alt="Kortet med Emmas placering og adresse">
<img src="skaermbilleder/32-kort-omtrentlig.png" width="200" alt="Kun omtrentlig placering">
</p>

*På skærmbillederne er kortet et prikkort, fordi det rigtige kort hentes fra internettet. I appen er det et rigtigt kort med veje og huse.*

## Det kan Skærmro

| | Hvad du kan på din telefon |
| --- | --- |
| ⏱️ **Skærmtid** | Se skærmtiden i dag i alt og pr. app. Sæt en daglig grænse og grænser for enkelte apps. Giv ekstra tid i dag med ét tryk (+15 min, +30 min, +1 t) |
| 📊 **Ugeoversigt** | Søjler for de seneste 7 dage med gennemsnit pr. dag. Dage over grænsen er markeret, og grænsen er en stiplet linje |
| 🖼️ **Rigtige app-logoer** | Barnets telefon sender appernes logoer til familien, så du ser YouTube, Roblox osv. med deres egne logoer. Ringens farver følger logoerne |
| 🌙 **Sengetid og pause** | Sengetid, fx 20.30–07.00. Pause med det samme i 30 min, 1 time, 2 timer eller til næste morgen, for ét barn eller for alle børn på én gang |
| ⛔ **Spær apps** | Spær en app helt. Gør en app "altid tilladt", fx en skole-app, så den også virker ved sengetid |
| ✋ **Nye apps skal godkendes** | En app, barnet installerer, kan først åbnes, når I siger ja i appen. Den står under **Venter på dig** med knapperne *Spær* og *Tillad*. Apps, der var på telefonen, da I slog det til, er ikke berørt |
| 🛒 **App-butikker kræver lov** | Play Butik, andre app-butikker og installation af hentede APK-filer er låst. Barnet trykker *Bed om lov til at hente en app*, og I åbner butikkerne i 30 minutter med ét tryk. Køb i apps går også gennem Play Butik, så de er også låst |
| 🎮 **Spær kategorier** | Spær spil, sociale medier, video og streaming, internet-browsere eller kameraet på én gang. Apps, I har sagt ja til eller givet en tidsgrænse, er undtaget |
| 🎒 **Skoletid** | Fx 8.00–14.00 mandag til fredag. I skoletiden virker kun telefon, SMS og apps, der altid er tilladt |
| 🙋 **Bed om lov** | Barnet kan bede om mere tid, om lov til en spærret eller ny app og om lov til at hente en app. I svarer under **Venter på dig**, og barnet får en besked, når I siger ja |
| 📍 **Præcis placering** | Se præcis, hvor telefonerne er, på et rigtigt kort med adresse og nøjagtighed (fx ± 12 m). Barnets telefon bruger GPS. *Find telefon* beder om en frisk placering med det samme, og *Rute* åbner rutevejledning i Google Maps. Kortet er gratis og kræver ingen API-nøgle |
| 🔔 **Beskeder med det samme** | Du får besked med det samme, også når appen er lukket: når barnet beder om mere tid eller om lov, når en grænse er nået, når der installeres en ny app, og hvis beskyttelsen bliver slået fra. Barnet får selv en påmindelse 5 minutter før tiden er brugt |
| 💬 **Svar fra beskeden** | Beder barnet om mere tid, svarer du direkte i beskeden med *+15 min*, *+30 min* eller *Nej*. Det samme gælder lov til en app (*Tillad*), app-butikken (*Åbn i 30 min*) og nye apps (*Spær*/*Tillad*). Knapperne virker kun, når din telefon er låst op |
| 🎨 **Design** | Mørkt og roligt, inspireret af VPN-appen Nover: forsiden viser med store bogstaver, om børnenes telefoner er **Beskyttet**, og har en stor rund knap, der sætter alle børn på pause, med en nedtælling. Tal med lige brede tegn, animationer og startskærm. Virker også på tablets |
| 🔑 **Login** | Forældre logger ind med Google, med e-mail og adgangskode eller med telefonnummer og en kode på SMS |
| 👨‍👩‍👧 **To forældre** | Inviter den anden forælder med deres e-mail eller telefonnummer. I ser og styrer det samme |

Når en app ikke er tilladt, ser barnet en venlig spærreskærm med appens logo, grunden ("Det er sengetid", "Tiden er brugt", "Brawl Stars er ny" …) og en knap til at bede om mere tid eller om lov. Telefon, SMS, tastatur og Indstillinger virker altid, så barnet kan altid ringe hjem.

Nye børn får "Nye apps skal godkendes" og "App-butikker kræver lov" slået til fra start. For børn, der er oprettet før version 1.3, slår I dem til under **Sikkerhed** på barnets side.

<p>
<img src="skaermbilleder/05-pause-og-advarsel.png" width="200" alt="Pause og advarsel">
<img src="skaermbilleder/06-app.png" width="200" alt="Grænse for en app">
<img src="skaermbilleder/07-qr-kode.png" width="200" alt="QR-kode til barnets telefon">
<img src="skaermbilleder/12-barn-tilladelser.png" width="200" alt="Tilladelser på barnets telefon">
<img src="skaermbilleder/11-barn-sengetid.png" width="200" alt="Sengetid på barnets telefon">
</p>

<p>
<img src="skaermbilleder/20-barn-ny-app.png" width="200" alt="En ny app venter på lov">
<img src="skaermbilleder/21-barn-app-butik.png" width="200" alt="App-butikken kræver lov">
<img src="skaermbilleder/22-barn-kategori.png" width="200" alt="Sociale medier er spærret">
<img src="skaermbilleder/24-skoletid.png" width="200" alt="Skoletid">
<img src="skaermbilleder/25-kategorier.png" width="200" alt="Spærrede kategorier">
</p>

<p>
<img src="skaermbilleder/27-boern-beskeder-forsinkes.png" width="200" alt="Advarsel om, at beskeder kan blive forsinket">
<img src="skaermbilleder/08-indstillinger.png" width="200" alt="Indstillinger med beskeder">
</p>

<p>
<img src="skaermbilleder/14-login.png" width="200" alt="Login for forældre">
<img src="skaermbilleder/15-login-email.png" width="200" alt="Login med e-mail">
<img src="skaermbilleder/17-login-sms-kode.png" width="200" alt="Kode på SMS">
<img src="skaermbilleder/18-familie-bekraeft-email.png" width="200" alt="Bekræft din e-mail">
</p>

## Sådan virker det uden server

```
 Forælderens telefon  ──┐                       ┌──  Barnets telefon
  (logget ind med       │   jeres eget          │    (forbundet med QR-kode,
   Google, e-mail       ├── Firebase-projekt ───┤     sender status hvert kvarter
   eller telefon)       │   (Authentication     │     og spærrer apps selv)
 Den anden forælder   ──┘    og Firestore)      │
```

- **Reglerne** (grænser, sengetid, spærrede apps) skrives af forælderen og hentes af barnets telefon med det samme. Barnets telefon gemmer dem også lokalt, så de virker uden internet.
- **Barnets telefon** måler selv skærmtiden og spærrer selv. Hvert kvarter sender den status: skærmtid pr. app, skærmtiden de seneste 7 dage, installerede apps, batteri og placering. Placeringen måles med GPS, wi-fi og mobilmaster; GPS'en er højst tændt et halvt minut ad gangen. Nye apps' logoer sendes én gang (små billeder på højst 32 KB), og forælderens telefon gemmer dem.
- **Forælderens telefon** holder forbindelsen til Firestore åben og får nye hændelser fra børnene med det samme, også når appen er lukket. Det er en forgrundstjeneste med en lille, stille notifikation ("Klar til beskeder fra børnene"), ligesom fx ntfy gør. Push-beskeder fra Firebase (FCM) ville kræve en server (Cloud Functions og Blaze-planen); det gør det her ikke. Slås det fra under **Indstillinger → Beskeder**, kigger telefonen efter beskeder hvert kvarter som før.
- **Kortet** er OpenStreetMap, tegnet med [MapLibre](https://maplibre.org) og hentet fra [OpenFreeMap](https://openfreemap.org), som er gratis og uden API-nøgle, konto eller grænser. Adressen under kortet finder forælderens telefon selv. Kan kortet ikke hentes, fx uden internet, vises et prikkort over Danmark i stedet.
- **Sikkerhedsreglerne** i Firestore ([firebase/firestore.rules](firebase/firestore.rules)) sørger for, at kun familiens forældre kan læse noget, og at barnets telefon ikke kan ændre reglerne.

Firebases gratis plan (Spark) er rigeligt til Google og e-mail. Et barn giver cirka 100–200 skrivninger om dagen; grænsen er 20.000. **Login med telefonnummer kræver Blaze-planen** (betaling efter forbrug), fordi Google tager betaling for SMS'erne. Vil I ikke det, så brug bare Google eller e-mail.

### Opdatering fra version 1.5

Version 1.6 har ingen nye sikkerhedsregler. Opdatér appen på **barnets telefon**, så den bruger GPS og sender den præcise placering. Har barnets telefon Android 12 eller nyere, så tjek under Tilladelser i Skærmro, at placering står til **Præcis**. Forælderens telefon viser nu et rigtigt kort i stedet for prikkortet.

### Opdatering fra version 1.4

Version 1.5 har ingen nye sikkerhedsregler, men et nyt design inspireret af Nover. Appen er nu altid mørk, og valget "Farver fra baggrundsbilledet" er fjernet. Forsiden viser, om alle telefoner er beskyttet, og knappen **Pause alle** sætter alle forbundne telefoner på pause på én gang. Opdatér appen på begge telefoner, når det passer jer; den gamle og den nye version virker sammen.

### Opdatering fra version 1.3

Version 1.4 har ingen nye sikkerhedsregler, men et nyt logo. Opdatér appen på begge telefoner: forælderens telefon får beskederne med det samme, og barnets telefon sender besked om nye apps og slået-fra-beskyttelse med det samme i stedet for ved næste kvarter. Første gang beder appen om lov til at vise notifikationer, og forsiden foreslår at lade Skærmro køre i baggrunden, så telefonen ikke holder beskederne tilbage for at spare strøm.

### Opdatering fra version 1.2

Version 1.3 har nye sikkerhedsregler, så barnet kan bede om lov til en bestemt app, og så I kan svare ja eller nej. Kopiér reglerne ind igen (se nedenfor), eller udgiv dem med Firebase CLI: `cd firebase && npx firebase-tools deploy --only firestore:rules --project DIT-PROJEKT`. Med de gamle regler virker det meste: nye apps kan stadig godkendes, men svarene på barnets anmodninger bliver ikke husket, og appen viser et banner om de nye regler.

Opdatér Skærmro på barnets telefon også. Er app-butikkerne låst, skal I åbne dem i 30 minutter, før en ny version kan installeres.

### Opdatering fra version 1.1

Version 1.2 har nye sikkerhedsregler, så forældre også kan logge ind med e-mail og telefonnummer og inviteres med dem. Kopiér reglerne ind igen (se nedenfor), eller udgiv dem med Firebase CLI: `cd firebase && npx firebase-tools deploy --only firestore:rules --project DIT-PROJEKT`. Med de gamle regler virker Google-login som før.

### Opdatering fra version 1.0

Version 1.1 har nye sikkerhedsregler, så logoerne kan sendes. Kopiér reglerne ind igen: **Indstillinger → Kopiér sikkerhedsreglerne** i appen, og indsæt dem under **Firestore Database → Regler** i Firebase-konsollen → **Udgiv**. Indtil da viser appen forbogstaver i stedet for logoer og et banner om de nye regler. Alt andet virker som før.

## Kom i gang

### 1. Installér appen på alle telefonerne

Det er den samme app til forældre og børn. Hent `Skaermro.apk` over på telefonen, åbn filen, og tillad installation fra den app, du åbnede den med. Kræver Android 8.0 eller nyere med Google Play-tjenester.

> **"Appen er blokeret for at beskytte din enhed" (Google Play Protect):** Google blokerer apps uden for Play Butik, der kan bruge tilgængelighed, og det skal Skærmro bruge for at spærre apps. Slå scanningen fra et øjeblik: **Play Butik → dit profilbillede → Play Protect → tandhjulet → slå "Scan apps med Play Protect" fra**. Installér Skærmro, og slå scanningen til igen bagefter.

### 2. Opret jeres Firebase-projekt (én gang, på en computer)

1. Gå til **[console.firebase.google.com](https://console.firebase.google.com)**, og log ind med din Google-konto.
2. Tryk **Opret et projekt** (*Create a project*). Kald det fx `familien-jensen`. Google Analytics behøves ikke; slå det fra.
3. **Login:** Gå til **Build → Authentication → Kom i gang** (*Get started*). Under **Sign-in method** slår du de måder til, forældrene skal kunne logge ind på:
   - **Google** → slå til → vælg din e-mail som support-e-mail → **Gem**.
   - **E-mail/adgangskode** (*Email/Password*) → slå den øverste til → **Gem**.
   - **Telefon** (*Phone*) → slå til → **Gem**. Kræver Blaze-planen. Gå bagefter til **Authentication → Indstillinger → SMS-regionspolitik** (*SMS region policy*), og tillad kun **Danmark**, så ingen kan sende dyre SMS'er til andre lande på jeres regning.
   - **Anonymous** → slå til → **Gem**. Den skal altid være slået til: barnets telefon logger ind anonymt.
4. **Database:** Gå til **Build → Firestore Database → Opret database**. Vælg en placering i Europa, fx `eur3` eller `europe-west1`, og **produktionstilstand**.
5. **Sikkerhedsregler:** Gå til fanen **Regler** (*Rules*) i Firestore. Slet det, der står, og indsæt hele indholdet af [firebase/firestore.rules](firebase/firestore.rules). Tryk **Udgiv** (*Publish*). Appen har også en knap, der kopierer reglerne.
6. **Android-appen:** Tryk på tandhjulet → **Projektindstillinger** → nederst under **Dine apps** på Android-ikonet.
   - **Pakkenavn:** `dk.skaermro`
   - **SHA-1:** fingeraftrykket, som appen viser, når du vælger "Min telefon (forælder)". For APK'en fra denne side er det:
     `78:FB:9B:DB:BF:B1:A9:DB:31:85:DD:A2:6B:7B:A5:CB:CC:12:76:61`
   - Tryk **Registrer app**, og **hent google-services.json**. Resten af trinene i Firebase kan du springe over.
7. Send `google-services.json` over på din telefon, fx med en mail til dig selv eller via Google Drev.

> Slå Google til (trin 3), **før** du henter google-services.json. Ellers mangler filen det, Google-login skal bruge, og appen beder dig hente den igen.

> **Bygger du selv appen**, kan du lægge google-services.json i `app/` (se [Byg den selv](#byg-den-selv)). Så er projektet bygget ind i appen: forælderen skal ikke vælge filen, men bare logge ind, og trin 7 og "Vælg google-services.json" springes over.

### 3. Forælderens telefon

1. Åbn Skærmro, og vælg **Min telefon (forælder)**.
2. Tryk **Vælg google-services.json**, og vælg filen. (Er projektet bygget ind i appen, kommer du direkte til login.)
3. Log ind med **Google**, med **e-mail** eller med **telefonnummer**:
   - **E-mail:** Tryk **Ny konto**, skriv navn, e-mail og en adgangskode på mindst 6 tegn. Du får en mail fra Firebase; tryk på linket i den, og tryk **Jeg har bekræftet** i appen. Glemmer du adgangskoden, så tryk **Glemt adgangskode?**.
   - **Telefonnummer:** Skriv dit navn og nummer (danske numre uden +45), og tryk **Send kode**. Skriv koden fra SMS'en. Mange telefoner læser selv koden.
4. Skriv familiens navn, og tryk **Opret familie**.
5. Tryk **Tilføj barn**, skriv navnet, og vælg en figur. Nu vises en QR-kode.

### 4. Barnets telefon

1. Åbn Skærmro, og vælg **Mit barns telefon**.
2. Tryk **Scan QR-koden**, og ret kameraet mod QR-koden på forælderens telefon. Koden virker i 30 minutter og kun én gang.
3. Giv Skærmro tilladelserne. Appen viser dem én ad gangen:
   - **Brugsadgang**, så Skærmro kan måle skærmtiden.
   - **Tilgængelighed**, så Skærmro kan spærre apps. På Android 13 og nyere står der måske "Begrænset indstilling". Tryk så på **Tillad begrænsede indstillinger** i Skærmro (eller gå til Indstillinger → Apps → Skærmro → ⋮ → *Tillad begrænsede indstillinger*), og prøv igen.
   - **Beskyttelse mod afinstallation** (enhedsadministrator).
   - **Notifikationer**, **placering** ("Præcis" og "Tillad altid") og **kør i baggrunden** er valgfrie, men anbefales.

Når det er gjort, står barnets telefon på forælderens telefon. Den første status kommer inden for et minut.

### 5. Den anden forælder (valgfrit)

1. På din telefon: **Indstillinger** (tandhjulet) → **Inviter den anden forælder** → skriv den e-mail eller det telefonnummer, de vil logge ind med → **Inviter**.
2. På den anden forælders telefon: installér Skærmro → **Min telefon (forælder)**. Er projektet ikke bygget ind i appen: tryk **Scan QR-kode fra den anden forælder**, og scan koden fra **Indstillinger → Del opsætningen** på din telefon.
3. De logger ind med den samme e-mail eller det samme telefonnummer og trykker **Tag imod**. Logger de ind med e-mail og adgangskode, skal e-mailen være bekræftet først.

QR-koden indeholder kun oplysningerne om Firebase-projektet. Adgangen til børnene får man kun med en invitation.

## Hvad kan forældrene se?

Skærmro er åben om, hvad den gør. Barnets telefon viser hele tiden en notifikation om, at Skærmro er slået til, appen ligger synligt på startskærmen, og barnets forside forklarer, hvad forældrene kan se.

| Forældrene kan se | Forældrene kan **ikke** se |
| --- | --- |
| Skærmtid i alt og pr. app i dag og de seneste 7 dage | Beskeder, chats eller opkald |
| Hvilke apps der er installeret, med deres logoer | Hvad barnet skriver |
| Præcis, hvor telefonen er, med adresse (hvis placering er tilladt) | Billeder, videoer eller filer |
| Batteri og telefonmodel | Hjemmesider eller søgninger |
| Når barnet beder om mere tid eller om lov | Hvad der står på skærmen |

Tilgængelighedstjenesten læser kun navnet på den app, der bliver åbnet (`canRetrieveWindowContent="false"`). Snak med barnet om, hvorfor I bruger Skærmro, og hvad den gør.

## Begrænsninger

- **Beskeder med det samme** kræver, at forælderens telefon har internet, og at Skærmro må køre i baggrunden. Har telefonen ligget stille længe, kan Android stadig forsinke en besked lidt. Lukker telefonen Skærmro, starter appen igen inden for ca. et kvarter og henter det, den har misset. Den lille notifikation "Klar til beskeder fra børnene" kan skjules i telefonens indstillinger for notifikationer, uden at beskederne holder op.
- **Et barn, der kender Android godt, kan slå tilgængelighed fra** i Indstillinger. Så får forældrene en besked, og barnets kort får mærket "Beskyttelse slået fra". Skærmro spærrer ikke Indstillinger, for så kunne telefonen ende med at være låst. Det samme gælder fejlsikret tilstand (*safe mode*): her kører Skærmro ikke, og efter et par timer viser forælderens telefon, at barnets telefon ikke har meldt sig.
- **Afinstallation** kræver, at "Beskyttelse mod afinstallation" slås fra først. Det giver også en besked til forældrene.
- **Kategorier** findes ud fra det, appen selv oplyser til Android, og en liste over kendte apps (TikTok, Instagram, Snapchat, YouTube, Netflix, Roblox, Chrome …). En app, der hverken oplyser sin kategori eller står på listen, bliver ikke spærret af kategorien. Spær den under Apps i stedet.
- **Installation af APK-filer** spærres kun på Android 10 og nyere. På Android 8 og 9 viser installationsprogrammet også appernes tilladelser, så der spærres det ikke; nye apps skal stadig godkendes, før de kan åbnes.
- **Nye apps** er apps med et ikon på startskærmen, der er installeret, efter I slog godkendelse til. Det gælder også apps, der installeres fra en computer via Google Play.
- **Skærmtiden** kommer fra Androids egne brugsdata. Den kan afvige lidt fra Digital Wellbeing.
- **Placeringen** er der, hvor telefonen var sidst, den meldte sig: hvert kvarter, og når du trykker *Find telefon* eller åbner kortet. Det er ikke live-sporing. Indendørs er GPS'en mindre nøjagtig, og cirklen på kortet viser, hvor sikker placeringen er. Har barnets telefon kun lov til "Omtrentlig" placering, står der det på kortet.
- **Kun Android** med Google Play-tjenester (bruges til QR-scanneren, placering, Google-login og SMS-login).
- **Login med telefonnummer** kræver Blaze-planen i Firebase, og hver SMS koster lidt. Firebase kan også bede om en kort kontrol (reCAPTCHA), før koden sendes.
- Nogle telefoner (især Xiaomi, Huawei, OnePlus) lukker baggrundsapps hårdt. Giv Skærmro lov til at "køre i baggrunden" og evt. "autostart" i telefonens egne indstillinger.

## Sikkerhed

- Kun forældre, der er logget ind med Google, e-mail eller telefonnummer og står i familien, kan læse og ændre noget. En anonym konto kan aldrig blive forælder.
- Barnets telefon logger ind anonymt og kan kun læse sit eget barn og sende status, hændelser og app-logoer. Den kan ikke ændre reglerne, og den kan ikke læse logoerne eller andre børns data.
- En telefon bliver kun barnets med den hemmelige kode i QR-koden (24 tegn). Koden virker i 30 minutter og kun én gang. Laver forælderen en ny QR-kode, mister den gamle telefon forbindelsen.
- En invitation står på en e-mail eller et telefonnummer. Kun den, der er logget ind med netop den **bekræftede** e-mail eller det telefonnummer (bekræftet med SMS), kan tage imod, og de kan kun tilføje sig selv og fjerne deres egen invitation.
- Knapperne i beskederne på forælderens telefon (*+30 min*, *Tillad* …) virker kun, når telefonen er låst op, og på låseskærmen står der kun, at barnet beder om noget. Så kan barnet ikke selv sige ja på forælderens telefon.
- Barnets telefon kan bede om lov, men aldrig selv svare. Kun forældrene kan svare "ja" eller "nej" på en anmodning, og svaret kan ikke ændre resten af hændelsen.
- Kortet hentes fra OpenFreeMap, ligesom en hjemmeside henter billeder. De kan se, hvilket område forælderens telefon henter, og telefonens IP-adresse, men ikke hvis telefon der er på kortet. Placeringerne selv går kun gennem jeres Firebase-projekt.
- Firebases "API key" i google-services.json og i QR-koden er ikke en hemmelighed. Den fortæller bare, hvilket projekt appen skal tale med. Sikkerheden ligger i reglerne.

Reglerne er testet i Firebases emulator med 18 tests:

```sh
cd firebase
npm install
npm test      # kræver Java 21+ til emulatoren
```

## Byg den selv

Du skal bruge [Android Studio](https://developer.android.com/studio) eller JDK 17+ og Android SDK 37.

```sh
cd skaermro
./gradlew assembleRelease       # APK: app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest     # tests af spærring, skærmtid, beskeder, opsætning, QR-koder og login-adresser
./gradlew recordRoborazziDebug  # tegner skærmbillederne i skaermbilleder/ igen
```

Skærmbillederne bruger stedfortræder-logoer (ikoner på farvede cirkler). På en rigtig telefon vises appernes egne logoer. Kortet hentes fra internettet og tegnes af telefonens grafikkort, så skærmbillederne viser prikkortet, som appen også viser uden internet.

**Byg jeres Firebase-projekt ind i appen:** Læg `google-services.json` i `app/`. Så bruger Gradle Googles `google-services`-plugin, og appen starter direkte på login. Filen er i `.gitignore`, så den ikke kommer med i git. Med Firebase CLI kan du hente den sådan:

```sh
npx firebase-tools apps:list ANDROID --project DIT-PROJEKT          # find app-id'et (1:…:android:…)
npx firebase-tools apps:sdkconfig ANDROID APP-ID --project DIT-PROJEKT -o app/google-services.json
```

Uden filen bygges appen som før, og forælderen vælger filen eller scanner en QR-kode på telefonen.

**Om signeringsnøglen:** Google-login virker kun med den nøgle, hvis SHA-1 står i Firebase. Nøglen ligger i `app/noegle/` og er **ikke** i git, fordi den skal holdes hemmelig. Uden den signeres appen med Androids debug-nøgle; så viser appen et andet SHA-1, som du tilføjer i Firebase under Projektindstillinger → din Android-app → **Tilføj fingeraftryk**. Du kan godt have flere.

Sådan laver du din egen nøgle:

```sh
mkdir -p app/noegle
keytool -genkeypair -keystore app/noegle/skaermro.keystore -alias skaermro \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Skaermro"
cat > app/noegle/noegle.properties <<EOF
storeFile=skaermro.keystore
storePassword=DIN-ADGANGSKODE
keyAlias=skaermro
keyPassword=DIN-ADGANGSKODE
EOF
```

Brug altid den samme nøgle. Ellers kan en ny version ikke installeres oven i den gamle.

## Sådan er koden bygget op

Kotlin og Jetpack Compose (Material 3), Firebase Authentication og Firestore.

| Fil | Hvad den gør |
| --- | --- |
| `model/Model.kt` | Regler, status, børn, familie og hændelser |
| `logik/Afgoerelse.kt` | Bestemmer, om en app må åbnes lige nu (app-butik, pause, sengetid, skoletid, spærret, ny app, kategori, grænser, ekstra tid). Ren Kotlin, testet |
| `logik/Kategori.kt` | Kategorierne (spil, sociale medier, video, browsere, kamera) og listen over kendte apps |
| `logik/Anmodninger.kt` | Barnets anmodninger og forældrenes svar: "Venter på dig", giv lov, spær, åbn app-butikken |
| `logik/Forbrug.kt` | Regner skærmtid pr. app ud fra Androids brugshændelser |
| `logik/Valg.kt` | Forælderens valg for en app, pause til i morgen, "ikke hørt fra" |
| `logik/Status.kt` | Den store status øverst: "Beskyttet", "Delvist beskyttet" eller "Ikke beskyttet". Den telefon, der har det værst, bestemmer. Ren Kotlin, testet |
| `logik/Kortlogik.kt` | Udsnittet af kortet, cirklen for nøjagtigheden, "± 12 m" og adresser. Ren Kotlin, testet |
| `logik/Prikkort.kt` | Danmark som prikker, når kortet ikke kan hentes: håndtegnede kyster, nabolande og fjorde. Ren Kotlin, testet |
| `opsaetning/` | Læser google-services.json og QR-koder; husker opsætningen på telefonen. `Indbygget.kt` finder det projekt, der er bygget ind i appen |
| `sky/Sky.kt` | Alt, der læses og skrives i Firestore |
| `sky/GoogleLogin.kt` | Google-login med Credential Manager |
| `sky/Login.kt` | Login med e-mail og adgangskode og med telefonnummer og SMS-kode. Danske fejlbeskeder |
| `logik/Adresse.kt` | E-mails og telefonnumre til login og invitationer (+45 tilføjes til danske numre). Ren Kotlin, testet |
| `barn/VagtTjeneste.kt` | Tilgængelighedstjenesten, der spærrer apps og giver en påmindelse 5 minutter før tiden er brugt |
| `barn/StatusArbejder.kt` | Sender status og ugens skærmtid hvert kvarter, sender nye apps' logoer og melder nye apps og slået-fra-beskyttelse (med det samme, som hastejob) |
| `barn/SpaerreAktivitet.kt` | Spærreskærmen, hvor barnet kan bede om mere tid eller om lov |
| `barn/Kendskab.kt` | Hvilke apps der er app-butikker, hvilken kategori de har, og hvilke der er nye |
| `logik/Beskeder.kt` | Hvilke hændelser der vises som besked, hvilke knapper beskeden får, og hvad svarene ændrer. Ren Kotlin, testet |
| `foraelder/BeskedTjeneste.kt` | Forgrundstjenesten, der lytter efter børnenes hændelser, så beskeder kommer med det samme |
| `foraelder/Beskeder.kt` | Beskederne på forælderens telefon: kanal, knapper, låseskærm, og at intet vises to gange |
| `foraelder/SvarModtager.kt` | Knapperne i beskederne. Ændrer reglerne i en transaktion, så den anden forælders ændringer ikke går tabt |
| `foraelder/HaendelsesArbejder.kt` | Reserve: kigger efter beskeder hvert kvarter og starter tjenesten igen, hvis telefonen har lukket den |
| `foraelder/ForaelderVM.kt` | Forælderens data: login, familien, børnene og svarene |
| `ui/tema/Tema.kt` | Det mørke tema: farver, skrift og former |
| `ui/Helt.kt` | Ordmærket, statuspillen, den store status og den store runde knap |
| `ui/Kort.kt` | Det rigtige kort (MapLibre og OpenFreeMap) med barnets figur, en lysende prik og nøjagtighedscirklen, og adresser fra telefonen |
| `ui/KortSkaerm.kt` | Kortet over hele skærmen med adresse, *Opdatér* og *Rute* |
| `ui/PrikkortUi.kt` | Prikkortet med en lysende prik for hver telefon |
| `ui/AppLogo.kt` | Appernes logoer: fra telefonen selv, fra disken eller fra Firebase. Finder logoets farve til ringen |
| `ui/Diagram.kt` | Ugeoversigten med søjler, gennemsnit og grænse |
| `ui/LoginSkaerme.kt` | Login for forældre: Google, e-mail og telefonnummer |
| `ui/Sikkerhed.kt` | "Venter på dig", Sikkerhed-gruppen og arkene til skoletid og kategorier |
| `ui/BeskedUi.kt` | "Beskeder" i Indstillinger og advarslen på forsiden, når notifikationer er slået fra, eller telefonen kan forsinke beskeder |
| `ui/` | Skærmene: velkomst, opsætning, børn, barnet, QR-kode, indstillinger og barnets egne skærme |
| `../firebase/` | Sikkerhedsregler og tests af dem |
