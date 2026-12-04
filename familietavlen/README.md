# Familietavlen

En Android-app, der samler familiens opgaver, indkøbsliste og aftaler ét sted, ligesom tavlen på køleskabet. Børnene får point for deres opgaver og kan bruge dem på belønninger, som I selv bestemmer.

<p>
<img src="skaermbilleder/1-idag.png" width="200" alt="I dag">
<img src="skaermbilleder/2-opgaver.png" width="200" alt="Opgaver">
<img src="skaermbilleder/3-indkoeb.png" width="200" alt="Indkøbsliste">
<img src="skaermbilleder/4-kalender.png" width="200" alt="Kalender">
</p>

## Det kan appen

| Skærm | Hvad den gør |
| --- | --- |
| **I dag** | Dagens aftaler, hver persons opgaver med afkrydsning, hvad der mangler fra butikken, og ugens point |
| **Opgaver** | Faste opgaver (fx "red seng" hver dag eller "tøm opvasker" tir/tor/lør) og engangsopgaver med frist. En opgave kan være til én person, flere personer eller "hvem som helst" |
| **Indkøb** | Fælles indkøbsliste med forslag til det, I tit køber. Listen kan sendes som besked |
| **Kalender** | Aftaler de næste to måneder, også dem, der gentages hver uge (fodbold, svømning …) |
| **Familien** | Familiemedlemmer med figur og farve, point, pointhistorik og belønninger, børnene kan bruge point på |

Alt bliver gemt på telefonen. Appen har ingen konto, ingen reklamer og sender intet over nettet. Den er tænkt til én fælles telefon eller tablet, fx i køkkenet.

Første gang kan du trykke **"Se det med en eksempelfamilie"** for at prøve appen. Under **Familien** kan du bagefter slette det hele og starte forfra.

## Installér appen på din telefon

1. Hent `Familietavlen.apk` over på telefonen.
2. Åbn filen. Android spørger, om du vil tillade installation fra den app, du åbnede filen med (fx Filer eller Chrome). Sig ja.
3. Tryk **Installér**.

Kræver Android 8.0 eller nyere.

## Byg den selv

Du skal bruge [Android Studio](https://developer.android.com/studio) (eller JDK 17+ og Android SDK 37).

```sh
cd familietavlen
./gradlew assembleRelease     # APK: app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest   # test af reglerne for opgaver, point, indkøb og kalender
./gradlew recordRoborazziDebug  # tegner skærmbillederne i skaermbilleder/ igen
```

Eller åbn mappen `familietavlen` i Android Studio og tryk på ▶.

**Om signeringsnøglen:** `app/noegle/familietavlen.keystore` ligger med vilje i repoet, så alle builds er signeret med samme nøgle. Så kan en ny version altid installeres oven i den gamle uden at miste data. Nøglen er offentlig og egner sig kun til at installere appen selv. Skal appen i Google Play, så lav din egen nøgle og hold den hemmelig.

## Sådan er koden bygget op

Kotlin og Jetpack Compose (Material 3). Data gemmes som én JSON-fil med kotlinx.serialization.

| Fil | Hvad den gør |
| --- | --- |
| `model/Model.kt` | Familiemedlemmer, opgaver, varer, aftaler, belønninger |
| `logik/Familielogik.kt` | Alle regler: hvornår en opgave skal laves, point, forslag til indkøb, gentagne aftaler. Ren Kotlin uden Android, så den kan testes direkte |
| `data/Lager.kt` | Gemmer og henter JSON-filen sikkert (skriver til en midlertidig fil først) |
| `data/Eksempler.kt` | Eksempelfamilien |
| `FamilieViewModel.kt` | Holder data, mens appen kører, og gemmer hver ændring |
| `ui/` | Én fil pr. skærm, plus fælles byggeklodser i `Faelles.kt` og farver i `tema/Tema.kt` |
