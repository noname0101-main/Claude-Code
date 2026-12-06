'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');

const V = require('../public/vaerksted');
const { markdown, farvLuau, renTekst } = require('../public/markdown');
const OR = require('../public/openrouter');
const { lavServer, tjekForespoergsel, lokalVaert } = require('../server');

// ── Værkstedet ──────────────────────────────────────────────────────

test('alle værktøjer har det, siden skal bruge', () => {
  const ider = new Set();
  for (const v of V.VAERKTOEJER) {
    assert.ok(!ider.has(v.id), `dobbelt id: ${v.id}`);
    ider.add(v.id);
    for (const noegle of ['navn', 'ikon', 'farve', 'kort', 'knap']) assert.ok(v[noegle], `${v.id} mangler ${noegle}`);
    assert.ok(Array.isArray(v.felter) && v.felter.length, `${v.id} har ingen felter`);
    assert.ok(Array.isArray(v.videre));
    for (const f of v.felter) {
      assert.ok(['valg', 'tekst', 'langtekst', 'kode'].includes(f.type), `${v.id}.${f.id} har ukendt type`);
      if (f.type === 'valg') assert.ok(f.valg.length > 1);
    }
    // Eksemplerne skal udfylde det felt, der skal udfyldes
    for (const eks of v.eksempler || []) assert.equal(V.tjekFelter(v.id, eks), null, `eksempel i ${v.id} mangler noget`);
  }
});

