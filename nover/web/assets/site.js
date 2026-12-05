// Shows the website's price and sign-up text that matches the API's
// settings, read from GET /v1/public/info on the API named in the body's
// data-api. Elements with data-access="free" are shown only while the API
// says accounts can connect for free; data-access="closed" is the default,
// shown when it says otherwise or cannot be reached.
(function () {
  "use strict";

  var api = (document.body.getAttribute("data-api") || "").replace(/\/+$/, "");
  var free = document.querySelectorAll('[data-access="free"]');
  var closed = document.querySelectorAll('[data-access="closed"]');
  if (!api || (!free.length && !closed.length) || !window.fetch) return;

  function show(list, on) {
    for (var i = 0; i < list.length; i++) list[i].hidden = !on;
  }

  var ctl = window.AbortController ? new AbortController() : null;
  var timer = ctl ? setTimeout(function () { ctl.abort(); }, 8000) : null;
  fetch(api + "/v1/public/info", {
    credentials: "omit",
    referrerPolicy: "no-referrer",
    signal: ctl ? ctl.signal : undefined,
  })
    .then(function (res) {
      if (!res.ok) throw new Error("HTTP " + res.status);
      return res.json();
    })
    .then(function (info) {
      var isFree = !!info && info.free_access === true;
      show(free, isFree);
      show(closed, !isFree);
    })
    .catch(function () {
      // Keep the default text: it is true whatever the setting is.
    })
    .then(function () {
      if (timer) clearTimeout(timer);
    });
})();
