/*
 * Idéklods – Markdown → sikker HTML, med farvelagt Luau-kode.
 *
 * AI'ens svar er tekst udefra, så alt bliver escapet, før der kommer HTML på.
 * Kun det, svarene bruger, er med: overskrifter, lister, tabeller, citater,
 * kodeblokke, fed, kursiv, overstreget, `kode` og https-links.
 *
 * Filen bruges både i browseren (window.Markdown) og i testene (require).
 */
(function (rod, fabrik) {
  'use strict';
  const api = fabrik();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else rod.Markdown = api;
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  const escapeHtml = (s) => String(s).replace(/[&<>"']/g, (c) => ESC[c]);

  // ── Luau ──────────────────────────────────────────────────────────

  const NOEGLEORD = new Set(('and break continue do else elseif end export false for function if in local nil not or ' +
    'repeat return then true type typeof until while').split(' '));
  const INDBYGGET = new Set(('game workspace script Instance Vector3 Vector2 CFrame Color3 BrickColor UDim UDim2 Enum ' +
    'TweenInfo Ray RaycastParams NumberSequence ColorSequence NumberRange Region3 Random DateTime task math string ' +
    'table os coroutine buffer bit32 utf8 debug print warn error assert pcall xpcall require pairs ipairs next select ' +
    'tostring tonumber setmetatable getmetatable rawget rawset rawequal unpack tick time self').split(' '));

  const LUAU = /(--\[(=*)\[[\s\S]*?\]\2\]|--[^\n]*)|("(?:\\[\s\S]|[^"\\\n])*"?|'(?:\\[\s\S]|[^'\\\n])*'?|`(?:\\[\s\S]|[^`\\])*`?|\[(=*)\[[\s\S]*?\]\4\])|(\b(?:0[xX][\da-fA-F_]+|0[bB][01_]+|\d[\d_]*(?:\.[\d_]*)?(?:[eE][+-]?\d+)?)\b)|([A-Za-z_]\w*)(\s*(?=\())?/g;

  /** Farvelægger Luau-kode. Giver HTML tilbage, hvor alt er escapet. */
  function farvLuau(kode) {
    let ud = '';
    let sidst = 0;
    LUAU.lastIndex = 0;
    let m;
    while ((m = LUAU.exec(kode)) !== null) {
      ud += escapeHtml(kode.slice(sidst, m.index));
      sidst = LUAU.lastIndex;
      if (m[1] !== undefined) ud += `<span class="t-kommentar">${escapeHtml(m[1])}</span>`;
      else if (m[3] !== undefined) ud += `<span class="t-tekst">${escapeHtml(m[3])}</span>`;
      else if (m[5] !== undefined) ud += `<span class="t-tal">${escapeHtml(m[5])}</span>`;
      else {
        const ord = m[6];
        const efter = m[7] || '';
        const foer = kode[m.index - 1];
        let klasse = null;
        if (NOEGLEORD.has(ord)) klasse = 't-noegleord';
        else if (foer !== '.' && foer !== ':' && INDBYGGET.has(ord)) klasse = 't-indbygget';
        else if (efter || foer === ':') klasse = 't-funktion';
        ud += (klasse ? `<span class="${klasse}">${escapeHtml(ord)}</span>` : escapeHtml(ord)) + escapeHtml(efter);
      }
      if (m[0] === '') LUAU.lastIndex++; // for en sikkerheds skyld
    }
    return ud + escapeHtml(kode.slice(sidst));
  }

  const ER_LUAU = /^(lua|luau|rbxlua|roblox)$/i;

  function kodeblok(kode, sprog) {
    const navn = sprog ? escapeHtml(sprog.toLowerCase()) : 'tekst';
    const indhold = ER_LUAU.test(sprog || '') ? farvLuau(kode) : escapeHtml(kode);
    return `<div class="kodeblok"><div class="kodeblok-top"><span>${ER_LUAU.test(sprog || '') ? 'luau' : navn}</span>` +
      '<button type="button" class="kopier-kode" data-kopier-kode>Kopiér</button></div>' +
      `<pre><code>${indhold}</code></pre></div>`;
  }

  // ── Tekst inde i en linje ─────────────────────────────────────────

  function link(url, tekst) {
    // Kun https-links. Alt andet vises som almindelig tekst.
    if (!/^https:\/\/[^\s"'<>]+$/i.test(url)) return tekst;
    return `<a href="${url}" target="_blank" rel="noopener noreferrer">${tekst}</a>`;
  }

  function inline(raa) {
    let ud = '';
    for (const del of String(raa).split(/(`[^`\n]+`)/)) {
      if (/^`[^`\n]+`$/.test(del)) {
        ud += `<code>${escapeHtml(del.slice(1, -1))}</code>`;
        continue;
      }
      const gemte = [];
      const gem = (html) => `\u0000${gemte.push(html) - 1}\u0000`;
      let t = escapeHtml(del.replace(/\u0000/g, ''));
      t = t.replace(/\[([^\]\n]+)\]\((https:\/\/[^)\s]+)\)/g, (m, tekst, url) => gem(link(url, tekst)));
      t = t.replace(/(^|[\s(])(https:\/\/[^\s<)\u0000]+[^\s<).,;:!?\u0000])/g, (m, foer, url) => foer + gem(link(url, url)));
      t = t.replace(/\*\*(?=\S)([^*]+?)\*\*/g, '<strong>$1</strong>');
      t = t.replace(/__(?=\S)([^_]+?)__/g, '<strong>$1</strong>');
      t = t.replace(/(^|[^*\w])\*(?=[^*\s])([^*]*?[^*\s])\*(?![\w*])/g, '$1<em>$2</em>');
      t = t.replace(/(^|[^_\w])_(?=[^_\s])([^_]*?[^_\s])_(?![\w_])/g, '$1<em>$2</em>');
      t = t.replace(/~~(?=\S)([^~]+?)~~/g, '<del>$1</del>');
      t = t.replace(/\u0000(\d+)\u0000/g, (m, i) => gemte[Number(i)]);
      ud += t;
    }
    return ud;
  }

  // ── Blokke ────────────────────────────────────────────────────────

  const HEGN = /^\s{0,3}(```+|~~~+)\s*([\w+#.-]*)/;
  const OVERSKRIFT = /^\s{0,3}(#{1,6})\s+(.*?)\s*#*\s*$/;
  const STREG = /^\s{0,3}([-*_])(\s*\1){2,}\s*$/;
  const LISTEPUNKT = /^(\s*)([-*+•]|\d{1,4}[.)])\s+(.*)$/;
  const CITAT = /^\s{0,3}>\s?(.*)$/;
  const TABELRAEKKE = /^\s*\|.*\|\s*$/;
  const TABELSKEL = /^\s*\|?(\s*:?-{2,}:?\s*\|)+\s*:?-{0,}:?\s*\|?\s*$/;

  const starterBlok = (l) => HEGN.test(l) || OVERSKRIFT.test(l) || STREG.test(l) || LISTEPUNKT.test(l) || CITAT.test(l) || TABELRAEKKE.test(l);

  function celler(linje) {
    return linje.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map((c) => c.trim());
  }

  function liste(punkter) {
    let html = '';
    const stak = [];
    for (const p of punkter) {
      while (stak.length && p.indent < stak[stak.length - 1].indent) html += `</li></${stak.pop().tag}>`;
      const top = stak[stak.length - 1];
      if (!top || p.indent > top.indent) {
        const tag = p.nummer !== null ? 'ol' : 'ul';
        html += `<${tag}${tag === 'ol' && p.nummer !== 1 ? ` start="${p.nummer}"` : ''}>`;
        stak.push({ indent: p.indent, tag });
      } else {
        html += '</li>';
      }
      html += `<li>${inline(p.tekst)}`;
    }
    while (stak.length) html += `</li></${stak.pop().tag}>`;
    return html;
  }

  /** Markdown → HTML. En kodeblok, der ikke er lukket endnu (mens svaret bliver skrevet), vises alligevel som kode. */
  function markdown(kilde) {
    const linjer = String(kilde || '').replace(/\r\n?/g, '\n').split('\n');
    let html = '';
    let i = 0;
    while (i < linjer.length) {
      const l = linjer[i];

      const hegn = l.match(HEGN);
      if (hegn) {
        const lukker = new RegExp(`^\\s{0,3}${hegn[1][0] === '`' ? '`' : '~'}{${hegn[1].length},}\\s*$`);
        const kode = [];
        i++;
        while (i < linjer.length && !lukker.test(linjer[i])) kode.push(linjer[i++]);
        i++; // spring den lukkende linje over
        html += kodeblok(kode.join('\n'), hegn[2]);
        continue;
      }

      if (!l.trim()) { i++; continue; }

      const overskrift = l.match(OVERSKRIFT);
      if (overskrift) {
        const niveau = Math.min(overskrift[1].length + 1, 5); // # bliver til h2 – siden har selv h1
        html += `<h${niveau}>${inline(overskrift[2])}</h${niveau}>`;
        i++;
        continue;
      }

      if (STREG.test(l)) { html += '<hr>'; i++; continue; }

      if (TABELRAEKKE.test(l) && i + 1 < linjer.length && TABELSKEL.test(linjer[i + 1])) {
        const hoved = celler(l);
        const justering = celler(linjer[i + 1]).map((c) => (/^:-+:$/.test(c) ? 'center' : /-+:$/.test(c) ? 'right' : ''));
        const stil = (k) => (justering[k] ? ` style="text-align:${justering[k]}"` : '');
        i += 2;
        let krop = '';
        while (i < linjer.length && TABELRAEKKE.test(linjer[i])) {
          const c = celler(linjer[i++]);
          krop += '<tr>' + hoved.map((_, k) => `<td${stil(k)}>${inline(c[k] || '')}</td>`).join('') + '</tr>';
        }
        html += `<div class="tabel"><table><thead><tr>${hoved.map((h, k) => `<th${stil(k)}>${inline(h)}</th>`).join('')}</tr></thead><tbody>${krop}</tbody></table></div>`;
        continue;
      }

      if (CITAT.test(l)) {
        const citat = [];
        while (i < linjer.length && CITAT.test(linjer[i])) citat.push(linjer[i++].match(CITAT)[1]);
        html += `<blockquote>${markdown(citat.join('\n'))}</blockquote>`;
        continue;
      }

      if (LISTEPUNKT.test(l)) {
        const punkter = [];
        const foerste = l.match(LISTEPUNKT);
        const grund = foerste[1].length;
        const nummereret = /^\d/.test(foerste[2]);
        // En ny slags liste på samme niveau (fx tal efter punkter) starter en ny liste
        const andenSlags = (linje) => {
          const p = linje.match(LISTEPUNKT);
          return p && p[1].length <= grund && /^\d/.test(p[2]) !== nummereret;
        };
        while (i < linjer.length) {
          const p = linjer[i].match(LISTEPUNKT);
          if (p && punkter.length && andenSlags(linjer[i])) break;
          if (p) {
            const n = /^\d/.test(p[2]) ? parseInt(p[2], 10) : null;
            punkter.push({ indent: p[1].replace(/\t/g, '    ').length, nummer: n, tekst: p[3] });
            i++;
          } else if (linjer[i].trim() && !starterBlok(linjer[i]) && punkter.length) {
            // En linje, der fortsætter det forrige punkt
            punkter[punkter.length - 1].tekst += ' ' + linjer[i].trim();
            i++;
          } else if (!linjer[i].trim()) {
            // Tomme linjer mellem punkterne: fortsæt listen, hvis der kommer flere punkter
            let j = i;
            while (j < linjer.length && !linjer[j].trim()) j++;
            if (j < linjer.length && LISTEPUNKT.test(linjer[j]) && !andenSlags(linjer[j])) i = j;
            else break;
          } else break;
        }
        html += liste(punkter);
        continue;
      }

      // Et afsnit: linjer indtil en tom linje eller en ny slags blok
      const afsnit = [l.trim()];
      i++;
      while (i < linjer.length && linjer[i].trim() && !starterBlok(linjer[i])) afsnit.push(linjer[i++].trim());
      html += `<p>${afsnit.map(inline).join('<br>')}</p>`;
    }
    return html;
  }

  /** Den rene tekst fra Markdown, fx til en forhåndsvisning. */
  function renTekst(kilde) {
    return String(kilde || '')
      .replace(/```[\s\S]*?(```|$)/g, ' ')
      .replace(/^#{1,6}\s+/gm, '')
      .replace(/[*_`~>|#]/g, '')
      .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
      .replace(/\s+/g, ' ')
      .trim();
  }

  return { markdown, inline, farvLuau, escapeHtml, renTekst };
});
