/*
 * Idéklods – det, der har med OpenRouter at gøre: modeller, danske
 * fejlbeskeder og læsning af svar, der kommer som Server-Sent Events.
 *
 * Filen bruges både i browseren (window.OpenRouter) og i testene (require).
 */
(function (rod, fabrik) {
  'use strict';
  const api = fabrik();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else rod.OpenRouter = api;
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const API = 'https://openrouter.ai/api/v1';

  /** Hvor mange tokens et svar højst må have. Sætter også en grænse for prisen. */
  const MAKS_TOKENS = 8000;

  /** Modeller, der er gode til idéer og Luau-kode. Man kan også skrive et hvilket som helst andet model-id. */
  const MODELLER = [
    { id: 'anthropic/claude-sonnet-5.5', navn: 'Claude Sonnet 5.5', note: 'God til både idéer og kode' },
    { id: 'anthropic/claude-opus-5.5', navn: 'Claude Opus 5.5', note: 'Den klogeste, men dyrere' },
    { id: 'anthropic/claude-haiku-5.5', navn: 'Claude Haiku 5.5', note: 'Hurtig og meget billig' },
    { id: 'openai/gpt-5.6-luna', navn: 'GPT-5.6 Luna', note: 'Billig' },
    { id: 'google/gemini-3.8-flash', navn: 'Gemini 3.8 Flash', note: 'Hurtig' },
    { id: 'deepseek/deepseek-v4.1-flash', navn: 'DeepSeek V4.1 Flash', note: 'Meget billig' },
    { id: 'openrouter/free', navn: 'Gratis model', note: 'Koster ingenting, men kan være langsom' },
  ];

  const STANDARD_MODEL = MODELLER[0].id;

  /** Et kort navn til en model, fx "Claude Sonnet 5.5" eller "gemma-4-31b-it". */
  function modelNavn(id) {
    const kendt = MODELLER.find((m) => m.id === id);
    if (kendt) return kendt.navn;
    return String(id || '').split('/').pop().replace(/:free$/, ' (gratis)');
  }

  /** En forklaring på dansk ud fra HTTP-statuskoden. `direkte` er sand, når browseren selv har nøglen. */
  function forklarStatus(status, besked, direkte) {
    const nyt = besked ? ` (${besked})` : '';
    // OpenRouter svarer 400 på et model-id, der ikke findes
    if (Number(status) === 400 && /not a valid model|model.*(not found|does not exist)/i.test(besked || '')) status = 404;
    switch (Number(status)) {
      case 400: return `OpenRouter afviste forespørgslen${nyt}.`;
      case 401: return direkte
        ? 'OpenRouter kunne ikke genkende din API-nøgle. Tjek den under Indstillinger.'
        : 'OpenRouter kunne ikke genkende serverens API-nøgle. Tjek OPENROUTER_API_KEY, og genstart serveren.';
      case 402: return 'Der er ikke flere credits på OpenRouter-kontoen. Fyld op på https://openrouter.ai/settings/credits, eller vælg "Gratis model" under Indstillinger.';
      case 403: return `OpenRouter blokerede forespørgslen${nyt}.`;
      case 404: return `OpenRouter kender ikke modellen${nyt}. Vælg en anden under Indstillinger.`;
      case 408: return 'OpenRouter brugte for lang tid. Prøv igen.';
      case 413: return 'Samtalen er blevet for lang. Start forfra med en ny besked.';
      case 429: return 'For mange forespørgsler lige nu. Vent lidt, og prøv igen. Gratis modeller har ofte travlt.';
      case 502: return 'Modellen svarer ikke lige nu. Prøv igen om lidt, eller vælg en anden model.';
      case 503: return 'Ingen udbyder kan køre modellen lige nu. Prøv igen om lidt, eller vælg en anden model.';
      default: return `Fejl fra OpenRouter${status ? ` (${status})` : ''}${nyt}.`;
    }
  }

  /**
   * Læser Server-Sent Events. Giv den tekst, efterhånden som den kommer, så
   * kalder den paaData med hvert JSON-stykke. Den kaster en fejl, hvis
   * OpenRouter sender en fejl midt i svaret.
   */
  function lavSseParser(paaData, { direkte = false } = {}) {
    let buffer = '';
    let faerdig = false;
    function linje(l) {
      l = l.trim();
      // Tomme linjer og kommentarer som ": OPENROUTER PROCESSING" holder bare forbindelsen i live
      if (faerdig || !l.startsWith('data:')) return;
      const data = l.slice(5).trim();
      if (data === '[DONE]') { faerdig = true; return; }
      let stykke;
      try { stykke = JSON.parse(data); } catch (e) { return; }
      if (stykke && stykke.error) {
        const fejl = new Error(forklarStatus(Number(stykke.error.code) || 0, stykke.error.message, direkte));
        fejl.status = Number(stykke.error.code) || null;
        throw fejl;
      }
      paaData(stykke);
    }
    return {
      skriv(tekst) {
        buffer += tekst;
        let slut;
        while ((slut = buffer.indexOf('\n')) >= 0) {
          const l = buffer.slice(0, slut);
          buffer = buffer.slice(slut + 1);
          linje(l);
        }
      },
      slut() {
        if (buffer) linje(buffer);
        buffer = '';
      },
      get faerdig() { return faerdig; },
    };
  }

  /** Pris i dollar som tekst, fx "0,012 $". */
  function prisTekst(dollar) {
    if (typeof dollar !== 'number' || !isFinite(dollar)) return '';
    if (dollar === 0) return 'gratis';
    const cifre = dollar < 0.001 ? 5 : dollar < 0.1 ? 4 : 3;
    return `${dollar.toLocaleString('da-DK', { maximumFractionDigits: cifre })} $`;
  }

  /** Et skøn over prisen for et typisk svar (ca. 2.500 tokens ind og 2.000 ud). */
  function anslaaPris(model) {
    const p = model && model.pricing;
    if (!p) return null;
    const ind = Number(p.prompt);
    const ud = Number(p.completion);
    if (!isFinite(ind) || !isFinite(ud) || ind < 0 || ud < 0) return null;
    return 2500 * ind + 2000 * ud;
  }

  return { API, MAKS_TOKENS, MODELLER, STANDARD_MODEL, modelNavn, forklarStatus, lavSseParser, prisTekst, anslaaPris };
});
