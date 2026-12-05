package api

// The customer panel ("Min konto"), in Danish, at /konto/ on the API's
// address: server-rendered HTML without JavaScript, sessions in an
// HttpOnly cookie, a CSRF token on every form and a strict
// Content-Security-Policy. Buying goes through Stripe Checkout, managing a
// paid subscription through Stripe's customer portal.

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"embed"
	"encoding/base64"
	"errors"
	"fmt"
	"html/template"
	"io/fs"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

//go:embed web/templates/*.html
var webTemplateFS embed.FS

//go:embed web/static
var webStaticFS embed.FS

const (
	webSessionTTL  = 30 * 24 * time.Hour
	webSessionIdle = 7 * 24 * time.Hour
)

type webUI struct {
	s     *Server
	pages map[string]*template.Template
}

func newWebUI(s *Server) *webUI {
	u := &webUI{s: s, pages: map[string]*template.Template{}}
	names, err := fs.Glob(webTemplateFS, "web/templates/*.html")
	if err != nil {
		panic(err)
	}
	for _, n := range names {
		base := strings.TrimSuffix(strings.TrimPrefix(n, "web/templates/"), ".html")
		if base == "layout" {
			continue
		}
		t := template.Must(template.New("layout.html").Funcs(webFuncs).ParseFS(webTemplateFS, "web/templates/layout.html", n))
		u.pages[base] = t
	}
	return u
}

func (u *webUI) routes(m *http.ServeMux) {
	static, _ := fs.Sub(webStaticFS, "web/static")
	files := http.StripPrefix("/konto/static/", http.FileServerFS(static))
	m.HandleFunc("GET /konto/static/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "public, max-age=3600")
		files.ServeHTTP(w, r)
	})
	m.HandleFunc("GET /konto", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/konto/", http.StatusMovedPermanently)
	})
	m.HandleFunc("GET /konto/{$}", u.authed(u.overview))
	m.HandleFunc("GET /konto/log-ind", u.public(u.loginPage))
	m.HandleFunc("POST /konto/log-ind", u.public(u.loginSubmit))
	m.HandleFunc("GET /konto/opret", u.public(u.signupPage))
	m.HandleFunc("POST /konto/opret", u.public(u.signupSubmit))
	m.HandleFunc("GET /konto/glemt", u.public(u.forgotPage))
	m.HandleFunc("POST /konto/glemt", u.public(u.forgotSubmit))
	m.HandleFunc("POST /konto/nulstil", u.public(u.resetSubmit))
	m.HandleFunc("GET /konto/vilkaar", u.public(u.terms))
	m.HandleFunc("POST /konto/log-ud", u.authed(u.logout))

	m.HandleFunc("GET /konto/koeb/{plan}", u.authed(u.buyPage))
	m.HandleFunc("POST /konto/koeb/{plan}", u.authed(u.buySubmit))
	m.HandleFunc("GET /konto/betalt", u.authed(u.paid))
	m.HandleFunc("POST /konto/betaling", u.authed(u.portal))
	m.HandleFunc("POST /konto/kode", u.authed(u.redeem))

	m.HandleFunc("GET /konto/enheder", u.authed(u.devices))
	m.HandleFunc("POST /konto/enheder/{id}/navn", u.authed(u.renameDevice))
	m.HandleFunc("POST /konto/enheder/{id}/slet", u.authed(u.deleteDevice))

	m.HandleFunc("GET /konto/indstillinger", u.authed(u.settingsPage))
	m.HandleFunc("POST /konto/bekraeft/send", u.authed(u.verifySend))
	m.HandleFunc("POST /konto/bekraeft", u.authed(u.verifyConfirm))
	m.HandleFunc("POST /konto/adgangskode", u.authed(u.changePassword))
	m.HandleFunc("POST /konto/log-ud-overalt", u.authed(u.signOutEverywhere))
	m.HandleFunc("GET /konto/data", u.authed(u.export))
	m.HandleFunc("POST /konto/slet", u.authed(u.deleteAccount))
}

// headers sets the panel's response headers. form-action allows Stripe's
// two hosts because the buy and payment forms redirect there.
func webHeaders(w http.ResponseWriter) {
	h := w.Header()
	h.Set("Content-Security-Policy", "default-src 'none'; style-src 'self'; img-src 'self'; "+
		"form-action 'self' https://checkout.stripe.com https://billing.stripe.com; frame-ancestors 'none'; base-uri 'none'")
	// same-origin (not no-referrer): with no-referrer browsers send
	// "Origin: null" on form posts, which sameOrigin refuses.
	h.Set("Referrer-Policy", "same-origin")
}

// secureCookie: the session cookie is Secure (with the __Host- prefix)
// whenever the panel is served over HTTPS.
func (u *webUI) secureCookie() bool { return strings.HasPrefix(u.s.cfg.PublicURL, "https://") }

func (u *webUI) cookieName() string {
	if u.secureCookie() {
		return "__Host-nover_konto"
	}
	return "nover_konto"
}

