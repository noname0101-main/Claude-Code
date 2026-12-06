# Max Volume

En AI-kommentator, der går fuldstændig amok over dit klip. Han kommenterer alt, som om det var sidste sekund af en VM-finale, uanset om det er et mål, et clutch i et spil eller en kat, der vælter et glas.

## Sådan virker det

1. Du vælger et klip på op til 60 sekunder.
2. Siden tager op til 12 billeder fra klippet og sender dem til Claude sammen med en beskrivelse af Max' personlighed.
3. Claude skriver et manuskript med tidspunkter, en titel, en hype-score og en tekst til opslaget.
4. Når klippet afspilles, læser Max hver linje højt på det rigtige tidspunkt, og underteksterne popper op i TikTok-stil.
5. Til sidst vises et slutkort med hype-scoren, som er lavet til at blive delt.

Du kan rette Max' linjer i manuskriptet, før du afspiller. Med **Gem video** får du en MP4- eller WebM-fil med undertekster, LIVE-logo og slutkort.

Siden bruger tre af Claudes funktioner til artefakter: `sample` til at se billederne og skrive manuskriptet, `tts` til stemmen og `downloads` til at gemme videoen. Derfor virker den fulde version kun, når siden er åbnet i Claude. Demo-klippet med straffesparket er tegnet direkte i koden.

## Det kan den ikke endnu

- Stemmen kommer ikke med i den gemte video, fordi stemmen afspilles af Claude-appen og ikke af siden. Indtil videre kan man skærmoptage, mens Max kommenterer.

## Næste skridt

- En server, der laver stemmen som lydfil, så den kan bages ind i videoen
- Max som livestreamer, der reagerer på klip, som folk sender ind
- Flere personligheder og sprog
