/*
 * Idéklods – værkstedet: værktøjerne, deres felter og de beskeder, AI'en får.
 *
 * Filen bruges både i browseren (window.Vaerksted) og i testene (require).
 */
(function (rod, fabrik) {
  'use strict';
  const api = fabrik();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else rod.Vaerksted = api;
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const AI_VAELGER = 'Lad AI\'en vælge';

  const GENRER = [
    'Obby (forhindringsbane)', 'Tycoon', 'Simulator', 'Tower Defense', 'Rollespil (roleplay)', 'Skræk',
    'Eventyr / RPG', 'Kamp / PvP', 'Racerløb', 'Overlevelse', 'Puzzle / escape room', 'Minispil-samling',
    'Kæledyr og samlerspil', 'Sport', 'Byg og design',
  ];

  const TEMAER = [
    'rumvæsner', 'slik og kager', 'middelalder', 'dinosaurer', 'en by under havet', 'zombier på en skole',
    'magiske kæledyr', 'pirater', 'en vulkanø', 'en robotfabrik', 'en verden af is', 'et spøgelseshotel',
    'superhelte', 'junglen', 'fremtidens by', 'drager', 'et pizzeria', 'ninjaer', 'en tegnefilmsverden',
    'vikinger', 'et kæmpe køleskab', 'en tryllelærlingeskole', 'et legetøjsværelse', 'vejret',
    'en hemmelig agentbase', 'en kæmpe bager', 'skyer og luftskibe', 'en forladt forlystelsespark',
  ];

  const STOERRELSER = ['Lille (5-10 minutter)', 'Mellem (15-30 minutter)', 'Stor (en åben verden)'];

  /**
   * Værktøjerne. Hvert værktøj har felter til formularen, en funktion, der
   * bygger beskeden til AI'en, og forslag til at bygge videre på svaret.
   *
   * Felttyper: 'valg' (rulleliste), 'tekst' (én linje), 'langtekst' og 'kode'.
   * Ikonet er navnet på et stregikon i app.js.
   */
  const VAERKTOEJER = [
    {
      id: 'ide',
      navn: 'Spilidé',
      ikon: 'paere',
      kort: 'Få en idé til et nyt spil, med gameplay, funktioner og en plan.',
      knap: 'Find på en idé',
      felter: [
        { id: 'genre', label: 'Genre', type: 'valg', valg: [AI_VAELGER, ...GENRER] },
        { id: 'tema', label: 'Tema', type: 'tekst', pladsholder: 'fx rumvæsner eller slik' },
        { id: 'spillere', label: 'Spillere', type: 'valg', valg: [AI_VAELGER, 'Alene', 'Sammen med venner (2-4)', 'Mange på én server', 'Hold mod hold'] },
        { id: 'alder', label: 'Hvem skal spille det?', type: 'valg', valg: ['Alle aldre', '8-12 år', '13-17 år'] },
        { id: 'antal', label: 'Hvor mange idéer?', type: 'valg', valg: ['1 idé i detaljer', '3 korte idéer at vælge mellem'] },
        { id: 'ekstra', label: 'Andet, AI\'en skal vide', type: 'langtekst', pladsholder: 'fx "Det skal være nemt at bygge" eller "Jeg elsker biler"' },
      ],
      tilfaeldig: (vaelg) => ({
        genre: vaelg(GENRER),
        tema: `${vaelg(TEMAER)} og ${vaelg(TEMAER)}`,
        spillere: AI_VAELGER,
        antal: '1 idé i detaljer',
      }),
      prompt(v) {
        const tre = v.antal === '3 korte idéer at vælge mellem';
        const linjer = [tre ? 'Find på tre forskellige idéer til et Roblox-spil.' : 'Find på én idé til et Roblox-spil.', ''];
        linjer.push(...punkter([
          ['Genre', v.genre], ['Tema', v.tema], ['Spillere', v.spillere], ['Målgruppe', v.alder], ['Andet', v.ekstra],
        ]));
        linjer.push('');
        if (tre) {
          linjer.push(
            'Lav tre idéer, der er tydeligt forskellige fra hinanden. For hver idé:',
            '## 1. Navn (osv.)',
            '- En pitch på én sætning',
            '- Gameplay-loopet i tre punkter: hvad laver man igen og igen?',
            '- Det særlige twist, der gør spillet anderledes',
            '- Hvor svært det er at bygge: Let, Mellem eller Svær, og hvorfor',
            '',
            'Slut med en kort sektion "## Mit valg", hvor du siger, hvilken idé du selv ville bygge, og hvorfor.',
          );
        } else {
          linjer.push(
            'Brug denne opbygning:',
            '## (spillets navn)',
            'En pitch på én-to sætninger, der får folk til at ville spille det.',
            '## Hvorfor det er sjovt',
            '## Sådan spiller man (hvad man laver minut for minut: gameplay-loopet)',
            '## Funktioner (5-8 punkter)',
            '## Progression (hvad man låser op, og hvad der får folk til at komme tilbage)',
            '## Spil med andre',
            '## Gamepasses og butik (fair, ikke pay-to-win)',
            '## De første 5 skridt i Roblox Studio',
            '## Det svære (hvad bliver sværest at bygge, og hvordan gør man det nemmere?)',
          );
        }
        return linjer.join('\n');
      },
      opsummering: (v) => [v.genre, v.tema, v.antal === '3 korte idéer at vælge mellem' ? '3 idéer' : null],
      videre: ['Gør den mere vild', 'Skriv scriptet til hovedmekanikken', 'Find på 10 navne', 'Lav en byggeplan for den første uge'],
    },
    {
      id: 'script',
      navn: 'Luau-script',
      ikon: 'kode',
      kort: 'Få kode til dit spil og en forklaring på, hvor den skal ligge i Studio.',
      knap: 'Skriv koden',
      felter: [
        { id: 'hvad', label: 'Hvad skal scriptet gøre?', type: 'langtekst', skal: true, pladsholder: 'fx "En dør, der kun åbner for spillere med 100 coins"' },
        { id: 'type', label: 'Hvor skal det køre?', type: 'valg', valg: [AI_VAELGER, 'På serveren (Script)', 'Hos spilleren (LocalScript)', 'ModuleScript', 'Både server og klient'] },
        { id: 'niveau', label: 'Hvor meget kan du?', type: 'valg', valg: ['Begynder: forklar det hele', 'Øvet: kort forklaring', 'Erfaren: bare koden'] },
        { id: 'ekstra', label: 'Andet, AI\'en skal vide', type: 'langtekst', pladsholder: 'fx navne på ting i dit spil eller kode, du allerede har' },
      ],
      eksempler: [
        { hvad: 'Coins, der ligger rundt omkring på banen. Når man rører en, får man 1 coin på leaderboardet, og den kommer igen efter 10 sekunder.' },
        { hvad: 'Et checkpoint-system til en obby, der husker, hvor langt man er nået, også når man kommer tilbage en anden dag.' },
        { hvad: 'En dør, der kun åbner for spillere, der har købt en VIP-gamepass.' },
        { hvad: 'En butik-GUI, hvor man kan købe ekstra fart for coins.' },
        { hvad: 'Et sværd, der giver skade med en cooldown på 1 sekund.' },
        { hvad: 'En dag/nat-cyklus, hvor gadelygterne tænder om natten.' },
      ],
      prompt(v) {
        const niveau = {
          'Begynder: forklar det hele': 'Jeg er begynder. Forklar hvert trin grundigt, og forklar ord som RemoteEvent og ModuleScript, første gang de bruges.',
          'Øvet: kort forklaring': 'Jeg kender det grundlæggende. Hold forklaringerne korte.',
          'Erfaren: bare koden': 'Jeg er erfaren. Giv mig mest kode og meget korte forklaringer.',
        }[v.niveau] || '';
        return [
          'Skriv Luau-kode til Roblox, der gør dette:',
          '',
          v.hvad,
          '',
          ...punkter([['Hvor det skal køre', v.type], ['Andet', v.ekstra]]),
          niveau,
          '',
          'Brug denne opbygning:',
          '## Sådan virker det (2-4 sætninger)',
          '## Det skal du oprette i Studio (trin for trin; spring over, hvis der ikke skal oprettes noget)',
          '## Koden (én kodeblok pr. script, med type, navn og placering lige over blokken)',
          '## Sådan tester du det',
          '## Gør det endnu bedre (2-3 idéer)',
        ].filter((l, i, a) => l !== '' || a[i - 1] !== '').join('\n');
      },
      opsummering: (v) => [forkort(v.hvad, 60)],
      videre: ['Forklar koden linje for linje', 'Gem det med DataStore', 'Tilføj lyd og effekter', 'Gør det sikkert mod snyd'],
    },
    {
      id: 'navn',
      navn: 'Navn og spilside',
      ikon: 'maerkat',
      kort: 'Navne, beskrivelse, ikon og thumbnails, så folk får lyst til at trykke Play.',
      knap: 'Find på navne',
      felter: [
        { id: 'om', label: 'Hvad handler dit spil om?', type: 'langtekst', skal: true, pladsholder: 'fx "Et tycoon, hvor man bygger en slikfabrik på månen"' },
        { id: 'stemning', label: 'Stemning', type: 'valg', valg: [AI_VAELGER, 'Sjov og fjollet', 'Uhyggelig', 'Episk', 'Hyggelig', 'Konkurrence'] },
        { id: 'sideSprog', label: 'Sprog på spilsiden', type: 'valg', valg: ['Engelsk (flest spillere)', 'Dansk', 'Både engelsk og dansk'] },
      ],
      eksempler: [
        { om: 'Et tycoon, hvor man bygger en slikfabrik på månen.' },
        { om: 'En obby inde i et kæmpe køleskab, hvor man hopper mellem mad.' },
        { om: 'Et skrækspil, hvor man skal slippe ud af en skole om natten.' },
        { om: 'En simulator, hvor man samler og opdrætter små drager.' },
      ],
      prompt: (v) => [
        'Hjælp mig med navn og spilside til dette Roblox-spil:',
        '',
        v.om,
        '',
        ...punkter([['Stemning', v.stemning], ['Sprog på spilsiden', v.sideSprog]]),
        '',
        'Brug denne opbygning:',
        '## Navne (10 forslag: korte, nemme at huske og at søge efter, højst ca. 25 tegn, hver med en kort grund; skriv (favorit) efter den, du bedst kan lide)',
        '## Beskrivelse til spilsiden (en kort på 1-2 linjer til toppen og en lang med emojis: hvad man kan, hvad der er nyt, og en opfordring til at like og favoritte. Skriv beskrivelserne på spilsidens sprog i en ```text-blok, så de er nemme at kopiere)',
        '## Ikon (3 idéer: motiv, farver og komposition)',
        '## Thumbnails (3 idéer til billederne på spilsiden)',
        '## Genre og søgeord',
      ].join('\n'),
      opsummering: (v) => [forkort(v.om, 60), v.sideSprog],
      videre: ['Flere navne', 'Gør beskrivelsen kortere', 'Mere sjov og flere emojis', 'Idéer til en trailer'],
    },
    {
      id: 'bane',
      navn: 'Bane og kort',
      ikon: 'kort',
      kort: 'Design en bane eller et kort med områder, forhindringer og hemmeligheder.',
      knap: 'Design banen',
      felter: [
        { id: 'spiltype', label: 'Hvad slags spil?', type: 'valg', valg: [AI_VAELGER, ...GENRER] },
        { id: 'tema', label: 'Tema', type: 'tekst', pladsholder: 'fx en forladt forlystelsespark' },
        { id: 'stoerrelse', label: 'Størrelse', type: 'valg', valg: STOERRELSER },
        { id: 'svaerhed', label: 'Sværhedsgrad', type: 'valg', valg: ['Let', 'Mellem', 'Svær', 'Bliver sværere undervejs'] },
        { id: 'ekstra', label: 'Andet, AI\'en skal vide', type: 'langtekst', pladsholder: 'fx "Der skal være en boss til sidst"' },
      ],
      tilfaeldig: (vaelg) => ({
        spiltype: vaelg(['Obby (forhindringsbane)', 'Skræk', 'Eventyr / RPG', 'Overlevelse', 'Puzzle / escape room', 'Racerløb']),
        tema: vaelg(TEMAER),
        stoerrelse: vaelg(STOERRELSER),
        svaerhed: 'Bliver sværere undervejs',
      }),
      prompt: (v) => [
        'Design en bane eller et kort til et Roblox-spil.',
        '',
        ...punkter([['Spiltype', v.spiltype], ['Tema', v.tema], ['Størrelse', v.stoerrelse], ['Sværhedsgrad', v.svaerhed], ['Andet', v.ekstra]]),
        '',
        'Brug denne opbygning:',
        '## Overblik (stemning, form og hvordan spilleren bevæger sig gennem kortet)',
        '## Kort over banen (en simpel tegning med tegn i en ```text-blok, hvor områderne er markeret)',
        '## Områderne (for hvert område: hvad sker der, forhindringer eller aktiviteter og et vartegn)',
        '## Sådan bygger du det (Parts, Materials, farver, Lighting- og Atmosphere-indstillinger og lyde)',
        '## Hemmeligheder og påskeæg',
        '## Tips til at bygge hurtigere',
      ].join('\n'),
      opsummering: (v) => [v.spiltype, v.tema, v.stoerrelse],
      videre: ['Gør den sværere', 'Tilføj et hemmeligt rum', 'Skriv scriptet til checkpoints', 'Flere områder'],
    },
    {
      id: 'butik',
      navn: 'Gamepasses og butik',
      ikon: 'pose',
      kort: 'Gamepasses, Robux-priser og gratis belønninger, der er fair over for spillerne.',
      knap: 'Lav butikken',
      felter: [
        { id: 'om', label: 'Hvad handler dit spil om?', type: 'langtekst', skal: true, pladsholder: 'fx "En simulator, hvor man samler og opdrætter små drager"' },
        { id: 'stil', label: 'Hvordan skal butikken være?', type: 'valg', valg: ['Fair: mest kosmetiske ting', 'Balanceret: lidt hjælp, aldrig pay-to-win'] },
      ],
      eksempler: [
        { om: 'En simulator, hvor man samler og opdrætter små drager.' },
        { om: 'En obby med 50 baner, der bliver sværere og sværere.' },
        { om: 'Et tycoon, hvor man driver sit eget pizzeria.' },
      ],
      prompt: (v) => [
        'Lav en plan for gamepasses og butik til dette Roblox-spil:',
        '',
        v.om,
        '',
        ...punkter([['Stil', v.stil]]),
        '',
        'Brug denne opbygning:',
        '## Gamepasses (en tabel med Navn | Hvad man får | Pris i Robux | Hvorfor folk køber den)',
        '## Developer Products (ting, man kan købe flere gange, i en tabel som ovenfor)',
        '## Gratis belønninger (daglige belønninger, koder og belønninger for at være med i gruppen, så gratis spillere også er glade)',
        '## Hold det fair (hvad du ikke skal sælge, og hvorfor)',
        '## Sådan sætter du det op (hvor man opretter gamepasses, og et kort Script-eksempel med MarketplaceService)',
      ].join('\n'),
      opsummering: (v) => [forkort(v.om, 60)],
      videre: ['Billigere priser', 'Skriv koden til gamepassene', 'Idéer til en VIP-gamepass', 'Flere gratis belønninger'],
    },
    {
      id: 'opdatering',
      navn: 'Opdatering og events',
      ikon: 'megafon',
      kort: 'Idéer til næste opdatering, et event, koder og en færdig opdateringslog.',
      knap: 'Planlæg opdateringen',
      felter: [
        { id: 'om', label: 'Hvad handler dit spil om?', type: 'langtekst', skal: true, pladsholder: 'fx "En obby med 30 baner og et leaderboard"' },
        { id: 'feedback', label: 'Hvad siger spillerne?', type: 'langtekst', pladsholder: 'fx "De elsker kæledyrene, men synes bane 12 er for svær"' },
        { id: 'anledning', label: 'Anledning', type: 'valg', valg: ['Ingen særlig', 'Jul', 'Halloween', 'Sommer', 'Påske', 'Nytår', 'Fastelavn', 'Spillet har fødselsdag', 'En milepæl i antal besøg'] },
      ],
      eksempler: [
        { om: 'En obby med 30 baner og et leaderboard.', feedback: 'Spillerne siger, at der ikke er noget at lave, når de er færdige.' },
        { om: 'Et tycoon, hvor man bygger en zoo.', feedback: 'De elsker dyrene, men synes det går for langsomt i starten.' },
      ],
      prompt: (v) => [
        'Find på idéer til næste opdatering af dette Roblox-spil:',
        '',
        v.om,
        '',
        ...punkter([['Det siger spillerne', v.feedback], ['Anledning', v.anledning === 'Ingen særlig' ? '' : v.anledning]]),
        '',
        'Brug denne opbygning:',
        '## Den store nyhed',
        '## Andre nyheder (5-8 punkter)',
        '## Event (et tidsbegrænset event med opgaver og belønninger)',
        '## Koder (3 idéer til koder og deres belønninger)',
        '## Opdateringslog (klar til at slå op: kort, med emojis, i en ```text-blok)',
        '## Sådan får du spillerne til at komme tilbage',
      ].join('\n'),
      opsummering: (v) => [forkort(v.om, 50), v.anledning === 'Ingen særlig' ? null : v.anledning],
      videre: ['Flere idéer til events', 'Skriv koden til et kodesystem', 'Gør opdateringsloggen kortere', 'Idéer til et sæsonpas'],
    },
    {
      id: 'historie',
      navn: 'Historie og figurer',
      ikon: 'bog',
      kort: 'En verden med figurer, quests og dialog, der er klar til at sætte ind.',
      knap: 'Skriv historien',
      felter: [
        { id: 'om', label: 'Hvad slags spil og verden?', type: 'langtekst', pladsholder: 'fx "Et eventyrspil på en ø, hvor vejret er levende"' },
        { id: 'stemning', label: 'Stemning', type: 'valg', valg: [AI_VAELGER, 'Sjov og fjollet', 'Mystisk', 'Uhyggelig', 'Episk', 'Hyggelig'] },
        { id: 'ekstra', label: 'Andet, AI\'en skal vide', type: 'langtekst', pladsholder: 'fx "Hovedpersonen er en lille robot"' },
      ],
      tilfaeldig: (vaelg) => ({
        om: `Et ${vaelg(['eventyrspil', 'rollespil', 'skrækspil', 'overlevelsesspil', 'puzzlespil'])} med temaet ${vaelg(TEMAER)}.`,
        stemning: AI_VAELGER,
      }),
      prompt: (v) => [
        'Skriv historie og figurer til et Roblox-spil.',
        '',
        ...punkter([['Spil og verden', v.om || AI_VAELGER], ['Stemning', v.stemning], ['Andet', v.ekstra]]),
        '',
        'Brug denne opbygning:',
        '## Verdenen (baggrundshistorien på 5-8 sætninger)',
        '## Figurer (4-6 NPC\'er: navn, udseende, personlighed, hvad de gør i spillet og en replik)',
        '## Quests (5 quests i rækkefølge med mål og belønning)',
        '## Dialog (en kort samtale mellem spilleren og en NPC, klar til at sætte ind)',
        '## Hemmeligheder (mysterier, spillerne kan opdage)',
      ].join('\n'),
      opsummering: (v) => [forkort(v.om, 60) || 'Overrask mig', v.stemning],
      videre: ['Flere figurer', 'Skriv scriptet til dialogen', 'Find på et plot twist', 'Quests til et nyt område'],
    },
    {
      id: 'fejl',
      navn: 'Fejlfinding',
      ikon: 'insekt',
      kort: 'Sæt din kode og fejlbesked ind, så finder AI\'en fejlen og retter den.',
      knap: 'Find fejlen',
      felter: [
        { id: 'kode', label: 'Din kode', type: 'kode', skal: true, pladsholder: 'Sæt hele scriptet ind her' },
        { id: 'fejlbesked', label: 'Fejlbesked fra Output', type: 'kode', pladsholder: 'fx "attempt to index nil with \'leaderstats\'"' },
        { id: 'forventet', label: 'Hvad skulle der ske?', type: 'langtekst', pladsholder: 'fx "Man skal få 10 coins, når man rører døren"' },
        { id: 'placering', label: 'Hvor ligger scriptet?', type: 'tekst', pladsholder: 'fx "Et Script inde i en Part i Workspace"' },
      ],
      eksempler: [
        {
          kode: 'local part = script.Parent\n\npart.Touched:Connect(function(hit)\n\tlocal player = game.Players:GetPlayerFromCharacter(hit.Parent)\n\tplayer.leaderstats.Coins.Value += 10\nend)',
          fejlbesked: 'Workspace.Coin.Script:5: attempt to index nil with \'leaderstats\'',
          forventet: 'Man skal få 10 coins, når man rører mønten, og kun én gang.',
          placering: 'Et Script inde i en Part, der hedder Coin, i Workspace',
        },
      ],
      prompt: (v) => [
        'Hjælp mig med at finde og rette en fejl i min Roblox-kode.',
        '',
        ...punkter([['Det skulle der ske', v.forventet], ['Scriptet ligger', v.placering]]),
        '',
        'Koden:',
        '```lua',
        v.kode,
        '```',
        ...(v.fejlbesked ? ['', 'Fejlbesked fra Output:', '```text', v.fejlbesked, '```'] : ['', 'Jeg har ingen fejlbesked: det virker bare ikke, som det skal.']),
        '',
        'Brug denne opbygning:',
        '## Hvad er galt (forklar det, så en begynder kan forstå det)',
        '## Den rettede kode (hele scriptet, med en kommentar ved hver ændring)',
        '## Sådan undgår du det næste gang',
        '',
        'Hvis der mangler noget, så gæt det mest sandsynlige, og sig, hvad du har gættet.',
      ].join('\n'),
      opsummering: (v) => [forkort(v.fejlbesked || v.forventet || v.kode.split('\n')[0], 60)],
      videre: ['Forklar det mere simpelt', 'Er der andre fejl?', 'Gør koden pænere', 'Tilføj beskeder i Output, så jeg kan følge med'],
    },
    {
      id: 'chat',
      navn: 'Spørg om alt',
      ikon: 'boble',
      kort: 'Spørg om Roblox Studio, Luau eller hvordan du får flere spillere.',
      knap: 'Send',
      felter: [
        { id: 'besked', label: 'Dit spørgsmål', type: 'langtekst', skal: true, pladsholder: 'fx "Hvad er forskellen på et Script og et LocalScript?"' },
      ],
      eksempler: [
        { besked: 'Hvordan kommer jeg i gang med Roblox Studio, hvis jeg aldrig har prøvet det?' },
        { besked: 'Hvad er forskellen på et Script, et LocalScript og et ModuleScript?' },
        { besked: 'Hvordan får jeg flere spillere til mit spil?' },
        { besked: 'Hvordan laver jeg en GUI, der ser godt ud på både mobil og computer?' },
      ],
      prompt: (v) => v.besked,
      opsummering: (v) => [forkort(v.besked, 80)],
      videre: [],
    },
  ];

  const SPROG = {
    da: 'Svar på dansk.',
    en: 'Answer in English, and translate any headings the user asks for into English.',
  };

  /** Instruktionerne, AI'en får før hver samtale. */
  function systemBesked(sprog = 'da') {
    return `Du er Idéklods, en kreativ og erfaren Roblox-udvikler og game designer. Du hjælper folk, ofte unge, der er ved at lære det, med at finde på, planlægge og bygge spil i Roblox Studio.

Sådan arbejder du:
- ${SPROG[sprog] || SPROG.da}
- Vær konkret og kreativ. Undgå de mest oplagte idéer, og giv hver idé et twist, der gør den til noget særligt.
- Hold det realistisk for én person eller et lille hold, der bygger i Roblox Studio. Sig ærligt, hvis noget er svært.
- Find på dine egne idéer, navne og figurer. Du må nævne populære spil som inspiration, men lav aldrig en kopi af et eksisterende spil, og brug ikke andres navne, figurer eller varemærker.
- Alt skal passe til Roblox' Community Standards og til børn: ingen grafisk vold, intet seksuelt indhold og intet hasardspil med Robux.
- Brug de engelske navne fra Roblox Studio (Workspace, ServerScriptService, ReplicatedStorage, StarterPlayerScripts, StarterGui, RemoteEvent, DataStoreService, Gamepass, Developer Product osv.), så man kan finde dem.
- Priser i Robux skal være realistiske for Roblox.
- Skriv i Markdown med overskrifter (##), punktlister og fed tekst, så svaret er nemt at skimme. Gå direkte til sagen uden lang indledning.
- Brug ikke emojis i overskrifter eller forklaringer. Emojis hører kun til i tekster, der skal stå på spilsiden, i opdateringsloggen eller inde i spillet.

Når du skriver Luau-kode:
- Brug moderne Luau: game:GetService(...), task.wait, task.spawn og task.delay (ikke wait og spawn) og typeannotationer, hvor de hjælper.
- Serveren bestemmer. Penge, point, skade, inventar og køb håndteres kun på serveren. Tjek alt, hvad der kommer fra klienten gennem RemoteEvents (typer, afstande og cooldowns), for snydere kan sende hvad som helst.
- Pak DataStore-kald ind i pcall, og gem data, når spilleren forlader spillet, og i game:BindToClose.
- Sæt kode i \`\`\`lua-blokke. Skriv lige over hver blok, hvilken slags script det er (Script, LocalScript eller ModuleScript), hvad det skal hedde, og præcis hvor det skal ligge i Explorer.
- Skriv korte kommentarer i koden, så en begynder kan følge med.
- Skal der bygges noget i Studio (Parts, mapper eller RemoteEvents), så forklar trin for trin, hvad der skal oprettes, og hvad det skal hedde.`;
  }

  // ── Hjælpere ──────────────────────────────────────────────────────

  function forkort(tekst, maks) {
    const t = String(tekst || '').replace(/\s+/g, ' ').trim();
    return t.length > maks ? t.slice(0, maks - 1).trimEnd() + '…' : t;
  }

  /** Laver punkter som "- Genre: Tycoon" og springer tomme felter og "Lad AI'en vælge" over. */
  function punkter(par) {
    return par
      .filter(([, vaerdi]) => typeof vaerdi === 'string' && vaerdi.trim() && vaerdi !== AI_VAELGER)
      .map(([navn, vaerdi]) => {
        const v = vaerdi.trim();
        return v.includes('\n') ? `- ${navn}:\n${v.split('\n').map((l) => '  ' + l).join('\n')}` : `- ${navn}: ${v}`;
      });
  }

  function find(id) {
    const v = VAERKTOEJER.find((x) => x.id === id);
    if (!v) throw new Error(`Ukendt værktøj: ${id}`);
    return v;
  }

  /** Feltværdier med standardværdier for de felter, der mangler. */
  function medStandard(vaerktoej, vaerdier = {}) {
    const ud = {};
    for (const felt of vaerktoej.felter) {
      const v = vaerdier[felt.id];
      if (felt.type === 'valg') ud[felt.id] = felt.valg.includes(v) ? v : felt.valg[0];
      else ud[felt.id] = typeof v === 'string' ? v : '';
    }
    return ud;
  }

  /** Giver en fejlbesked, hvis et felt, der skal udfyldes, er tomt. Ellers null. */
  function tjekFelter(id, vaerdier) {
    const vaerktoej = find(id);
    for (const felt of vaerktoej.felter) {
      if (felt.skal && !String(vaerdier[felt.id] || '').trim()) return `Udfyld "${felt.label}" først.`;
    }
    return null;
  }

  /** Beskeden til AI'en for et værktøj. */
  function bygPrompt(id, vaerdier) {
    const vaerktoej = find(id);
    return vaerktoej.prompt(medStandard(vaerktoej, vaerdier)).trim();
  }

  /** En kort linje, der viser, hvad man bad om, fx "Spilidé · Tycoon · rumvæsner". */
  function opsummer(id, vaerdier) {
    const vaerktoej = find(id);
    const dele = vaerktoej.opsummering(medStandard(vaerktoej, vaerdier))
      .filter((d) => d && d !== AI_VAELGER)
      .map((d) => forkort(d, 80));
    return [vaerktoej.navn, ...dele].join(' · ');
  }

  /** Tilfældige værdier til "Overrask mig", eller null, hvis værktøjet ikke kan det. */
  function tilfaeldigeVaerdier(id, tilfaeldigt = Math.random) {
    const vaerktoej = find(id);
    if (!vaerktoej.tilfaeldig) return null;
    const vaelg = (liste) => liste[Math.floor(tilfaeldigt() * liste.length) % liste.length];
    return vaerktoej.tilfaeldig(vaelg);
  }

  /** Titlen på et svar: den første overskrift uden Markdown og emojis, eller reserven. */
  function titelFra(markdownTekst, reserve) {
    const m = String(markdownTekst || '').match(/^#{1,6}\s+(.+)$/m);
    if (m) {
      const t = m[1]
        .replace(/[*_`~]/g, '')
        .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
        .replace(/[\p{Extended_Pictographic}\u{FE0F}\u{200D}]/gu, '')
        .replace(/^\s*\d+[.)]\s*/, '')
        .trim();
      if (t) return forkort(t, 80);
    }
    return forkort(reserve || 'Uden titel', 80);
  }

  return {
    VAERKTOEJER, GENRER, TEMAER, AI_VAELGER,
    systemBesked, bygPrompt, opsummer, tjekFelter, tilfaeldigeVaerdier, medStandard, titelFra, forkort, find,
  };
});