func (u *webUI) setCookie(w http.ResponseWriter, value string, maxAge int) {
	// Lax, not Strict: the browser must send it when Stripe sends the
	// customer back after paying (a top-level navigation from another
	// site). Forms are protected by the CSRF token and the origin check.
	http.SetCookie(w, &http.Cookie{Name: u.cookieName(), Value: value, Path: "/", HttpOnly: true,
		Secure: u.secureCookie(), SameSite: http.SameSiteLaxMode, MaxAge: maxAge})
}

func webCSRF(sessionToken string) string {
	m := hmac.New(sha256.New, []byte(sessionToken))
	m.Write([]byte("nover-konto-csrf"))
	return base64.RawURLEncoding.EncodeToString(m.Sum(nil))
}

// sameOrigin rejects cross-site form posts when the browser tells us the
// origin (all current browsers do).
func sameOrigin(r *http.Request) bool {
	o := r.Header.Get("Origin")
	if o == "" {
		site := r.Header.Get("Sec-Fetch-Site")
		return site == "" || site == "same-origin"
	}
	p, err := url.Parse(o)
	return err == nil && p.Host == r.Host
}

// wctx is a signed-in customer.
type wctx struct {
	user    store.User
	session store.Session
	csrf    string
}

func (u *webUI) public(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		webHeaders(w)
		if r.Method == http.MethodPost && !sameOrigin(r) {
			u.message(w, r, nil, http.StatusForbidden, "Forespørgslen blev afvist", "Formularen blev sendt fra en anden side end vores, så vi har ikke gjort noget.")
			return
		}
		next(w, r)
	}
}

func (u *webUI) authed(next func(http.ResponseWriter, *http.Request, *wctx)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		webHeaders(w)
		c, err := r.Cookie(u.cookieName())
		if err != nil || !secret.ValidTokenFormat(c.Value, secret.WebPrefix) {
			u.toLogin(w, r)
			return
		}
		sess, usr, err := u.s.st.SessionByToken(r.Context(), secret.HashToken(c.Value), "web", webSessionIdle)
		if errors.Is(err, store.ErrNotFound) {
			u.setCookie(w, "", -1)
			u.toLogin(w, r)
			return
		}
		if err != nil {
			u.fail(w, r, err)
			return
		}
		a := &wctx{user: usr, session: sess, csrf: webCSRF(c.Value)}
		if r.Method == http.MethodPost {
			if !sameOrigin(r) || !hmac.Equal([]byte(r.PostFormValue("csrf")), []byte(a.csrf)) {
				u.message(w, r, a, http.StatusForbidden, "Formularen er udløbet", "Gå tilbage, genindlæs siden og prøv igen. Der er ikke ændret noget.")
				return
			}
		}
		next(w, r, a)
	}
}

func (u *webUI) toLogin(w http.ResponseWriter, r *http.Request) {
	target := "/konto/log-ind"
	if r.Method == http.MethodGet && r.URL.Path != "/konto/" {
		target += "?videre=" + url.QueryEscape(r.URL.RequestURI())
	}
	http.Redirect(w, r, target, http.StatusSeeOther)
}

// safeNext returns a local /konto/ path to continue to after signing in.
func safeNext(p string) string {
	if !strings.HasPrefix(p, "/konto/") || strings.HasPrefix(p, "//") || strings.ContainsAny(p, "\\\r\n") ||
		strings.HasPrefix(p, "/konto/log-") {
		return "/konto/"
	}
	return p
}

// signIn starts a panel session and sets its cookie.
func (u *webUI) signIn(ctx context.Context, w http.ResponseWriter, userID string) error {
	tok, hash, err := secret.NewToken(secret.WebPrefix)
	if err != nil {
		return err
	}
	if _, err := u.s.st.CreateSession(ctx, userID, "web", "Min konto (browser)", hash, time.Now().Add(webSessionTTL)); err != nil {
		return err
	}
	u.setCookie(w, tok, int(webSessionTTL.Seconds()))
	return nil
}

// ------------------------------------------------------------- rendering

type webPage struct {
	Title    string
	Nav      string
	User     *store.User
	CSRF     string
	Flash    string
	Error    string
	Seller   store.Settings
	Website  string
	TestMode bool
	Data     map[string]any
}

var webFlashes = map[string]string{
	"betalt":        "Tak for dit køb. Dit abonnement er aktivt.",
	"betalt-snart":  "Tak for dit køb. Betalingen er modtaget af Stripe; dit abonnement vises her om et øjeblik. Genindlæs siden, hvis det ikke er kommet.",
	"afbrudt":       "Købet blev afbrudt. Der er ikke trukket noget.",
	"kode":          "Koden er indløst.",
	"gemt":          "Gemt.",
	"slettet":       "Enheden er fjernet. Den kan ikke længere forbinde.",
	"bekraeftet":    "Din e-mailadresse er bekræftet.",
	"sendt":         "Vi har sendt en kode til din e-mail. Den gælder i 30 minutter.",
	"adgangskode":   "Din adgangskode er ændret. Du er logget ud alle andre steder.",
	"logget-ud":     "Du er logget ud alle andre steder.",
	"konto-slettet": "Din konto og alle dine data er slettet.",
	"nulstillet":    "Din adgangskode er ændret. Log ind med den nye.",
	"ude":           "Du er logget ud.",
}

