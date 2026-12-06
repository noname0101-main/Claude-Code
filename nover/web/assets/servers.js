// Live server list and map for the NOVER website.
//
// Reads GET /v1/public/servers from the API named in data-api: only what an
// administrator registered (country, city, location) and whether each
// server is up. Nothing is guessed: a server without a location is listed
// but not placed on the map. API text is only ever set as textContent.
(function () {
  "use strict";

  var root = document.querySelector("[data-servers]");
  if (!root) return;

  var api = (root.getAttribute("data-api") || "").replace(/\/+$/, "");
  var map = root.querySelector("[data-map]");
  var list = root.querySelector("[data-list]");
  var summary = root.querySelector("[data-summary]");
  var message = root.querySelector("[data-message]");

  // The map image is equirectangular: longitude -180..180 across the width,
  // latitude 84..-58 down the height (see brand/map/generate.py).
  function place(lat, lon) {
    return { x: ((lon + 180) / 360) * 100, y: ((84 - lat) / 142) * 100 };
  }

  var regionNames = null;
  try {
    regionNames = new Intl.DisplayNames(["da"], { type: "region" });
  } catch (e) {
    regionNames = null;
  }
  function countryName(s) {
    if (regionNames && /^[A-Z]{2}$/.test(s.country_code || "")) {
      try {
        return regionNames.of(s.country_code);
      } catch (e) {
        /* fall back to the registered name */
      }
    }
    return s.country || s.country_code || "";
  }

  var STATUS = {
    online: { label: "Online", cls: "is-online" },
    maintenance: { label: "Vedligeholdelse", cls: "is-maintenance" },
    offline: { label: "Offline", cls: "is-offline" }
  };
  function statusOf(s) {
    return STATUS[s.status] || STATUS.offline;
  }

  function el(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text != null) n.textContent = text;
    return n;
  }

  function showMessage(text) {
    message.textContent = text;
    message.hidden = false;
  }

  function plural(n, one, many) {
    return n + " " + (n === 1 ? one : many);
  }

  function render(servers) {
    list.textContent = "";
    map.textContent = "";
    if (!servers.length) {
      summary.textContent = "";
      showMessage("Der er ingen servere i drift lige nu.");
      return;
    }
    message.hidden = true;

    var countries = {};
    var online = 0;
    servers.forEach(function (s) {
      countries[s.country_code] = true;
      if (s.status === "online") online++;
    });
    summary.textContent = "";
    var dot = el("span", "dot " + (online ? "dot-success" : ""));
    summary.appendChild(dot);
    summary.appendChild(
      el("span", null,
        plural(servers.length, "server", "servere") + " i " +
        plural(Object.keys(countries).length, "land", "lande") + " · " +
        online + " online lige nu")
    );

    // One marker per place; a place with several servers is online if any is.
    var places = {};
    servers.forEach(function (s) {
      if (typeof s.latitude !== "number" || typeof s.longitude !== "number") return;
      var key = s.latitude.toFixed(3) + "," + s.longitude.toFixed(3);
      var p = places[key] || (places[key] = { lat: s.latitude, lon: s.longitude, city: s.city, status: "offline" });
      if (s.status === "online" || (s.status === "maintenance" && p.status === "offline")) p.status = s.status;
    });
    Object.keys(places).forEach(function (key) {
      var p = places[key];
      var pos = place(p.lat, p.lon);
      var m = el("span", "marker " + statusOf(p).cls);
      m.style.left = pos.x.toFixed(3) + "%";
      m.style.top = pos.y.toFixed(3) + "%";
      m.appendChild(el("span", "marker-label", p.city));
      map.appendChild(m);
    });

    servers.forEach(function (s) {
      var st = statusOf(s);
      var li = el("li", "server");
      li.appendChild(el("span", "cc", s.country_code));
      var text = el("div");
      text.appendChild(el("div", "server-name", s.city));
      text.appendChild(el("div", "server-country", countryName(s)));
      li.appendChild(text);
      var badge = el("span", "status " + st.cls);
      badge.appendChild(el("span", "dot"));
      badge.appendChild(document.createTextNode(st.label));
      li.appendChild(badge);
      list.appendChild(li);
    });
  }

  function load() {
    var ctrl = typeof AbortController === "function" ? new AbortController() : null;
    var timer = ctrl ? setTimeout(function () { ctrl.abort(); }, 10000) : null;
    fetch(api + "/v1/public/servers", {
      credentials: "omit",
      referrerPolicy: "no-referrer",
      signal: ctrl ? ctrl.signal : undefined
    })
      .then(function (r) {
        if (!r.ok) throw new Error("HTTP " + r.status);
        return r.json();
      })
      .then(function (body) {
        if (!body || !Array.isArray(body.servers)) throw new Error("bad answer");
        render(body.servers);
      })
      .catch(function () {
        if (!list.children.length) {
          summary.textContent = "";
          showMessage("Serverlisten kunne ikke hentes lige nu. Prøv igen om lidt.");
        }
      })
      .then(function () {
        if (timer) clearTimeout(timer);
      });
  }

  load();
  // Keep the status current while the page is open and visible.
  setInterval(function () {
    if (!document.hidden) load();
  }, 60000);
})();
