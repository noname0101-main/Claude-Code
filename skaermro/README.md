# Skærmro

Forældrekontrol til Android uden server. Fra din egen telefon kan du se børnenes skærmtid, sætte grænser, give sengetid og pause, spærre apps og se, hvor telefonen er. Du logger ind med Google, og den anden forælder kan også være med.

Der er ingen server, intet abonnement og ingen reklamer. Telefonerne taler sammen gennem jeres **eget, gratis Firebase-projekt** hos Google. Det opretter I én gang, og det tager cirka 10 minutter (se [Kom i gang](#kom-i-gang)).

<p>
<img src="skaermbilleder/03-boern.png" width="200" alt="Børnene">
<img src="skaermbilleder/04-barnet.png" width="200" alt="Et barn">
<img src="skaermbilleder/10-barn-spaerret.png" width="200" alt="Spærret app på barnets telefon">
<img src="skaermbilleder/13-barn-forside.png" width="200" alt="Barnets forside">
</p>

## Det kan Skærmro

| | Hvad du kan på din telefon |
| --- | --- |
| ⏱️ **Skærmtid** | Se skærmtiden i dag i alt og pr. app. Sæt en daglig grænse og grænser for enkelte apps. Giv ekstra tid i dag med ét tryk (+15 min, +30 min, +1 t) |
| 📊 **Ugeoversigt** | Søjler for de seneste 7 dage med gennemsnit pr. dag. Dage over grænsen er markeret, og grænsen er en stiplet linje |
| 🖼️ **Rigtige app-logoer** | Barnets telefon sender appernes logoer til familien, så du ser YouTube, Roblox osv. med deres egne logoer. Ringens farver følger logoerne |
| 🌙 **Sengetid og pause** | Sengetid, fx 20.30–07.00. Pause med det samme i 30 min, 1 time, 2 timer eller til næste morgen |
| ⛔ **Spær apps** | Spær en app helt. Gør en app "altid tilladt", fx en skole-app, så den også virker ved sengetid |
| 📍 **Placering** | Se, hvor telefonen sidst var, og bed om en frisk placering. Åbner i Google Maps |
| 🔔 **Beskeder** | Du får besked, når barnet beder om mere tid, når en grænse er nået, når der installeres en ny app, og hvis beskyttelsen bliver slået fra. Barnet får selv en påmindelse 5 minutter før tiden er brugt |
| 🎨 **Design** | Material You: farverne kan følge telefonens baggrundsbillede (Android 12+). Lyst og mørkt tema, animationer og startskærm |
| 👨‍👩‍👧 **To forældre** | Inviter den anden forælder med deres Gmail-adresse. I ser og styrer det samme |

Når en app ikke er tilladt, ser barnet en venlig spærreskærm med appens logo, grunden ("Det er sengetid", "Tiden er brugt" …) og en knap til at bede om mere tid. Telefon, SMS, tastatur og Indstillinger virker altid, så barnet kan altid ringe hjem.

<p>
<img src="skaermbilleder/05-pause-og-advarsel.png" width="200" alt="Pause og advarsel">
<img src="skaermbilleder/06-app.png" width="200" alt="Grænse for en app">
<img src="skaermbilleder/07-qr-kode.png" width="200" alt="QR-kode til barnets telefon">
<img src="skaermbilleder/12-barn-tilladelser.png" width="200" alt="Tilladelser på barnets telefon">
<img src="skaermbilleder/11-barn-sengetid.png" width="200" alt="Sengetid på barnets telefon">
</p>

## Sådan virker det uden server

```
 Forælderens telefon  ──┐                       ┌──  Barnets telefon
  (logget ind med       │   jeres eget          │    (forbundet med QR-kode,
   Google)              ├── Firebase-projekt ───┤     sender status hvert kvarter
 Den anden forælder   ──┘   (Firestore)         │     og spærrer apps selv)
```

- **Reglerne** (grænser, sengetid, spærrede apps) skrives af forælderen og hentes af barnets telefon med det samme. Barnets telefon gemmer dem også lokalt, så de virker uden internet.
- **Barnets telefon** måler selv skærmtiden og spærrer selv. Hvert kvarter sender den status: skærmtid pr. app, skærmtiden de seneste 7 dage, installerede apps, batteri og placering. Nye apps' logoer sendes én gang (små billeder på højst 32 KB), og forælderens telefon gemmer dem.
- **Sikkerhedsreglerne** i Firestore ([firebase/firestore.rules](firebase/firestore.rules)) sørger for, at kun familiens forældre kan læse noget, og at barnets telefon ikke kan ændre reglerne.

Firebases gratis plan (Spark) er rigeligt. Et barn giver cirka 100–200 skrivninger om dagen; grænsen er 20.000.

### Opdatering fra version 1.0

Version 1.1 har nye sikkerhedsregler, så logoerne kan sendes. Kopiér reglerne ind igen: **Indstillinger → Kopiér sikkerhedsreglerne** i appen, og indsæt dem under **Firestore Database → Regler** i Firebase-konsollen → **Udgiv**. Indtil da viser appen forbogstaver i stedet for logoer og et banner om de nye regler. Alt andet virker som før.

## Kom i gang

### 1. Installér appen på alle telefonerne

Det er den samme app til forældre og børn. Hent `Skaermro.apk` over på telefonen, åbn filen, og tillad installation fra den app, du åbnede den med. Kræver Android 8.0 eller nyere med Google Play-tjenester.

> **"Appen er blokeret for at beskytte din enhed" (Google Play Protect):** Google blokerer apps uden for Play Butik, der kan bruge tilgængelighed, og det skal Skærmro bruge for at spærre apps. Slå scanningen fra et øjeblik: **Play Butik → dit profilbillede → Play Protect → tandhjulet → slå "Scan apps med Play Protect" fra**. Installér Skærmro, og slå scanningen til igen bagefter.

### 2. Opret jeres Firebase-projekt (én gang, på en computer)

1. Gå til **[console.firebase.google.com](https://console.firebase.google.com)**, og log ind med din Google-konto.
2. Tryk **Opret et projekt** (*Create a project*). Kald det fx `familien-jensen`. Google Analytics behøves ikke; slå det fra.
3. **Login:** Gå til **Build → Authentication → Kom i gang** (*Get started*). Under **Sign-in method**:
   - Vælg **Google** → slå til → vælg din e-mail som support-e-mail → **Gem**.
   - Vælg **Tilføj ny udbyder** → **Anonymous** → slå til → **Gem**. (Barnets telefon logger ind anonymt.)
4. **Database:** Gå til **Build → Firestore Database → Opret database**. Vælg en placering i Europa, fx `eur3` eller `europe-west1`, og **produktionstilstand**.
5. **Sikkerhedsregler:** Gå til fanen **Regler** (*Rules*) i Firestore. Slet det, der står, og indsæt hele indholdet af [firebase/firestore.rules](firebase/firestore.rules). Tryk **Udgiv** (*Publish*). Appen har også en knap, der kopierer reglerne.
6. **Android-appen:** Tryk på tandhjulet → **Projektindstillinger** → nederst under **Dine apps** på Android-ikonet.
   - **Pakkenavn:** `dk.skaermro`
   - **SHA-1:** fingeraftrykket, som appen viser, når du vælger "Min telefon (forælder)". For APK'en fra denne side er det:
     `78:FB:9B:DB:BF:B1:A9:DB:31:85:DD:A2:6B:7B:A5:CB:CC:12:76:61`
   - Tryk **Registrer app**, og **hent google-services.json**. Resten af trinene i Firebase kan du springe over.
7. Send `google-services.json` over på din telefon, fx med en mail til dig selv eller via Google Drev.

> Slå Google til (trin 3), **før** du henter google-services.json. Ellers mangler filen det, Google-login skal bruge, og appen beder dig hente den igen.

### 3. Forælderens telefon

1. Åbn Skærmro, og vælg **Min telefon (forælder)**.
2. Tryk **Vælg google-services.json**, og vælg filen.
3. Tryk **Log ind med Google**.
4. Skriv familiens navn, og tryk **Opret familie**.
5. Tryk **Tilføj barn**, skriv navnet, og vælg en figur. Nu vises en QR-kode.

### 4. Barnets telefon

1. Åbn Skærmro, og vælg **Mit barns telefon**.
2. Tryk **Scan QR-koden**, og ret kameraet mod QR-koden på forælderens telefon. Koden virker i 30 minutter og kun én gang.
3. Giv Skærmro tilladelserne. Appen viser dem én ad gangen:
   - **Brugsadgang**, så Skærmro kan måle skærmtiden.
   - **Tilgængelighed**, så Skærmro kan spærre apps. På Android 13 og nyere står der måske "Begrænset indstilling". Tryk så på **Tillad begrænsede indstillinger** i Skærmro (eller gå til Indstillinger → Apps → Skærmro → ⋮ → *Tillad begrænsede indstillinger*), og prøv igen.
   - **Beskyttelse mod afinstallation** (enhedsadministrator).
   - **Notifikationer**, **placering** ("Tillad altid") og **kør i baggrunden** er valgfrie, men anbefales.

Når det er gjort, står barnets telefon på forælderens telefon. Den første status kommer inden for et minut.

### 5. Den anden forælder (valgfrit)

1. På din telefon: **Indstillinger** (tandhjulet) → skriv den anden forælders Gmail-adresse → **Inviter**.
2. På den anden forælders telefon: installér Skærmro → **Min telefon (forælder)** → **Scan QR-kode fra den anden forælder**.
3. På din telefon: **Indstillinger → Vis QR-kode**, og lad dem scanne den.
4. De logger ind med Google og trykker **Tag imod**.

QR-koden indeholder kun oplysningerne om Firebase-projektet. Adgangen til børnene får man kun med en invitation.

## Hvad kan forældrene se?

Skærmro er åben om, hvad den gør. Barnets telefon viser hele tiden en notifikation om, at Skærmro er slået til, appen ligger synligt på startskærmen, og barnets forside forklarer, hvad forældrene kan se.

| Forældrene kan se | Forældrene kan **ikke** se |
| --- | --- |
| Skærmtid i alt og pr. app i dag og de seneste 7 dage | Beskeder, chats eller opkald |
| Hvilke apps der er installeret, med deres logoer | Hvad barnet skriver |
| Hvor telefonen er (hvis placering er tilladt) | Billeder, videoer eller filer |
| Batteri og telefonmodel | Hjemmesider eller søgninger |
| Når barnet beder om mere tid | Hvad der står på skærmen |

Tilgængelighedstjenesten læser kun navnet på den app, der bliver åbnet (`canRetrieveWindowContent="false"`). Snak med barnet om, hvorfor I bruger Skærmro, og hvad den gør.

## Begrænsninger

- **Beskeder til forældrene kommer inden for ca. et kvarter**, ikke med det samme. Push-beskeder kræver en server. Når du har appen åben, opdateres alt med det samme.
- **Et barn, der kender Android godt, kan slå tilgængelighed fra** i Indstillinger. Så får forældrene en besked, og barnets kort får mærket "Beskyttelse slået fra". Skærmro spærrer ikke Indstillinger, for så kunne telefonen ende med at være låst. Det samme gælder fejlsikret tilstand (*safe mode*): her kører Skærmro ikke, og efter et par timer viser forælderens telefon, at barnets telefon ikke har meldt sig.
- **Afinstallation** kræver, at "Beskyttelse mod afinstallation" slås fra først. Det giver også en besked til forældrene.
- **Skærmtiden** kommer fra Androids egne brugsdata. Den kan afvige lidt fra Digital Wellbeing.
- **Kun Android** med Google Play-tjenester (bruges til QR-scanneren, placering og Google-login).
- Nogle telefoner (især Xiaomi, Huawei, OnePlus) lukker baggrundsapps hårdt. Giv Skærmro lov til at "køre i baggrunden" og evt. "autostart" i telefonens egne indstillinger.

## Sikkerhed

- Kun forældre, der er logget ind med Google og står i familien, kan læse og ændre noget.
- Barnets telefon logger ind anonymt og kan kun læse sit eget barn og sende status, hændelser og app-logoer. Den kan ikke ændre reglerne, og den kan ikke læse logoerne eller andre børns data.
- En telefon bliver kun barnets med den hemmelige kode i QR-koden (24 tegn). Koden virker i 30 minutter og kun én gang. Laver forælderen en ny QR-kode, mister den gamle telefon forbindelsen.
- En invitation kræver en bekræftet Google-e-mail, og en inviteret forælder kan kun tilføje sig selv.
- Firebases "API key" i google-services.json og i QR-koden er ikke en hemmelighed. Den fortæller bare, hvilket projekt appen skal tale med. Sikkerheden ligger i reglerne.

Reglerne er testet i Firebases emulator med 12 tests:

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
./gradlew testDebugUnitTest     # tests af spærring, skærmtid, opsætning og QR-koder
./gradlew recordRoborazziDebug  # tegner skærmbillederne i skaermbilleder/ igen
```

Skærmbillederne bruger stedfortræder-logoer (ikoner på farvede cirkler). På en rigtig telefon vises appernes egne logoer.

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
| `logik/Afgoerelse.kt` | Bestemmer, om en app må åbnes lige nu (pause, sengetid, spærret, grænser, ekstra tid). Ren Kotlin, testet |
| `logik/Forbrug.kt` | Regner skærmtid pr. app ud fra Androids brugshændelser |
| `logik/Valg.kt` | Forælderens valg for en app, pause til i morgen, "ikke hørt fra" |
| `opsaetning/` | Læser google-services.json og QR-koder; husker opsætningen på telefonen |
| `sky/Sky.kt` | Alt, der læses og skrives i Firestore |
| `sky/GoogleLogin.kt` | Google-login med Credential Manager |
| `barn/VagtTjeneste.kt` | Tilgængelighedstjenesten, der spærrer apps og giver en påmindelse 5 minutter før tiden er brugt |
| `barn/StatusArbejder.kt` | Sender status og ugens skærmtid hvert kvarter, sender nye apps' logoer og melder nye apps og slået-fra-beskyttelse |
| `barn/SpaerreAktivitet.kt` | Spærreskærmen |
| `foraelder/` | Forælderens data og notifikationer om nye hændelser |
| `ui/AppLogo.kt` | Appernes logoer: fra telefonen selv, fra disken eller fra Firebase. Finder logoets farve til ringen |
| `ui/Diagram.kt` | Ugeoversigten med søjler, gennemsnit og grænse |
| `ui/` | Skærmene: velkomst, opsætning, børn, barnet, QR-kode, indstillinger og barnets egne skærme |
| `../firebase/` | Sikkerhedsregler og tests af dem |