var webTitles = map[string]string{
	"login": "Log ind", "signup": "Opret konto", "forgot": "Glemt adgangskode", "reset": "Ny adgangskode",
	"overview": "Min konto", "buy": "Køb abonnement", "devices": "Enheder", "settings": "Indstillinger",
	"terms": "Handelsbetingelser", "message": "NOVER",
}

func (u *webUI) render(w http.ResponseWriter, r *http.Request, status int, name string, a *wctx, errMsg string, data map[string]any) {
	set, err := u.s.settings(r.Context())
	if err != nil {
		u.fail(w, r, err)
		return
	}
	p := webPage{Title: webTitles[name], Nav: name, Flash: webFlashes[r.URL.Query().Get("ok")], Error: errMsg,
		Seller: set, Website: u.s.cfg.WebsiteURL, TestMode: u.s.cfg.Stripe != nil && u.s.cfg.Stripe.TestMode(), Data: data}
	if a != nil {
		p.User, p.CSRF = &a.user, a.csrf
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(status)
	if err := u.pages[name].ExecuteTemplate(w, "layout.html", p); err != nil {
		u.s.log.Error("konto render", "page", name, "err", err)
	}
}

// message renders a short page with one sentence and a way back, for the
// errors a person can reach by following an old link or a stale form.
func (u *webUI) message(w http.ResponseWriter, r *http.Request, a *wctx, status int, heading, text string) {
	back, label := "/konto/", "Til Min konto"
	if a == nil {
		back, label = "/konto/log-ind", "Til log ind"
	}
	u.render(w, r, status, "message", a, "", map[string]any{"Heading": heading, "Text": text, "Back": back, "BackLabel": label})
}

func (u *webUI) fail(w http.ResponseWriter, r *http.Request, err error) {
	if errors.Is(err, context.Canceled) {
		return
	}
	u.s.log.Error("konto request failed", "route", r.Pattern, "err", err)
	http.Error(w, "Noget gik galt hos os. Prøv igen om lidt.", http.StatusInternalServerError)
}

func webRedirect(w http.ResponseWriter, r *http.Request, path, ok string) {
	if ok != "" {
		sep := "?"
		if strings.Contains(path, "?") {
			sep = "&"
		}
		path += sep + "ok=" + ok
	}
	http.Redirect(w, r, path, http.StatusSeeOther)
}

func waitText(d time.Duration) string {
	if d < time.Minute {
		return "et øjeblik"
	}
	m := int(d.Minutes() + 0.999)
	if m == 1 {
		return "et minut"
	}
	return strconv.Itoa(m) + " minutter"
}

// ------------------------------------------------------------- formatting

var danishMonths = [...]string{"januar", "februar", "marts", "april", "maj", "juni", "juli", "august",
	"september", "oktober", "november", "december"}

// danishTime is the zone dates are shown in.
var danishTime = func() *time.Location {
	if l, err := time.LoadLocation("Europe/Copenhagen"); err == nil {
		return l
	}
	return time.UTC
}()

func dato(t time.Time) string {
	t = t.In(danishTime)
	return fmt.Sprintf("%d. %s %d", t.Day(), danishMonths[t.Month()-1], t.Year())
}

// kroner formats an amount in øre (or another currency's minor unit).
func kroner(minor int64, currency string) string {
	neg := minor < 0
	if neg {
		minor = -minor
	}
	whole, frac := minor/100, minor%100
	s := strconv.FormatInt(whole, 10)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "." + s[i:]
	}
	if frac != 0 {
		s += fmt.Sprintf(",%02d", frac)
	}
	if neg {
		s = "-" + s
	}
	if currency == "" || strings.EqualFold(currency, "dkk") {
		return s + " kr."
	}
	return s + " " + strings.ToUpper(currency)
}

var webFuncs = template.FuncMap{
	"dato": func(t any) string {
		switch v := t.(type) {
		case time.Time:
			return dato(v)
		case *time.Time:
			if v != nil {
				return dato(*v)
			}
		}
		return ""
	},
	"kroner": func(minor any, currency string) string {
		switch v := minor.(type) {
		case int:
			return kroner(int64(v), currency)
		case int64:
			return kroner(v, currency)
		case *int:
			if v != nil {
				return kroner(int64(*v), currency)
			}
		}
		return ""
	},
	"periode": func(interval string) string {
		if interval == "year" {
			return "år"
		}
		return "måned"
	},
	"hver": func(interval string) string {
		if interval == "year" {
			return "hvert år"
		}
		return "hver måned"
	},
	// maaned is a yearly price per month, rounded down.
	"maaned": func(p *int) int {
		if p == nil {
			return 0
		}
		return *p / 12
	},
	"platform": func(p string) string {
		switch strings.ToLower(p) {
		case "windows":
			return "Windows"
		case "android":
			return "Android"
		case "linux":
			return "Linux"
		case "macos", "darwin":
			return "macOS"
		case "ios":
			return "iOS"
		case "":
			return "—"
		}
		return p
	},
}
