// Shows the website text that matches the API's settings. GET
// /v1/public/info (on the API named in the body's data-api) says whether
// customers can buy a subscription (sales_open) and whether accounts can
// connect for free (free_access). The page is then in one of these states:
//
//   sale       customers can buy
//   sale-free  customers can buy, and accounts can also connect for free
//   free       accounts connect for free; nothing is for sale
//   closed     neither
//   unknown    the API could not be reached (the default, also without
//              JavaScript)
//
// An element with data-access="a b" is shown only in the states it lists.
// In the sale states the plans and prices come from GET /v1/public/plans
// and replace the contents of [data-plans].
(function () {
  "use strict";

  var api = (document.body.getAttribute("data-api") || "").replace(/\/+$/, "");
  var tagged = document.querySelectorAll("[data-access]");
  if (!api || !tagged.length || !window.fetch) return;

  function show(state) {
    for (var i = 0; i < tagged.length; i++) {
      var states = (tagged[i].getAttribute("data-access") || "").split(/\s+/);
      tagged[i].hidden = states.indexOf(state) < 0;
    }
  }

  function get(path) {
    var ctl = window.AbortController ? new AbortController() : null;
    var timer = ctl ? setTimeout(function () { ctl.abort(); }, 8000) : null;
    return fetch(api + path, {
      credentials: "omit",
      referrerPolicy: "no-referrer",
      signal: ctl ? ctl.signal : undefined,
    }).then(function (res) {
      if (timer) clearTimeout(timer);
      if (!res.ok) throw new Error("HTTP " + res.status);
      return res.json();
    });
  }

  // kroner formats an amount in øre the Danish way: "49 kr.", "37,50 kr.".
  function kroner(minor) {
    var whole = minor % 100 === 0;
    return (minor / 100).toLocaleString("da-DK", {
      minimumFractionDigits: whole ? 0 : 2,
      maximumFractionDigits: whole ? 0 : 2,
    }) + " kr.";
  }

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text) e.textContent = text;
    return e;
  }

  function planCard(p) {
    var card = el("article", "plan");
    card.appendChild(el("h3", "", p.name));
    var price = el("p", "plan-price");
    price.appendChild(el("strong", "", kroner(p.price_minor)));
    price.appendChild(el("span", "", p.interval === "year" ? " om året" : " om måneden"));
    card.appendChild(price);
    card.appendChild(el("p", "plan-sub", p.interval === "year"
      ? "Svarer til ca. " + kroner(Math.round(p.monthly_minor / 100) * 100) + " om måneden. Fornyes hvert år."
      : "Fornyes hver måned."));
    var list = el("ul", "plan-list");
    list.appendChild(el("li", "", "Op til " + p.max_devices + (p.max_devices === 1 ? " enhed" : " enheder")));
    list.appendChild(el("li", "", "Alle servere"));
    list.appendChild(el("li", "", "Opsig når som helst; det løber perioden ud"));
    card.appendChild(list);
    var buy = el("a", "btn btn-primary", "Køb");
    buy.href = api + "/konto/koeb/" + encodeURIComponent(p.id);
    card.appendChild(buy);
    return card;
  }

  function showPlans(data) {
    var box = document.querySelector("[data-plans]");
    var plans = (data && data.plans) || [];
    var testNote = document.querySelector("[data-testmode]");
    if (testNote) testNote.hidden = !(data && data.test_mode);
    if (!box || !plans.length) return;
    while (box.firstChild) box.removeChild(box.firstChild);
    for (var i = 0; i < plans.length; i++) {
      var p = plans[i];
      if (typeof p.id !== "string" || typeof p.price_minor !== "number") continue;
      box.appendChild(planCard(p));
    }
  }

  get("/v1/public/info")
    .then(function (info) {
      var sale = !!info && info.sales_open === true;
      var free = !!info && info.free_access === true;
      show(sale ? (free ? "sale-free" : "sale") : free ? "free" : "closed");
      if (sale) return get("/v1/public/plans").then(showPlans);
    })
    .catch(function () {
      // Keep what is showing: the "unknown" text is true whatever the
      // settings are, and a sale block keeps its link to the account page.
    });
})();