test('beskeden til AI\'en springer tomme felter og "Lad AI\'en vælge" over', () => {
  const prompt = V.bygPrompt('ide', { genre: 'Tycoon', tema: '  ', spillere: V.AI_VAELGER });
  assert.match(prompt, /^Find på én idé til et Roblox-spil\./);
  assert.match(prompt, /- Genre: Tycoon/);
  assert.doesNotMatch(prompt, /Tema:/);
  assert.doesNotMatch(prompt, /Lad AI'en vælge/);
  assert.match(prompt, /## De første 5 skridt i Roblox Studio/);

  const tre = V.bygPrompt('ide', { antal: '3 korte idéer at vælge mellem' });
  assert.match(tre, /tre forskellige idéer/);
  assert.match(tre, /## Mit valg/);
});

test('ukendte valg i en rulleliste bliver til standardværdien', () => {
  const v = V.medStandard(V.find('script'), { type: 'noget mærkeligt', hvad: 'en dør' });
  assert.equal(v.type, V.AI_VAELGER);
  assert.equal(v.hvad, 'en dør');
  assert.equal(v.ekstra, '');
});

test('felter med flere linjer bliver rykket ind, og kode kommer i en kodeblok', () => {
  const prompt = V.bygPrompt('fejl', { kode: 'local x = 1\nprint(x', fejlbesked: 'Expected \')\'', forventet: 'Linje 1\nLinje 2' });
  assert.match(prompt, /- Det skulle der ske:\n {2}Linje 1\n {2}Linje 2/);
  assert.match(prompt, /```lua\nlocal x = 1\nprint\(x\n```/);
  assert.match(prompt, /```text\nExpected '\)'\n```/);
  assert.match(V.bygPrompt('fejl', { kode: 'x' }), /Jeg har ingen fejlbesked/);
});

test('tjekFelter kræver de felter, der skal udfyldes', () => {
  assert.equal(V.tjekFelter('script', { hvad: '  ' }), 'Udfyld "Hvad skal scriptet gøre?" først.');
  assert.equal(V.tjekFelter('script', { hvad: 'Et sværd' }), null);
  assert.equal(V.tjekFelter('ide', {}), null);
  assert.throws(() => V.tjekFelter('findes-ikke', {}), /Ukendt værktøj/);
});

test('opsummeringen er kort og viser kun det, man har valgt', () => {
  assert.equal(V.opsummer('ide', { genre: 'Tycoon', tema: 'slik' }), 'Spilidé · Tycoon · slik');
  assert.equal(V.opsummer('ide', {}), 'Spilidé');
  assert.equal(V.opsummer('opdatering', { om: 'En obby', anledning: 'Jul' }), 'Opdatering og events · En obby · Jul');
  const lang = V.opsummer('chat', { besked: 'a'.repeat(300) });
  assert.ok(lang.length < 100);
  assert.ok(lang.endsWith('…'));
});

test('"Overrask mig" giver gyldige værdier', () => {
  let n = 0;
  const tilfaeldigt = () => ((n++ * 0.37) % 1);
  for (const v of V.VAERKTOEJER) {
    const vaerdier = V.tilfaeldigeVaerdier(v.id, tilfaeldigt);
    if (!v.tilfaeldig) { assert.equal(vaerdier, null); continue; }
    for (const f of v.felter) {
      if (f.type === 'valg' && vaerdier[f.id] !== undefined) assert.ok(f.valg.includes(vaerdier[f.id]), `${v.id}.${f.id}: ${vaerdier[f.id]}`);
    }
    assert.equal(V.tjekFelter(v.id, vaerdier), null);
  }
  // Også når Math.random giver det største tal, den kan
  assert.ok(V.tilfaeldigeVaerdier('ide', () => 0.9999999).genre);
});

test('titelFra finder den første overskrift uden emojis og Markdown', () => {
  assert.equal(V.titelFra('Intro\n## 🎮 **Slikfabrikken** på Månen\nmere', 'reserve'), 'Slikfabrikken på Månen');
  assert.equal(V.titelFra('## 1. Drage-dalen', 'reserve'), 'Drage-dalen');
  assert.equal(V.titelFra('Ingen overskrift her', 'Spilidé · Tycoon'), 'Spilidé · Tycoon');
  assert.equal(V.titelFra('## ⭐', 'reserve'), 'reserve');
});

test('instruktionerne følger det valgte sprog og nævner sikker kode', () => {
  assert.match(V.systemBesked('da'), /Svar på dansk\./);
  assert.match(V.systemBesked('en'), /Answer in English/);
  assert.match(V.systemBesked('xx'), /Svar på dansk\./);
  assert.match(V.systemBesked(), /Serveren bestemmer/);
});

// ── Markdown ────────────────────────────────────────────────────────

test('markdown escaper HTML, så AI\'en ikke kan indsætte scripts', () => {
  const html = markdown('Hej <script>alert(1)</script> <img src=x onerror=alert(1)>\n\n**<b>fed</b>**');
  assert.doesNotMatch(html, /<script|<img|<b>fed/);
  assert.match(html, /&lt;script&gt;/);
  assert.match(html, /<strong>&lt;b&gt;fed&lt;\/b&gt;<\/strong>/);
});

test('markdown laver kun https-links', () => {
  assert.match(markdown('[docs](https://create.roblox.com/docs)'), /<a href="https:\/\/create\.roblox\.com\/docs" target="_blank" rel="noopener noreferrer">docs<\/a>/);
  assert.doesNotMatch(markdown('[klik](javascript:alert(1))'), /<a /);
  assert.doesNotMatch(markdown('[klik](http://example.com)'), /<a /);
  const citat = markdown('[x](https://a.dk/"onmouseover="alert(1))');
  assert.doesNotMatch(citat, /href="[^"]*"onmouseover/);
  assert.match(markdown('Se https://create.roblox.com/docs.'), /<a href="https:\/\/create\.roblox\.com\/docs"[^>]*>https:\/\/create\.roblox\.com\/docs<\/a>\./);
});

test('markdown: overskrifter, lister, tabeller, citater og streger', () => {
  const html = markdown([
    '# Titel', '## Afsnit', 'En linje', 'og en til', '',
    '- et', '  - indrykket', '- to', '',
    '1. første', '', '2. anden', '',
    '> Et citat', '', '---', '',
    '| Navn | Pris |', '| --- | ---: |', '| VIP | 199 |',
  ].join('\n'));
  assert.match(html, /<h2>Titel<\/h2><h3>Afsnit<\/h3>/);
  assert.match(html, /<p>En linje<br>og en til<\/p>/);
  assert.match(html, /<ul><li>et<ul><li>indrykket<\/li><\/ul><\/li><li>to<\/li><\/ul>/);
  assert.match(html, /<ol><li>første<\/li><li>anden<\/li><\/ol>/);
  assert.match(html, /<blockquote><p>Et citat<\/p><\/blockquote>/);
  assert.match(html, /<hr>/);
  assert.match(html, /<th>Navn<\/th><th style="text-align:right">Pris<\/th>/);
  assert.match(html, /<td>VIP<\/td><td style="text-align:right">199<\/td>/);
});

test('en nummereret liste, der bliver afbrudt af kode, fortsætter med det rigtige nummer', () => {
  const html = markdown('1. Lav en Part\n\n```lua\nprint(1)\n```\n\n2. Tryk Play');
  assert.match(html, /<ol><li>Lav en Part<\/li><\/ol><div class="kodeblok">/);
  assert.match(html, /<ol start="2"><li>Tryk Play<\/li><\/ol>/);
});

test('kursiv rammer ikke snake_case eller gange', () => {
  assert.equal(markdown('brug player_added og 2 * 3 * 4'), '<p>brug player_added og 2 * 3 * 4</p>');
  assert.equal(markdown('*kursiv* og _også_'), '<p><em>kursiv</em> og <em>også</em></p>');
  assert.equal(markdown('`a < b` og ~~nej~~'), '<p><code>a &lt; b</code> og <del>nej</del></p>');
});

test('kodeblokke får en kopiér-knap, og Luau bliver farvelagt', () => {
  const html = markdown('```lua\nlocal Players = game:GetService("Players") -- spillere\n```');
  assert.match(html, /<span>luau<\/span><button type="button" class="kopier-kode" data-kopier-kode>Kopiér<\/button>/);
  assert.match(html, /<span class="t-noegleord">local<\/span>/);
  assert.match(html, /<span class="t-indbygget">game<\/span>:<span class="t-funktion">GetService<\/span>/);
  assert.match(html, /<span class="t-tekst">&quot;Players&quot;<\/span>/);
  assert.match(html, /<span class="t-kommentar">-- spillere<\/span>/);
  // Andre sprog bliver bare escapet
  assert.match(markdown('```text\n<b>\n```'), /<span>text<\/span>.*<code>&lt;b&gt;<\/code>/s);
});

test('en kodeblok, der ikke er lukket endnu, vises som kode, mens svaret bliver skrevet', () => {
  const html = markdown('Her er koden:\n\n```lua\nlocal x = 1\n');
  assert.match(html, /<p>Her er koden:<\/p><div class="kodeblok">/);
  assert.match(html, /<span class="t-tal">1<\/span>/);
});

test('farvLuau giver præcis den samme tekst tilbage, bare med farver', () => {
  const kode = 'local t = { [1] = "a", b = \'c\' } --[[ lang\nkommentar ]] print(`hej {t.b}`, 0x1F, 1e3)\nlocal s = [[\nrå <tekst>\n]]';
  const html = farvLuau(kode);
  const tekst = html.replace(/<[^>]+>/g, '').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&');
  assert.equal(tekst, kode);
  assert.match(html, /<span class="t-kommentar">--\[\[ lang\nkommentar \]\]<\/span>/);
  assert.match(html, /<span class="t-tal">0x1F<\/span>/);
  // Felter som t.b er ikke indbyggede, selvom de hedder det samme som noget indbygget
  assert.doesNotMatch(farvLuau('x.table'), /t-indbygget/);
});

test('renTekst fjerner Markdown og kode', () => {
  assert.equal(renTekst('## 🎮 **Navn**\nTekst med `kode` og [link](https://a.dk)\n```lua\nprint(1)\n```\nslut'), '🎮 Navn Tekst med kode og link slut');
});

// ── OpenRouter ──────────────────────────────────────────────────────

test('SSE-læseren klarer stykker, der bliver delt midt i en linje', () => {
  const stykker = [];
  const p = OR.lavSseParser((s) => stykker.push(s));
  const tekst = ': OPENROUTER PROCESSING\n\ndata: {"choices":[{"delta":{"content":"Hej "}}]}\n\ndata: {"choices":[{"delta":{"content":"æøå"}}]}\n\ndata: [DONE]\n\ndata: {"efter":true}\n\n';
  for (let i = 0; i < tekst.length; i += 5) p.skriv(tekst.slice(i, i + 5));
  p.slut();
  assert.deepEqual(stykker.map((s) => s.choices[0].delta.content), ['Hej ', 'æøå']);
  assert.equal(p.faerdig, true);
});

test('SSE-læseren læser også den sidste linje uden linjeskift', () => {
  const stykker = [];
  const p = OR.lavSseParser((s) => stykker.push(s));
  p.skriv('data: {"a":1}');
  assert.equal(stykker.length, 0);
  p.slut();
  assert.deepEqual(stykker, [{ a: 1 }]);
});

test('SSE-læseren kaster en dansk fejl, hvis OpenRouter fejler midt i svaret', () => {
  const p = OR.lavSseParser(() => {}, { direkte: true });
  assert.throws(() => p.skriv('data: {"error":{"code":402,"message":"Insufficient credits"}}\n'), /ikke flere credits/);
  const p2 = OR.lavSseParser(() => {});
  assert.throws(() => p2.skriv('data: {"error":{"message":"Provider died"}}\n'), /Fejl fra OpenRouter \(Provider died\)/);
});

test('fejlbeskeder afhænger af, hvem der har nøglen', () => {
  assert.match(OR.forklarStatus(401, '', true), /Tjek den under Indstillinger/);
  assert.match(OR.forklarStatus(401, '', false), /OPENROUTER_API_KEY/);
  assert.match(OR.forklarStatus(404, 'No endpoints found for x/y'), /kender ikke modellen \(No endpoints found for x\/y\)/);
  assert.match(OR.forklarStatus(400, 'findes/ikke is not a valid model ID'), /kender ikke modellen .*Vælg en anden/);
  assert.match(OR.forklarStatus(400, 'messages: too short'), /afviste forespørgslen \(messages: too short\)/);
  assert.match(OR.forklarStatus(429), /Vent lidt/);
  assert.equal(OR.forklarStatus(418, 'teapot'), 'Fejl fra OpenRouter (418) (teapot).');
});

test('priser og modelnavne bliver vist pænt', () => {
  assert.equal(OR.prisTekst(0), 'gratis');
  assert.equal(OR.prisTekst(0.01234), '0,0123 $');
  assert.equal(OR.prisTekst(0.5), '0,5 $');
  assert.equal(OR.prisTekst(undefined), '');
  assert.equal(OR.modelNavn('anthropic/claude-sonnet-5.5'), 'Claude Sonnet 5.5');
  assert.equal(OR.modelNavn('google/gemma-4-31b-it:free'), 'gemma-4-31b-it (gratis)');
  assert.equal(OR.anslaaPris({ pricing: { prompt: '0.000002', completion: '0.00001' } }), 0.025);
  assert.equal(OR.anslaaPris({ pricing: { prompt: '-1', completion: '0' } }), null);
  assert.equal(OR.anslaaPris({}), null);
  assert.ok(OR.MODELLER.some((m) => m.id === OR.STANDARD_MODEL));
});

// ── Serveren ────────────────────────────────────────────────────────

function sseSvar(tekst, { bid = 9, vent = 0 } = {}) {
  const bytes = new TextEncoder().encode(tekst);
  return {
    ok: true,
    status: 200,
    body: (async function* () {
      for (let i = 0; i < bytes.length; i += bid) {
        if (vent) await new Promise((r) => setTimeout(r, vent));
        yield bytes.slice(i, i + bid);
      }
    })(),
  };
}

function jsonSvar(status, data) {
  return { ok: status >= 200 && status < 300, status, statusText: 'x', json: async () => data };
}

async function medServer(valg, fn) {
  const server = lavServer({ kunLokal: true, ...valg });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const url = `http://localhost:${server.address().port}`;
  try {
    await fn(url);
  } finally {
    server.closeAllConnections();
    await new Promise((r) => server.close(r));
  }
}

const post = (url, body, headers = { 'Content-Type': 'application/json' }) => fetch(url, { method: 'POST', headers, body: typeof body === 'string' ? body : JSON.stringify(body) });
const GYLDIG = { model: 'anthropic/claude-haiku-5.5', messages: [{ role: 'system', content: 'sys' }, { role: 'user', content: 'Hej' }], temperature: 0.9 };

test('serveren viser siden og fortæller, om den har en nøgle', async () => {
  await medServer({ apiKey: 'hemmelig', model: 'x/y' }, async (url) => {
    const side = await fetch(url + '/');
    assert.equal(side.status, 200);
    assert.match(side.headers.get('content-type'), /text\/html/);
    assert.match(await side.text(), /<title>Idéklods/);
    for (const fil of ['app.js', 'vaerksted.js', 'markdown.js', 'openrouter.js', 'stil.css']) {
      assert.equal((await fetch(`${url}/${fil}`)).status, 200, fil);
    }
    assert.equal((await fetch(url + '/server.js')).status, 404);
    assert.equal((await fetch(url + '/../server.js')).status, 404);
    const status = await (await fetch(url + '/api/status')).json();
    assert.deepEqual(status, { app: 'ideklods', noegle: true, model: 'x/y' });
    assert.ok(!JSON.stringify(status).includes('hemmelig'));
  });
});

test('serveren sender svaret fra OpenRouter videre, mens det bliver skrevet', async () => {
  let kaldt = null;
  const sse = 'data: {"choices":[{"delta":{"content":"Hej"}}]}\n\ndata: {"choices":[{"delta":{}}],"usage":{"cost":0.001}}\n\ndata: [DONE]\n\n';
  const fetchFalsk = async (u, valg) => { kaldt = { u, valg, body: JSON.parse(valg.body) }; return sseSvar(sse); };
  await medServer({ apiKey: 'hemmelig', fetch: fetchFalsk }, async (url) => {
    const res = await post(url + '/api/chat', { ...GYLDIG, messages: [...GYLDIG.messages, { role: 'user', content: 'x', ekstra: 'smides væk' }], max_tokens: 999999, tools: [{}] });
    assert.equal(res.status, 200);
    assert.match(res.headers.get('content-type'), /text\/event-stream/);
    assert.equal(await res.text(), sse);
  });
  assert.equal(kaldt.u, 'https://openrouter.ai/api/v1/chat/completions');
  assert.equal(kaldt.valg.headers.Authorization, 'Bearer hemmelig');
  assert.equal(kaldt.body.model, 'anthropic/claude-haiku-5.5');
  assert.equal(kaldt.body.stream, true);
  assert.equal(kaldt.body.max_tokens, OR.MAKS_TOKENS, 'browseren må ikke bestemme max_tokens');
  assert.equal(kaldt.body.tools, undefined, 'kun de felter, vi kender, bliver sendt videre');
  assert.deepEqual(kaldt.body.usage, { include: true });
  assert.deepEqual(kaldt.body.messages[2], { role: 'user', content: 'x' });
});

test('serveren giver OpenRouters fejl videre med samme status', async () => {
  const fetchFalsk = async () => jsonSvar(402, { error: { code: 402, message: 'Insufficient credits' } });
  await medServer({ apiKey: 'k', fetch: fetchFalsk }, async (url) => {
    const res = await post(url + '/api/chat', GYLDIG);
    assert.equal(res.status, 402);
    assert.deepEqual(await res.json(), { error: { code: 402, message: 'Insufficient credits' } });
  });
});

test('serveren siger til, hvis den ikke kan nå OpenRouter', async () => {
  const fetchFalsk = async () => { throw new TypeError('fetch failed'); };
  await medServer({ apiKey: 'k', fetch: fetchFalsk }, async (url) => {
    const res = await post(url + '/api/chat', GYLDIG);
    assert.equal(res.status, 502);
    assert.match((await res.json()).error.message, /kunne ikke få forbindelse/);
  });
});

test('serveren uden nøgle beder browseren om at bruge sin egen', async () => {
  await medServer({}, async (url) => {
    assert.equal((await (await fetch(url + '/api/status')).json()).noegle, false);
    const res = await post(url + '/api/chat', GYLDIG);
    assert.equal(res.status, 503);
  });
});

test('serveren afviser forespørgsler, der ikke er JSON, ugyldige beskeder og fremmede værter', async () => {
  let kaldt = 0;
  await medServer({ apiKey: 'k', fetch: async () => { kaldt++; return sseSvar(''); } }, async (url) => {
    assert.equal((await post(url + '/api/chat', JSON.stringify(GYLDIG), { 'Content-Type': 'text/plain' })).status, 415);
    assert.equal((await post(url + '/api/chat', '{ikke json')).status, 400);
    assert.equal((await post(url + '/api/chat', { ...GYLDIG, model: 'x y' })).status, 400);
    assert.equal((await post(url + '/api/chat', { ...GYLDIG, messages: [{ role: 'tool', content: 'x' }] })).status, 400);
    assert.equal((await fetch(url + '/api/chat')).status, 404);
    // DNS rebinding: en anden side, der peger på 127.0.0.1
    const fremmed = await new Promise((resolve) => {
      require('http').get(url + '/api/status', { headers: { Host: 'ond.example' } }, resolve);
    });
    assert.equal(fremmed.statusCode, 403);
    fremmed.resume();
  });
  assert.equal(kaldt, 0);
});

test('serveren stopper forespørgslen til OpenRouter, når browseren lukker forbindelsen', async () => {
  let signal = null;
  let startet;
  const erStartet = new Promise((r) => { startet = r; });
  const fetchFalsk = async (u, valg) => {
    signal = valg.signal;
    startet();
    return sseSvar('data: {"choices":[{"delta":{"content":"' + 'x'.repeat(2000) + '"}}]}\n\n', { bid: 10, vent: 5 });
  };
  await medServer({ apiKey: 'k', fetch: fetchFalsk }, async (url) => {
    const styring = new AbortController();
    const res = await fetch(url + '/api/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(GYLDIG), signal: styring.signal });
    await erStartet;
    const laeser = res.body.getReader();
    await laeser.read();
    styring.abort();
    for (let i = 0; i < 50 && !signal.aborted; i++) await new Promise((r) => setTimeout(r, 10));
    assert.equal(signal.aborted, true);
  });
});

test('tjekForespoergsel og lokalVaert', () => {
  assert.equal(tjekForespoergsel(GYLDIG), null);
  assert.match(tjekForespoergsel({ ...GYLDIG, temperature: 5 }), /temperatur/);
  assert.match(tjekForespoergsel({ ...GYLDIG, messages: Array(81).fill({ role: 'user', content: 'x' }) }), /for lang/);
  assert.match(tjekForespoergsel({ ...GYLDIG, messages: [{ role: 'user', content: 'x'.repeat(400001) }] }), /for lang/);
  assert.match(tjekForespoergsel(null), /mangler/);
  assert.equal(tjekForespoergsel({ ...GYLDIG, model: 'google/gemma-4-31b-it:free' }), null);
  assert.equal(tjekForespoergsel({ ...GYLDIG, model: '~anthropic/claude-sonnet-latest' }), null);
  for (const v of ['localhost:3333', '127.0.0.1:80', '[::1]:3333', 'LOCALHOST']) assert.equal(lokalVaert(v), true, v);
  for (const v of ['ond.example', 'localhost.ond.example', '', undefined]) assert.equal(lokalVaert(v), false, String(v));
});
