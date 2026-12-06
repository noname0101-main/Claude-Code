#!/usr/bin/env node
'use strict';

/*
 * Idéklods-serveren. Start den med `npm start`, og åbn http://localhost:3333.
 *
 * Serveren viser siden og sender beskederne videre til OpenRouter med din
 * nøgle fra OPENROUTER_API_KEY. Nøglen forlader aldrig serveren.
 *
 * Har serveren ingen nøgle, kan man stadig bruge siden: så skriver man sin
 * egen nøgle ind i browseren, og browseren taler selv med OpenRouter.
 */

const fs = require('fs');
const http = require('http');
const path = require('path');
const { API, MAKS_TOKENS } = require('./public/openrouter');

const PORT = Number(process.env.PORT) || 3333;
const VAERT = process.env.HOST || '127.0.0.1'; // kun din egen computer kan se siden
const OFFENTLIG = path.join(__dirname, 'public');
const MAKS_BESKEDER = 80;
const MAKS_TEGN = 400000; // hele samtalen

const FILER = {
  '/': ['index.html', 'text/html; charset=utf-8'],
  '/index.html': ['index.html', 'text/html; charset=utf-8'],
  '/app.js': ['app.js', 'text/javascript; charset=utf-8'],
  '/vaerksted.js': ['vaerksted.js', 'text/javascript; charset=utf-8'],
  '/markdown.js': ['markdown.js', 'text/javascript; charset=utf-8'],
  '/openrouter.js': ['openrouter.js', 'text/javascript; charset=utf-8'],
  '/stil.css': ['stil.css', 'text/css; charset=utf-8'],
};

const SIKKERHED = {
  'X-Content-Type-Options': 'nosniff',
  'Referrer-Policy': 'no-referrer',
  'X-Frame-Options': 'DENY',
};

function laesJson(req) {
  return new Promise((resolve, reject) => {
    let data = '';
    req.setEncoding('utf8');
    req.on('data', (bid) => {
      data += bid;
      if (data.length > MAKS_TEGN * 2) {
        reject(Object.assign(new Error('Forespørgslen er for stor.'), { status: 413 }));
        req.destroy();
      }
    });
    req.on('end', () => {
      try { resolve(data ? JSON.parse(data) : {}); } catch (e) { reject(Object.assign(new Error('Ugyldig JSON.'), { status: 400 })); }
    });
    req.on('error', reject);
  });
}

function svarJson(res, status, data) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', ...SIKKERHED });
  res.end(JSON.stringify(data));
}

/** Samme form som OpenRouters egne fejl, så browseren kan forklare dem på samme måde. */
const fejl = (res, status, message) => svarJson(res, status, { error: { code: status, message } });

/** Tjekker en chat-forespørgsel fra browseren. Giver en fejlbesked eller null. */
function tjekForespoergsel(body) {
  if (!body || typeof body !== 'object') return 'Forespørgslen mangler.';
  if (typeof body.model !== 'string' || !/^[\w.\-/:~]{1,120}$/.test(body.model)) return 'Ugyldigt model-id.';
  if (!Array.isArray(body.messages) || !body.messages.length) return 'Der er ingen beskeder.';
  if (body.messages.length > MAKS_BESKEDER) return 'Samtalen er for lang. Start forfra.';
  let tegn = 0;
  for (const b of body.messages) {
    if (!b || !['system', 'user', 'assistant'].includes(b.role) || typeof b.content !== 'string') return 'Ugyldig besked.';
    tegn += b.content.length;
  }
  if (tegn > MAKS_TEGN) return 'Samtalen er for lang. Start forfra.';
  if (body.temperature !== undefined && !(typeof body.temperature === 'number' && body.temperature >= 0 && body.temperature <= 2)) {
    return 'Ugyldig temperatur.';
  }
  return null;
}

/** Er Host-headeren vores egen computer? Beskytter mod DNS rebinding, når serveren kun lytter lokalt. */
function lokalVaert(host) {
  const navn = String(host || '').replace(/:\d+$/, '').replace(/^\[|\]$/g, '').toLowerCase();
  return navn === 'localhost' || navn === '127.0.0.1' || navn === '::1';
}

/**
 * @param {object} p
 * @param {string} [p.apiKey] OpenRouter-nøglen. Uden den skal browseren bruge sin egen.
 * @param {string} [p.model] Modellen, siden bruger, hvis man ikke selv vælger en.
 * @param {boolean} [p.kunLokal] Afvis forespørgsler, der ikke er til localhost.
 * @param {typeof fetch} [p.fetch]
 */
