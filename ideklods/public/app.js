/*
 * Idéklods – siden i browseren.
 *
 * Siden kan tale med AI'en på to måder:
 *   1. Gennem server.js, der har OpenRouter-nøglen (OPENROUTER_API_KEY).
 *   2. Direkte med OpenRouter, med en nøgle, man selv sætter ind. Den gemmes
 *      kun i browseren. Sådan virker det også, hvis man bare åbner index.html.
 *
 * Hvert værktøj har sin egen tråd: den første besked bygges af formularen,
 * og bagefter kan man bygge videre på svaret.
 */
(function () {
  'use strict';

  const OR = window.OpenRouter;
  const V = window.Vaerksted;
  const MD = window.Markdown;
  const $ = (id) => document.getElementById(id);

  // ════════════════════════════════════════════════════════════
  //  Stregikoner (24 × 24, tegnes med currentColor)
  // ════════════════════════════════════════════════════════════

  const IKONER = {
    paere: '<path d="M9 18h6M10 21.5h4"/><path d="M12 2.5a6.5 6.5 0 0 0-3.9 11.7c.6.5.9 1.1.9 1.8v.5h6V16c0-.7.3-1.3.9-1.8A6.5 6.5 0 0 0 12 2.5Z"/>',
    kode: '<path d="m16 18 6-6-6-6M8 6l-6 6 6 6"/>',
    maerkat: '<path d="M12.6 2.6A2 2 0 0 0 11.2 2H4a2 2 0 0 0-2 2v7.2a2 2 0 0 0 .6 1.4l8.7 8.7a2.4 2.4 0 0 0 3.4 0l6.6-6.6a2.4 2.4 0 0 0 0-3.4Z"/><circle cx="7.5" cy="7.5" r="1.25"/>',
    kort: '<path d="M14.1 5.1 9.9 3a2 2 0 0 0-1.8 0L3.6 5.3a1 1 0 0 0-.6.9v13.2a1 1 0 0 0 1.4.9l3.7-1.9a2 2 0 0 1 1.8 0l4.2 2.1a2 2 0 0 0 1.8 0l4.5-2.3a1 1 0 0 0 .6-.9V4.6a1 1 0 0 0-1.4-.9l-3.7 1.9a2 2 0 0 1-1.8 0Z"/><path d="M15 5.8v15M9 3.2v15"/>',
    pose: '<path d="M6 2 3 6v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6l-3-4Z"/><path d="M3 6h18M16 10a4 4 0 0 1-8 0"/>',
    megafon: '<path d="m3 11 18-5v12L3 14v-3Z"/><path d="M11.6 16.8a3 3 0 1 1-5.8-1.6"/>',
    bog: '<path d="M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2Z"/><path d="M22 3h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7Z"/>',
    insekt: '<path d="M8 2l1.9 1.9M14.1 3.9 16 2M9 7.1v-1a3 3 0 1 1 6 0v1"/><path d="M12 20c-3.3 0-6-2.7-6-6v-3a4 4 0 0 1 4-4h4a4 4 0 0 1 4 4v3c0 3.3-2.7 6-6 6ZM12 20v-9"/><path d="M6.5 9C4.6 8.8 3 7.1 3 5M6 13H2M3 21c0-2.1 1.7-3.9 3.8-4M21 5c0 2.1-1.6 3.8-3.5 4M22 13h-4M17.2 17c2.1.1 3.8 1.9 3.8 4"/>',
    boble: '<path d="M7.9 20A9 9 0 1 0 4 16.1L2 22Z"/>',
    gemt: '<path d="m19 21-7-4-7 4V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v16Z"/>',
  };

  /** HTML til et stregikon. Navnene kommer fra vores egen liste ovenfor. */
  const ikon = (navn) => `<svg class="ikon" viewBox="0 0 24 24" aria-hidden="true">${IKONER[navn] || IKONER.boble}</svg>`;

  // ════════════════════════════════════════════════════════════
  //  Det, der er gemt i browseren
  // ════════════════════════════════════════════════════════════

  const LAGER = {
    indstillinger: 'ideklods.indstillinger',
    noegle: 'ideklods.noegle',
    felter: 'ideklods.felter',
    traade: 'ideklods.traade',
    bank: 'ideklods.bank',
    valgt: 'ideklods.valgt',
  };
  const lager = {
    hent(navn, standard) {
      try {
        const v = localStorage.getItem(LAGER[navn]);
        return v == null ? standard : JSON.parse(v);
      } catch (e) {
        return standard;
      }
    },
    gem(navn, vaerdi) {
      try {
        localStorage.setItem(LAGER[navn], JSON.stringify(vaerdi));
        return true;
      } catch (e) {
        return false;
      }
    },
    slet(navn) {
      try { localStorage.removeItem(LAGER[navn]); } catch (e) { /* ingenting at gøre */ }
    },
  };

  const objekt = (v) => (v && typeof v === 'object' && !Array.isArray(v) ? v : {});
  const findesVaerktoej = (id) => V.VAERKTOEJER.some((v) => v.id === id);

  /** Ryder op i tråde fra sidste besøg, fx et svar, der blev afbrudt, da siden lukkede. */
  function rydOp(traade) {
    const ud = {};
    for (const [id, t] of Object.entries(objekt(traade))) {
      if (!t || !Array.isArray(t.beskeder) || !findesVaerktoej(id)) continue;
      t.beskeder = t.beskeder.filter((b) => b && (b.role === 'user' || b.role === 'assistant') && typeof b.content === 'string' && (b.role === 'user' || b.content));
      for (const b of t.beskeder) {
        if (b.skriver) { b.skriver = false; b.stoppet = true; }
        b.taenker = false;
      }
      if (t.beskeder.length) ud[id] = t;
    }
    return ud;
  }

  const gemtBank = lager.hent('bank', []);

  const tilstand = {
    server: false, // kører siden fra server.js?
    serverNoegle: false, // har serveren en nøgle?
    serverKendt: false, // har vi spurgt serveren endnu?
    serverModel: null,
    indstillinger: Object.assign({ model: null, sprog: 'da', fantasi: 0.9 }, objekt(lager.hent('indstillinger', {}))),
    noegle: String(lager.hent('noegle', '') || ''),
    felter: objekt(lager.hent('felter', {})),
    traade: rydOp(lager.hent('traade', {})),
    bank: (Array.isArray(gemtBank) ? gemtBank : []).filter((p) => p && Array.isArray(p.beskeder)),
    valgt: findesVaerktoej(lager.hent('valgt', 'ide')) ? lager.hent('valgt', 'ide') : 'ide',
    arbejde: null, // { traad, svar, styring }, mens AI'en skriver
    modeller: null, // alle modeller fra OpenRouter, når de er hentet
  };

  const direkte = () => !tilstand.serverNoegle;
  const aktivModel = () => tilstand.indstillinger.model || tilstand.serverModel || OR.STANDARD_MODEL;
  const nyId = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 8);

  function gemTraade() {
    if (!lager.gem('traade', tilstand.traade)) visBesked('Browseren har ikke mere plads. Slet nogle gamle idéer i idébanken.');
  }

  // ════════════════════════════════════════════════════════════
  //  Små hjælpere
  // ════════════════════════════════════════════════════════════

  /** Laver et element. "text" sætter teksten sikkert; "html" bruges kun til HTML, vi selv har lavet eller escapet. */
  function el(tag, egenskaber, ...boern) {
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(egenskaber || {})) {
      if (v == null || v === false) continue;
      if (k === 'class') e.className = v;
      else if (k === 'text') e.textContent = v;
      else if (k === 'html') e.innerHTML = v;
      else e.setAttribute(k, v === true ? '' : v);
    }
    for (const b of boern.flat()) if (b != null && b !== false) e.append(b);
    return e;
  }

  let beskedTimer = null;
  function visBesked(tekst) {
    const b = $('besked');
    b.textContent = tekst;
    b.hidden = false;
    b.classList.remove('vis');
    void b.offsetWidth; // start animationen forfra
    b.classList.add('vis');
    clearTimeout(beskedTimer);
    beskedTimer = setTimeout(() => { b.hidden = true; }, 2600);
  }

  async function kopier(tekst) {
    try {
      await navigator.clipboard.writeText(tekst);
      return true;
    } catch (e) {
      const t = el('textarea', { readonly: true, style: 'position:fixed;opacity:0;top:0' });
      t.value = tekst;
      document.body.append(t);
      t.select();
      let ok = false;
      try { ok = document.execCommand('copy'); } catch (e2) { /* kunne ikke */ }
      t.remove();
      return ok;
    }
  }

  function filnavn(titel) {
    const navn = String(titel).toLowerCase()
      .replace(/æ/g, 'ae').replace(/ø/g, 'oe').replace(/å/g, 'aa')
      .normalize('NFKD').replace(/[̀-ͯ]/g, '')
      .replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '')
      .slice(0, 50);
    return (navn || 'ideklods') + '.md';
  }

  function download(navn, tekst) {
    const url = URL.createObjectURL(new Blob([tekst], { type: 'text/markdown;charset=utf-8' }));
    const a = el('a', { href: url, download: navn });
    document.body.append(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 2000);
  }

  const dato = (ms) => new Date(ms).toLocaleDateString('da-DK', { day: 'numeric', month: 'short', year: 'numeric' });

  function rulTil(element, blok = 'start') {
    if (element) element.scrollIntoView({ behavior: 'smooth', block: blok });
  }

  function traadTitel(traad) {
    const svar = traad.beskeder.find((b) => b.role === 'assistant' && b.content);
    return V.titelFra(svar && svar.content, traad.opsummering);
  }

  /** Hele tråden som Markdown, til download. */
  function traadSomMarkdown(traad) {
    const dele = [`# ${traadTitel(traad)}`, `_${traad.opsummering} · lavet med Idéklods ${dato(traad.oprettet || Date.now())}_`];
    for (const b of traad.beskeder) {
      if (b.bestilling) continue;
      if (b.role === 'user') dele.push(`> **Du:** ${b.content.replace(/\n/g, '\n> ')}`);
      else dele.push(b.content);
    }
    return dele.join('\n\n---\n\n').replace(/^(# .*)\n\n---\n\n/, '$1\n\n') + '\n';
  }

  // ════════════════════════════════════════════════════════════
  //  Forbindelsen til AI'en
  // ════════════════════════════════════════════════════════════

  /** Sender en chat-forespørgsel og kalder paaData med hvert stykke af svaret. */
  async function stroem(body, signal, paaData) {
    const d = direkte();
    const fuld = Object.assign({}, body, { stream: true, max_tokens: OR.MAKS_TOKENS, usage: { include: true } });
    let res;
    try {
      res = await fetch(d ? `${OR.API}/chat/completions` : 'api/chat', {
        method: 'POST',
        headers: d
          ? { Authorization: `Bearer ${tilstand.noegle}`, 'Content-Type': 'application/json', 'X-Title': 'Ideklods' }
          : { 'Content-Type': 'application/json' },
        body: JSON.stringify(fuld),
        signal,
      });
    } catch (e) {
      if (e && e.name === 'AbortError') throw e;
      throw new Error(d
        ? 'Kunne ikke få forbindelse til OpenRouter. Tjek din internetforbindelse.'
        : 'Kunne ikke få forbindelse til Idéklods-serveren. Kører den stadig?');
    }
    if (!res.ok) {
      let besked = '';
      try {
        const data = await res.json();
        besked = (data && data.error && data.error.message) || '';
      } catch (e) { /* svaret var ikke JSON */ }
      throw new Error(OR.forklarStatus(res.status, besked, d));
    }
    const parser = OR.lavSseParser(paaData, { direkte: d });
    const laeser = res.body.getReader();
    const dekoder = new TextDecoder();
    for (;;) {
      const { done, value } = await laeser.read();
      if (done) break;
      parser.skriv(dekoder.decode(value, { stream: true }));
      if (parser.faerdig) { laeser.cancel().catch(() => {}); break; }
    }
    parser.skriv(dekoder.decode());
    parser.slut();
  }

  /** Tjekker, om der er en nøgle. Hvis ikke, vises feltet til nøglen. */
  function klarTilAtSende() {
    if (!direkte() || tilstand.noegle) return true;
    $('noegleBanner').hidden = false;
    rulTil($('noegleBanner'), 'center');
    $('bannerNoegle').focus({ preventScroll: true });
    visBesked('Sæt din OpenRouter-nøgle ind først.');
    return false;
  }

  let opdateringPlanlagt = false;
  function planlaegOpdatering() {
    if (opdateringPlanlagt) return;
    opdateringPlanlagt = true;
    requestAnimationFrame(() => {
      opdateringPlanlagt = false;
      opdaterSvarMensDetSkrives();
    });
  }

  /** Kan man se bunden af svaret (der hvor det vokser)? Så følger siden med, mens det bliver skrevet. */
  const svaretSesNederst = () => {
    const r = $('traad').getBoundingClientRect();
    return r.bottom <= window.innerHeight + 160 && r.bottom > 0;
  };

  function opdaterSvarMensDetSkrives() {
    const a = tilstand.arbejde;
    if (!a || tilstand.valgt !== a.traad.vaerktoej || tilstand.traade[a.traad.vaerktoej] !== a.traad) return;
    const krop = document.querySelector('.svar[data-skriver] .svar-krop');
    if (!krop) return;
    const foelg = svaretSesNederst();
    udfyldSvarKrop(krop, a.svar);
    if (foelg) {
      const under = $('traad').getBoundingClientRect().bottom - (window.innerHeight - 48);
      if (under > 0) window.scrollBy({ top: under, behavior: 'instant' });
    }
  }

  async function send(traad) {
    const styring = new AbortController();
    const model = aktivModel();
    const svar = { role: 'assistant', content: '', model, pris: null, skriver: true, taenker: false };
    traad.fejl = null;
    const beskeder = [
      { role: 'system', content: V.systemBesked(tilstand.indstillinger.sprog) },
      ...traad.beskeder.filter((b) => b.content).map((b) => ({ role: b.role, content: b.content })),
    ];
    traad.beskeder.push(svar);
    tilstand.arbejde = { traad, svar, styring };
    visTraad();
    opdaterKnapper();
    opdaterMenu();

    try {
      await stroem({ model, messages: beskeder, temperature: Number(tilstand.indstillinger.fantasi) || 0.9 }, styring.signal, (stykke) => {
        const valg = stykke.choices && stykke.choices[0];
        const delta = valg && valg.delta;
        if (delta && typeof delta.content === 'string' && delta.content) {
          svar.content += delta.content;
          svar.taenker = false;
          planlaegOpdatering();
        } else if (delta && (delta.reasoning || delta.reasoning_details) && !svar.content && !svar.taenker) {
          svar.taenker = true;
          planlaegOpdatering();
        }
        if (stykke.usage && typeof stykke.usage.cost === 'number') svar.pris = stykke.usage.cost;
        if (typeof stykke.model === 'string' && stykke.model) svar.model = stykke.model;
        if (valg && valg.finish_reason === 'length') svar.afskaaret = true;
      });
      if (!svar.content.trim()) throw new Error('Modellen sendte et tomt svar. Prøv igen, eller vælg en anden model under Indstillinger.');
    } catch (e) {
      if (e && e.name === 'AbortError') svar.stoppet = true;
      else traad.fejl = (e && e.message) || 'Der skete en fejl.';
    } finally {
      svar.skriver = false;
      svar.taenker = false;
      if (!svar.content.trim()) {
        traad.beskeder.splice(traad.beskeder.indexOf(svar), 1);
        if (svar.stoppet && !traad.fejl) traad.fejl = 'Du stoppede AI\'en, før den nåede at skrive noget.';
      } else if (traad.fejl) {
        // Fejlen kom midt i svaret: behold det, der nåede at komme
        svar.fejl = traad.fejl;
        traad.fejl = null;
      }
      tilstand.arbejde = null;
      if (traad.gemt && !traad.fejl && tilstand.bank.some((p) => p.id === traad.gemt)) gemIBank(traad, { stille: true });
      gemTraade();
      visTraad();
      opdaterKnapper();
      opdaterMenu();
    }
  }

  // ════════════════════════════════════════════════════════════
  //  Værktøjer og formular
  // ════════════════════════════════════════════════════════════

  function visVaerktoejer() {
    const ul = $('vaerktoejsliste');
    ul.textContent = '';
    for (const v of V.VAERKTOEJER) {
      ul.append(el('li', null, el('button', { type: 'button', class: 'kort vaerktoej', 'data-vaerktoej': v.id },
        el('span', { class: 'ikonfelt', html: ikon(v.ikon) }),
        el('span', { class: 'vaerktoej-navn', text: v.navn }),
        el('span', { class: 'vaerktoej-tekst', text: v.kort }),
        el('span', { class: 'vaerktoej-status', hidden: true }))));
    }
  }

  function opdaterMenu() {
    for (const knap of document.querySelectorAll('.vaerktoej')) {
      const id = knap.dataset.vaerktoej;
      knap.setAttribute('aria-pressed', id === tilstand.valgt ? 'true' : 'false');
      const status = knap.querySelector('.vaerktoej-status');
      const arbejder = !!(tilstand.arbejde && tilstand.arbejde.traad.vaerktoej === id);
      status.hidden = !tilstand.traade[id] && !arbejder;
      status.textContent = arbejder ? 'Skriver' : 'Har et svar';
      status.classList.toggle('arbejder', arbejder);
    }
    const n = tilstand.bank.length;
    $('bankTaeller').hidden = n === 0;
    $('bankTaeller').textContent = String(n);
  }

  function vaelg(id, { rul = false } = {}) {
    if (!findesVaerktoej(id)) id = 'ide';
    tilstand.valgt = id;
    lager.gem('valgt', id);
    visFormular();
    visTraad();
    opdaterMenu();
    opdaterKnapper();
    if (rul) rulTil($('vaerksted'));
  }

  let gemFelterTimer = null;
  function gemFelter() {
    clearTimeout(gemFelterTimer);
    gemFelterTimer = setTimeout(gemFelterNu, 250);
  }
  function gemFelterNu() {
    clearTimeout(gemFelterTimer);
    gemFelterTimer = null;
    lager.gem('felter', tilstand.felter);
  }
  // Gem det sidste, man skrev, hvis siden bliver lukket eller genindlæst lige efter
  window.addEventListener('pagehide', () => { if (gemFelterTimer) gemFelterNu(); });

  function visFormular() {
    const v = V.find(tilstand.valgt);
    $('formIkon').innerHTML = ikon(v.ikon);
    $('formTitel').textContent = v.navn;
    $('formTekst').textContent = v.kort;
    $('formFejl').hidden = true;
    $('overraskKnap').hidden = !v.tilfaeldig;

    const vaerdier = V.medStandard(v, tilstand.felter[v.id]);
    const felter = $('felter');
    felter.textContent = '';
    for (const f of v.felter) {
      const id = `f-${f.id}`;
      let input;
      if (f.type === 'valg') {
        input = el('select', { id, name: f.id }, f.valg.map((x) => el('option', { value: x, text: x })));
      } else if (f.type === 'tekst') {
        input = el('input', { id, name: f.id, type: 'text', placeholder: f.pladsholder, autocomplete: 'off' });
      } else {
        input = el('textarea', {
          id, name: f.id, placeholder: f.pladsholder, rows: f.type === 'kode' ? 7 : 3,
          class: f.type === 'kode' ? 'kodefelt' : null, spellcheck: f.type === 'kode' ? 'false' : null,
        });
      }
      input.value = vaerdier[f.id];
      if (f.skal) input.required = true;
      input.addEventListener('input', () => {
        tilstand.felter[v.id] = Object.assign({}, tilstand.felter[v.id], { [f.id]: input.value });
        $('formFejl').hidden = true;
        gemFelter();
      });
      const bred = f.type === 'langtekst' || f.type === 'kode';
      felter.append(el('div', { class: `felt${bred ? ' felt-bred' : ''}` },
        el('label', { class: 'felt-label', for: id }, f.label, !f.skal && f.type !== 'valg' ? el('span', { class: 'valgfri', text: 'valgfri' }) : null),
        input));
    }

    const eksempler = $('eksempler');
    eksempler.textContent = '';
    eksempler.hidden = !v.eksempler;
    if (v.eksempler) {
      eksempler.append(el('span', { class: 'eksempler-titel', text: 'Prøv fx' }));
      v.eksempler.forEach((eks, i) => {
        const tekst = V.forkort(eks[v.felter.find((f) => f.skal).id], 48);
        eksempler.append(el('button', { type: 'button', class: 'eksempel', 'data-eksempel': i, text: tekst }));
      });
    }
  }

  function laesFormular() {
    const v = V.find(tilstand.valgt);
    const vaerdier = {};
    for (const f of v.felter) vaerdier[f.id] = $(`f-${f.id}`).value;
    return vaerdier;
  }

  function udfyldFormular(vaerdier) {
    const v = V.find(tilstand.valgt);
    tilstand.felter[v.id] = Object.assign({}, tilstand.felter[v.id], vaerdier);
    gemFelterNu();
    visFormular();
  }

  function start() {
    if (tilstand.arbejde) { visBesked('Vent, til AI\'en er færdig med at skrive.'); return; }
    const v = V.find(tilstand.valgt);
    const vaerdier = laesFormular();
    const fejl = V.tjekFelter(v.id, vaerdier);
    if (fejl) {
      $('formFejl').textContent = fejl;
      $('formFejl').hidden = false;
      const tomt = v.felter.find((f) => f.skal && !String(vaerdier[f.id] || '').trim());
      if (tomt) $(`f-${tomt.id}`).focus();
      return;
    }
    tilstand.felter[v.id] = Object.assign({}, tilstand.felter[v.id], vaerdier);
    gemFelterNu();
    if (!klarTilAtSende()) return;
    const traad = {
      id: nyId(),
      vaerktoej: v.id,
      opsummering: V.opsummer(v.id, vaerdier),
      beskeder: [{ role: 'user', content: V.bygPrompt(v.id, vaerdier), bestilling: true }],
      oprettet: Date.now(),
      gemt: null,
      fejl: null,
    };
    tilstand.traade[v.id] = traad;
    send(traad);
    rulTil($('traad'));
  }

  function opdaterKnapper() {
    const travl = !!tilstand.arbejde;
    const v = V.find(tilstand.valgt);
    const lav = $('lavKnap');
    lav.disabled = travl;
    lav.textContent = travl ? 'Skriver…' : v.knap;
    $('overraskKnap').disabled = travl;
    $('heroOverrask').disabled = travl;
    $('videreKnap').disabled = travl;
  }

  // ════════════════════════════════════════════════════════════
  //  Tråden: bestilling, svar og opfølgning
  // ════════════════════════════════════════════════════════════

  function udfyldSvarKrop(krop, svar) {
    if (!svar.content) {
      krop.innerHTML = '';
      krop.append(el('p', { class: 'venter' },
        el('span', { class: 'prikker', 'aria-hidden': 'true' }, el('i'), el('i'), el('i')),
        svar.taenker ? 'Tænker' : 'Går i gang'));
      return;
    }
    krop.innerHTML = MD.markdown(svar.content);
    if (svar.skriver) {
      // Sæt markøren lige efter det sidste ord, ikke på en linje for sig selv
      let maal = krop;
      while (maal.lastChild && maal.lastChild.nodeType === 1 && !maal.lastChild.matches('.kodeblok, .tabel, br, hr')) maal = maal.lastChild;
      maal.append(el('span', { class: 'markoer', 'aria-hidden': 'true' }));
    }
  }

  function svarKort(traad, svar, indeks, sidste) {
    const krop = el('div', { class: 'svar-krop md' });
    udfyldSvarKrop(krop, svar);
    const meta = [OR.modelNavn(svar.model), OR.prisTekst(svar.pris)].filter(Boolean).join(' · ');
    const knap = (handling, tekst, ekstra) => el('button', Object.assign({ type: 'button', class: 'pille pille-kant pille-lille', 'data-handling': handling, 'data-indeks': indeks, text: tekst }, ekstra));
    const knapper = svar.skriver
      ? [knap('stop', 'Stop')]
      : [
        knap('kopier', 'Kopiér'),
        knap('gem', traad.gemt ? 'Gemt' : 'Gem', traad.gemt ? { class: 'pille pille-kant pille-lille aktiv', 'aria-pressed': 'true' } : null),
        knap('download', 'Download'),
        sidste ? knap('igen', 'Nyt svar', { title: 'Lav et nyt svar på det samme' }) : null,
      ];
    return el('article', { class: 'kort svar', 'data-indeks': indeks, 'data-skriver': svar.skriver ? true : null, 'aria-busy': svar.skriver ? 'true' : null },
      krop,
      svar.stoppet ? el('p', { class: 'note', text: 'Du stoppede svaret her.' }) : null,
      svar.afskaaret ? el('p', { class: 'note', text: 'Svaret blev for langt og er skåret af. Skriv "Fortsæt" for at få resten.' }) : null,
      svar.fejl ? el('p', { class: 'note note-fejl', text: svar.fejl }) : null,
      el('footer', { class: 'svar-fod' },
        el('span', { class: 'svar-meta', text: meta }),
        el('div', { class: 'svar-knapper' }, knapper)));
  }

  function visTraad() {
    const boks = $('traad');
    boks.textContent = '';
    const traad = tilstand.traade[tilstand.valgt];
    const videre = $('videre');
    if (!traad) { videre.hidden = true; return; }
    const v = V.find(traad.vaerktoej);
    const arbejder = !!(tilstand.arbejde && tilstand.arbejde.traad === traad);
    const sidsteSvar = traad.beskeder.map((b) => b.role).lastIndexOf('assistant');

    traad.beskeder.forEach((b, i) => {
      if (b.role === 'user' && b.bestilling) {
        boks.append(el('div', { class: 'bestilling' },
          el('span', { class: 'ikonfelt ikonfelt-lille', html: ikon(v.ikon) }),
          el('div', { class: 'bestilling-tekst' },
            el('b', { text: traad.opsummering }),
            el('details', null,
              el('summary', { text: 'Se beskeden til AI\'en' }),
              el('pre', { class: 'prompt', text: b.content })))));
      } else if (b.role === 'user') {
        boks.append(el('div', { class: 'boble' }, el('p', { text: b.content })));
      } else {
        boks.append(svarKort(traad, b, i, i === sidsteSvar && !arbejder && !traad.fejl));
      }
    });

    if (traad.fejl) {
      const sidste = traad.beskeder[traad.beskeder.length - 1];
      boks.append(el('div', { class: 'kort fejlkort', role: 'alert' },
        el('span', { class: 'status status-roed' }, el('i', { class: 'prik', 'aria-hidden': 'true' }), 'Fejl'),
        el('p', { text: traad.fejl }),
        el('div', { class: 'fejl-knapper' },
          el('button', { type: 'button', class: 'pille pille-lys pille-lille', 'data-handling': 'proev', text: 'Prøv igen' }),
          sidste && sidste.role === 'user' && !sidste.bestilling
            ? el('button', { type: 'button', class: 'pille pille-kant pille-lille', 'data-handling': 'ret', text: 'Ret beskeden' }) : null,
          el('button', { type: 'button', class: 'pille pille-kant pille-lille', 'data-handling': 'indstillinger', text: 'Indstillinger' }))));
    }

    const sidste = traad.beskeder[traad.beskeder.length - 1];
    videre.hidden = arbejder || !!traad.fejl || !sidste || sidste.role !== 'assistant';
    const forslag = $('videreForslag');
    forslag.textContent = '';
    for (const f of v.videre) forslag.append(el('button', { type: 'button', class: 'forslag-knap', 'data-forslag': f, text: f }));
    forslag.hidden = !v.videre.length;
    const pris = traad.beskeder.reduce((sum, b) => sum + (typeof b.pris === 'number' ? b.pris : 0), 0);
    const svarMedPris = traad.beskeder.filter((b) => typeof b.pris === 'number').length;
    $('samletPris').textContent = svarMedPris > 1 ? `Hele samtalen: ${OR.prisTekst(pris)}` : '';
  }

  function sendVidere(tekst) {
    const traad = tilstand.traade[tilstand.valgt];
    tekst = String(tekst || '').trim();
    if (!traad || !tekst) return;
    if (tilstand.arbejde) { visBesked('Vent, til AI\'en er færdig med at skrive.'); return; }
    if (!klarTilAtSende()) return;
    traad.beskeder.push({ role: 'user', content: tekst });
    const felt = $('videreTekst');
    felt.value = '';
    tilpasHoejde(felt);
    send(traad);
  }

  function tilpasHoejde(felt) {
    felt.style.height = 'auto';
    felt.style.height = Math.min(felt.scrollHeight + 2, 220) + 'px';
  }

  // ════════════════════════════════════════════════════════════
  //  Idébanken
  // ════════════════════════════════════════════════════════════

  function gemIBank(traad, { stille = false } = {}) {
    const post = {
      id: traad.gemt || nyId(),
      vaerktoej: traad.vaerktoej,
      titel: traadTitel(traad),
      opsummering: traad.opsummering,
      oprettet: traad.oprettet || Date.now(),
      gemt: Date.now(),
      beskeder: traad.beskeder
        .filter((b) => b.content && !b.skriver)
        .map((b) => ({ role: b.role, content: b.content, bestilling: b.bestilling || undefined, model: b.model, pris: b.pris })),
    };
    const foer = tilstand.bank.slice();
    const i = tilstand.bank.findIndex((p) => p.id === post.id);
    if (i >= 0) tilstand.bank[i] = post;
    else tilstand.bank.unshift(post);
    if (!lager.gem('bank', tilstand.bank)) {
      tilstand.bank = foer;
      visBesked('Browseren har ikke mere plads. Slet nogle gamle idéer i idébanken.');
      return;
    }
    traad.gemt = post.id;
    gemTraade();
    opdaterMenu();
    visBank();
    if (!stille) visBesked('Gemt i idébanken.');
  }

  function bankSomMarkdown(post) {
    return traadSomMarkdown({ beskeder: post.beskeder, opsummering: post.opsummering, oprettet: post.oprettet });
  }

  function visBank() {
    const ul = $('bankListe');
    ul.textContent = '';
    const soeg = $('bankSoeg').value.trim().toLowerCase();
    const poster = tilstand.bank.filter((p) => !soeg || `${p.titel} ${p.opsummering} ${p.beskeder.map((b) => b.content).join(' ')}`.toLowerCase().includes(soeg));
    for (const p of poster) {
      const v = findesVaerktoej(p.vaerktoej) ? V.find(p.vaerktoej) : V.find('chat');
      const svar = p.beskeder.find((b) => b.role === 'assistant');
      // Den første overskrift står allerede som titel, så den kommer ikke med i teksten
      const tekst = MD.renTekst(svar ? svar.content.replace(/^\s*#{1,6}\s+.*(\n|$)/, '') : '').replace(/[\p{Extended_Pictographic}\u{FE0F}]/gu, '').trim();
      ul.append(el('li', null, el('article', { class: 'kort bankpost' },
        el('div', { class: 'bankpost-top' },
          el('span', { class: 'bankpost-vaerktoej', html: ikon(v.ikon) }, v.navn),
          el('time', { datetime: new Date(p.gemt).toISOString(), text: dato(p.gemt) })),
        el('h3', { text: p.titel }),
        el('p', { class: 'bankpost-tekst', text: V.forkort(tekst, 150) }),
        el('div', { class: 'bankpost-knapper' },
          el('button', { type: 'button', class: 'pille pille-lys pille-lille', 'data-bank': 'aabn', 'data-id': p.id, text: 'Åbn' }),
          el('button', { type: 'button', class: 'pille pille-kant pille-lille', 'data-bank': 'download', 'data-id': p.id, text: 'Download' }),
          el('button', { type: 'button', class: 'linkknap farlig', 'data-bank': 'slet', 'data-id': p.id, text: 'Slet' })))));
    }
    $('bankTom').hidden = tilstand.bank.length > 0;
    $('bankDownload').hidden = tilstand.bank.length === 0;
    $('bankSoeg').hidden = tilstand.bank.length < 4;
    if (tilstand.bank.length && !poster.length) ul.append(el('li', { class: 'ingen-fund', text: 'Ingen gemte svar passer til søgningen.' }));
  }

  // ════════════════════════════════════════════════════════════
  //  Indstillinger og status
  // ════════════════════════════════════════════════════════════

  function gemIndstillinger() {
    lager.gem('indstillinger', tilstand.indstillinger);
    opdaterStatus();
  }

  function opdaterStatus() {
    const navn = OR.modelNavn(aktivModel());
    const mangler = direkte() && !tilstand.noegle;
    $('modelNavn').textContent = navn;
    $('modelKnap').classList.toggle('mangler', mangler);
    $('modelKnap').title = mangler ? 'Mangler en OpenRouter-nøgle' : `Model: ${aktivModel()}`;
    const status = $('status');
    status.classList.toggle('status-groen', tilstand.serverKendt && !mangler);
    status.classList.toggle('status-gul', tilstand.serverKendt && mangler);
    $('statusTekst').textContent = !tilstand.serverKendt ? 'Forbinder' : mangler ? 'Mangler en OpenRouter-nøgle' : `Klar · ${navn}`;
  }

  function opdaterBanner() {
    $('noegleBanner').hidden = !(direkte() && !tilstand.noegle);
    opdaterStatus();
  }

  const fantasiNavn = (t) => (t < 0.5 ? 'rolig' : t < 0.85 ? 'normal' : t < 1.1 ? 'kreativ' : 'vild');

  let modelHentning = null;
  function hentModeller() {
    if (!modelHentning) {
      modelHentning = fetch(`${OR.API}/models`)
        .then((r) => (r.ok ? r.json() : Promise.reject(new Error(String(r.status)))))
        .then((d) => {
          tilstand.modeller = Array.isArray(d && d.data) ? d.data : [];
          return tilstand.modeller;
        })
        .catch(() => { modelHentning = null; return null; });
    }
    return modelHentning;
  }

  function prisFor(id) {
    if (!tilstand.modeller) return null;
    const m = tilstand.modeller.find((x) => x.id === id);
    return m ? OR.anslaaPris(m) : undefined;
  }

  function visModelPris() {
    const id = aktivModel();
    const pris = prisFor(id);
    const p = $('modelPris');
    if (pris === undefined) p.textContent = `OpenRouter kender ikke "${id}". Tjek stavningen på openrouter.ai/models.`;
    else if (pris === null) p.textContent = '';
    else p.textContent = pris === 0 ? `${OR.modelNavn(id)} er gratis.` : `Et typisk svar med ${OR.modelNavn(id)} koster ca. ${OR.prisTekst(pris)}.`;
    p.classList.toggle('hjaelp-fejl', pris === undefined);
  }

  function visModelValg() {
    const boks = $('modelValg');
    boks.textContent = '';
    const nu = aktivModel();
    for (const m of OR.MODELLER) {
      const pris = prisFor(m.id);
      const prisTekst = typeof pris === 'number' ? (pris === 0 ? 'gratis' : `ca. ${OR.prisTekst(pris)}`) : '';
      const radio = el('input', { type: 'radio', name: 'model', value: m.id });
      radio.checked = m.id === nu;
      boks.append(el('label', { class: 'modelpunkt' }, radio,
        el('span', { class: 'modelpunkt-tekst' }, el('b', { text: m.navn }), el('small', { text: m.note })),
        el('span', { class: 'modelpunkt-pris', text: prisTekst })));
    }
    $('andenModel').value = OR.MODELLER.some((m) => m.id === nu) ? '' : nu;
    visModelPris();
  }

  function saetNoegleStatus(tekst, slags) {
    const s = $('noegleStatus');
    s.textContent = tekst;
    s.classList.toggle('hjaelp-ok', slags === 'ok');
    s.classList.toggle('hjaelp-fejl', slags === 'fejl');
  }

  function visNoegleFelt() {
    const harServer = tilstand.serverNoegle;
    $('noegleInput').hidden = harServer;
    $('noegleHjaelp').hidden = harServer;
    $('glemNoegle').hidden = harServer || !tilstand.noegle;
    $('noegle').value = tilstand.noegle;
    if (harServer) saetNoegleStatus('Serveren har en nøgle, så du behøver ikke skrive en her.', 'ok');
    else saetNoegleStatus(tilstand.noegle ? 'Nøglen er gemt i denne browser.' : 'Du mangler en nøgle.', tilstand.noegle ? null : 'fejl');
  }

  function aabnIndstillinger() {
    visModelValg();
    $('sprogValg').value = tilstand.indstillinger.sprog === 'en' ? 'en' : 'da';
    $('fantasi').value = String(tilstand.indstillinger.fantasi);
    $('fantasiTekst').textContent = fantasiNavn(Number(tilstand.indstillinger.fantasi));
    visNoegleFelt();
    $('indstillinger').showModal();
    hentModeller().then((modeller) => {
      if (!modeller) return;
      const liste = $('alleModeller');
      if (!liste.children.length) {
        for (const m of modeller.slice().sort((a, b) => a.id.localeCompare(b.id))) liste.append(el('option', { value: m.id }));
      }
      if ($('indstillinger').open) visModelValg();
    });
  }

  async function tjekNoegle() {
    const noegle = $('noegle').value.trim();
    if (!noegle) { saetNoegleStatus('Skriv en nøgle først.', 'fejl'); return; }
    saetNoegleStatus('Tjekker…');
    try {
      const res = await fetch(`${OR.API}/key`, { headers: { Authorization: `Bearer ${noegle}` } });
      if (!res.ok) {
        let besked = '';
        try { besked = ((await res.json()).error || {}).message || ''; } catch (e) { /* ikke JSON */ }
        saetNoegleStatus(OR.forklarStatus(res.status, besked, true), 'fejl');
        return;
      }
      const d = (await res.json()).data || {};
      const brugt = typeof d.usage === 'number' ? ` Brugt indtil nu: ${OR.prisTekst(d.usage) || '0 $'}.` : '';
      const graense = typeof d.limit_remaining === 'number' ? ` Tilbage: ${OR.prisTekst(d.limit_remaining) || '0 $'}.` : '';
      saetNoegleStatus(`Nøglen virker.${brugt}${graense}`, 'ok');
    } catch (e) {
      saetNoegleStatus('Kunne ikke få forbindelse til OpenRouter.', 'fejl');
    }
  }

  function saetNoegle(noegle) {
    tilstand.noegle = String(noegle || '').trim();
    if (tilstand.noegle) lager.gem('noegle', tilstand.noegle);
    else lager.slet('noegle');
    opdaterBanner();
  }

  // ════════════════════════════════════════════════════════════
  //  Hændelser
  // ════════════════════════════════════════════════════════════

  document.addEventListener('click', (e) => {
    const vaerktoej = e.target.closest('[data-vaerktoej]');
    if (vaerktoej) {
      e.preventDefault();
      vaelg(vaerktoej.dataset.vaerktoej, { rul: true });
      return;
    }
    const kodeKnap = e.target.closest('[data-kopier-kode]');
    if (kodeKnap) {
      const pre = kodeKnap.closest('.kodeblok').querySelector('pre');
      kopier(pre.textContent).then((ok) => {
        kodeKnap.textContent = ok ? 'Kopieret' : 'Kunne ikke kopiere';
        setTimeout(() => { kodeKnap.textContent = 'Kopiér'; }, 1600);
      });
    }
  });

  $('formular').addEventListener('submit', (e) => { e.preventDefault(); start(); });
  $('formular').addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); start(); }
  });

  function overrask() {
    if (!V.find(tilstand.valgt).tilfaeldig) vaelg('ide');
    udfyldFormular(V.tilfaeldigeVaerdier(tilstand.valgt));
    start();
  }
  $('overraskKnap').addEventListener('click', overrask);
  $('heroOverrask').addEventListener('click', () => {
    if (tilstand.arbejde) { visBesked('Vent, til AI\'en er færdig med at skrive.'); return; }
    vaelg('ide');
    overrask();
  });

  $('eksempler').addEventListener('click', (e) => {
    const knap = e.target.closest('[data-eksempel]');
    if (!knap) return;
    const v = V.find(tilstand.valgt);
    udfyldFormular(v.eksempler[Number(knap.dataset.eksempel)]);
    const foerste = v.felter.find((f) => f.skal);
    if (foerste) $(`f-${foerste.id}`).focus();
  });

  $('traad').addEventListener('click', async (e) => {
    const knap = e.target.closest('[data-handling]');
    if (!knap) return;
    const traad = tilstand.traade[tilstand.valgt];
    const handling = knap.dataset.handling;
    if (handling === 'indstillinger') { aabnIndstillinger(); return; }
    if (!traad) return;
    const besked = traad.beskeder[Number(knap.dataset.indeks)];

    if (handling === 'stop') {
      if (tilstand.arbejde) tilstand.arbejde.styring.abort();
    } else if (handling === 'kopier' && besked) {
      visBesked(await kopier(besked.content) ? 'Kopieret.' : 'Kunne ikke kopiere.');
    } else if (handling === 'gem') {
      gemIBank(traad);
      visTraad();
    } else if (handling === 'download' && besked) {
      download(filnavn(V.titelFra(besked.content, traad.opsummering)), besked.content + '\n');
    } else if (handling === 'igen') {
      if (tilstand.arbejde || !klarTilAtSende()) return;
      const sidste = traad.beskeder[traad.beskeder.length - 1];
      if (sidste && sidste.role === 'assistant') traad.beskeder.pop();
      send(traad);
    } else if (handling === 'proev') {
      if (tilstand.arbejde || !klarTilAtSende()) return;
      send(traad);
    } else if (handling === 'ret') {
      const sidste = traad.beskeder.pop();
      traad.fejl = null;
      gemTraade();
      visTraad();
      const felt = $('videreTekst');
      felt.value = sidste ? sidste.content : '';
      tilpasHoejde(felt);
      felt.focus();
    }
  });

  $('videre').addEventListener('submit', (e) => { e.preventDefault(); sendVidere($('videreTekst').value); });
  $('videreTekst').addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); sendVidere(e.target.value); }
  });
  $('videreTekst').addEventListener('input', (e) => tilpasHoejde(e.target));
  $('videreForslag').addEventListener('click', (e) => {
    const knap = e.target.closest('[data-forslag]');
    if (knap) sendVidere(knap.dataset.forslag);
  });
  $('nyKnap').addEventListener('click', () => {
    const traad = tilstand.traade[tilstand.valgt];
    if (tilstand.arbejde && tilstand.arbejde.traad === traad) tilstand.arbejde.styring.abort();
    delete tilstand.traade[tilstand.valgt];
    gemTraade();
    visTraad();
    opdaterMenu();
    rulTil($('vaerksted'));
    const foerste = document.querySelector('#felter input, #felter textarea, #felter select');
    if (foerste) foerste.focus({ preventScroll: true });
  });

  $('bankListe').addEventListener('click', (e) => {
    const knap = e.target.closest('[data-bank]');
    if (!knap) return;
    const post = tilstand.bank.find((p) => p.id === knap.dataset.id);
    if (!post) return;
    if (knap.dataset.bank === 'aabn') {
      if (tilstand.arbejde) { visBesked('Vent, til AI\'en er færdig med at skrive.'); return; }
      const vaerktoej = findesVaerktoej(post.vaerktoej) ? post.vaerktoej : 'chat';
      tilstand.traade[vaerktoej] = {
        id: nyId(), vaerktoej, opsummering: post.opsummering, oprettet: post.oprettet, gemt: post.id, fejl: null,
        beskeder: post.beskeder.map((b) => Object.assign({}, b)),
      };
      gemTraade();
      vaelg(vaerktoej);
      rulTil($('traad'));
    } else if (knap.dataset.bank === 'download') {
      download(filnavn(post.titel), bankSomMarkdown(post));
    } else if (knap.dataset.bank === 'slet') {
      if (!window.confirm(`Vil du slette "${post.titel}" fra idébanken?`)) return;
      tilstand.bank = tilstand.bank.filter((p) => p.id !== post.id);
      lager.gem('bank', tilstand.bank);
      for (const t of Object.values(tilstand.traade)) if (t.gemt === post.id) t.gemt = null;
      gemTraade();
      visBank();
      visTraad();
      opdaterMenu();
    }
  });
  $('bankSoeg').addEventListener('input', visBank);
  $('bankDownload').addEventListener('click', () => {
    if (!tilstand.bank.length) return;
    download('ideklods-idebank.md', tilstand.bank.map(bankSomMarkdown).join('\n\n<br>\n\n'));
  });

  $('bannerForm').addEventListener('submit', (e) => {
    e.preventDefault();
    const noegle = $('bannerNoegle').value.trim();
    if (!noegle) { $('bannerNoegle').focus(); return; }
    saetNoegle(noegle);
    $('bannerNoegle').value = '';
    visBesked('Nøglen er gemt.');
  });

  $('modelKnap').addEventListener('click', aabnIndstillinger);
  $('indstillingerKnap').addEventListener('click', aabnIndstillinger);
  $('modelValg').addEventListener('change', (e) => {
    if (e.target.name !== 'model') return;
    tilstand.indstillinger.model = e.target.value;
    $('andenModel').value = '';
    gemIndstillinger();
    visModelPris();
  });
  $('andenModel').addEventListener('change', (e) => {
    const id = e.target.value.trim();
    if (!id) return;
    tilstand.indstillinger.model = id;
    for (const r of document.querySelectorAll('#modelValg input')) r.checked = r.value === id;
    gemIndstillinger();
    visModelPris();
  });
  $('sprogValg').addEventListener('change', (e) => {
    tilstand.indstillinger.sprog = e.target.value;
    gemIndstillinger();
  });
  $('fantasi').addEventListener('input', (e) => {
    tilstand.indstillinger.fantasi = Number(e.target.value);
    $('fantasiTekst').textContent = fantasiNavn(tilstand.indstillinger.fantasi);
    gemIndstillinger();
  });
  $('noegle').addEventListener('change', (e) => { saetNoegle(e.target.value); visNoegleFelt(); });
  $('tjekNoegle').addEventListener('click', () => { saetNoegle($('noegle').value); tjekNoegle(); });
  $('glemNoegle').addEventListener('click', () => {
    saetNoegle('');
    visNoegleFelt();
    visBesked('Nøglen er glemt.');
  });
  $('indstillinger').addEventListener('close', () => {
    if (!direkte()) return;
    const noegle = $('noegle').value.trim();
    if (noegle !== tilstand.noegle) saetNoegle(noegle);
  });
  // Luk dialogen, når man klikker uden for den
  $('indstillinger').addEventListener('click', (e) => { if (e.target === e.currentTarget) e.currentTarget.close(); });

  // ════════════════════════════════════════════════════════════
  //  Start
  // ════════════════════════════════════════════════════════════

  /** Spørger server.js, om den har en nøgle. Uden server (fx en fil eller GitHub Pages) bruger siden din egen nøgle. */
  async function tjekServer() {
    if (location.protocol === 'file:') return;
    try {
      const res = await fetch('api/status', { cache: 'no-store' });
      if (!res.ok) return;
      const data = await res.json();
      if (!data || data.app !== 'ideklods') return;
      tilstand.server = true;
      tilstand.serverNoegle = !!data.noegle;
      tilstand.serverModel = typeof data.model === 'string' && data.model ? data.model : null;
    } catch (e) { /* ingen server: brug din egen nøgle */ }
  }

  visVaerktoejer();
  vaelg(tilstand.valgt);
  visBank();
  opdaterStatus();
  tjekServer().then(() => {
    tilstand.serverKendt = true;
    if (tilstand.serverNoegle) {
      $('noegleInfo').textContent = 'Siden bruger en OpenRouter-nøgle, der ligger på serveren. Din browser ser den aldrig, og du skal ikke selv skrive en nøgle.';
    }
    opdaterBanner();
  });
})();