function lavServer({ apiKey = '', model = null, kunLokal = true, fetch: f = globalThis.fetch } = {}) {
  async function chat(req, res) {
    if (!apiKey) return fejl(res, 503, 'Serveren har ingen OpenRouter-nøgle. Sæt OPENROUTER_API_KEY, eller skriv din egen nøgle på siden.');
    const body = await laesJson(req);
    const problem = tjekForespoergsel(body);
    if (problem) return fejl(res, 400, problem);

    // Stop forespørgslen til OpenRouter, hvis browseren lukker forbindelsen (fx når man trykker Stop)
    const styring = new AbortController();
    res.on('close', () => { if (!res.writableFinished) styring.abort(); });

    let svar;
    try {
      svar = await f(`${API}/chat/completions`, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${apiKey}`,
          'Content-Type': 'application/json',
          'X-Title': 'Ideklods',
        },
        body: JSON.stringify({
          model: body.model,
          messages: body.messages.map((b) => ({ role: b.role, content: b.content })),
          temperature: body.temperature,
          stream: true,
          max_tokens: MAKS_TOKENS,
          usage: { include: true },
        }),
        signal: styring.signal,
      });
    } catch (e) {
      if (styring.signal.aborted) return undefined;
      return fejl(res, 502, 'Serveren kunne ikke få forbindelse til OpenRouter. Tjek internetforbindelsen.');
    }

    if (!svar.ok) {
      let besked = svar.statusText || 'ukendt fejl';
      try {
        const data = await svar.json();
        if (data && data.error && data.error.message) besked = data.error.message;
      } catch (e) { /* svaret var ikke JSON */ }
      return fejl(res, svar.status, besked);
    }

    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-store',
      'X-Accel-Buffering': 'no',
      ...SIKKERHED,
    });
    try {
      for await (const bid of svar.body) {
        if (styring.signal.aborted) break;
        res.write(bid);
      }
    } catch (e) {
      if (!styring.signal.aborted) {
        res.write(`data: ${JSON.stringify({ error: { message: 'Forbindelsen til OpenRouter blev afbrudt. Prøv igen.' } })}\n\n`);
      }
    }
    res.end();
    return undefined;
  }

  function status(req, res) {
    svarJson(res, 200, { app: 'ideklods', noegle: Boolean(apiKey), model });
  }

  return http.createServer(async (req, res) => {
    const sti = req.url.split('?')[0];
    if (kunLokal && !lokalVaert(req.headers.host)) return fejl(res, 403, 'Kun adgang fra din egen computer.');
    try {
      if (req.method === 'GET' && FILER[sti]) {
        const [navn, type] = FILER[sti];
        res.writeHead(200, { 'Content-Type': type, 'Cache-Control': 'no-cache', ...SIKKERHED });
        fs.createReadStream(path.join(OFFENTLIG, navn)).on('error', () => res.end()).pipe(res);
        return undefined;
      }
      if (req.method === 'GET' && sti === '/api/status') return status(req, res);
      if (req.method === 'POST' && sti === '/api/chat') {
        // Andre hjemmesider kan ikke sende JSON hertil uden at spørge først, og det svarer vi nej til
        if (!String(req.headers['content-type'] || '').startsWith('application/json')) return fejl(res, 415, 'Forventede JSON.');
        return await chat(req, res);
      }
      return fejl(res, 404, 'Ikke fundet.');
    } catch (e) {
      if (!e.status) console.error(e);
      if (!res.headersSent) return fejl(res, e.status || 500, e.message || 'Der skete en fejl.');
      res.end();
      return undefined;
    }
  });
}

if (require.main === module) {
  const apiKey = (process.env.OPENROUTER_API_KEY || '').trim();
  const model = (process.env.IDEKLODS_MODEL || '').trim() || null;
  const lokal = ['127.0.0.1', 'localhost', '::1'].includes(VAERT);
  const server = lavServer({ apiKey, model, kunLokal: lokal });
  server.listen(PORT, VAERT, () => {
    console.log(`Idéklods kører på http://localhost:${PORT}`);
    if (apiKey) console.log('Bruger nøglen fra OPENROUTER_API_KEY.');
    else console.log('Ingen OPENROUTER_API_KEY: siden beder om en nøgle i browseren i stedet.');
    if (model) console.log(`Standardmodel: ${model}`);
    if (!lokal && apiKey) {
      console.log('');
      console.log(`⚠️  Serveren lytter på ${VAERT}. Alle, der kan nå den, kan bruge din OpenRouter-nøgle.`);
    }
  });
}

module.exports = { lavServer, tjekForespoergsel, lokalVaert };
