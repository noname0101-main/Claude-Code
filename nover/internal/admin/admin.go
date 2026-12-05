// Package admin serves the NOVER administration dashboard: server-rendered
// HTML (no JavaScript), administrator sessions in an HttpOnly cookie, CSRF
// tokens on every form and a strict Content-Security-Policy.
//
// It listens on a private address (default 127.0.0.1:8081, reached through
// an SSH tunnel) and can also be mounted at /admin/ on the public API
// address. There RequireTOTP is set: administrators sign in with their
// password and a code from an authenticator app (two-step sign-in), set
// up on the server with "nover-api admin-2fa".
package admin

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"embed"
	"encoding/base64"
	"errors"
	"fmt"
	"html/template"
	"io/fs"
	"log/slog"
	"net/http"
	"net/netip"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/ratelimit"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/totp"
)

//go:embed templates/*.html
var templateFS embed.FS

//go:embed static
var staticFS embed.FS

// Config configures the dashboard.
type Config struct {
	// SecureCookie marks the session cookie Secure (and uses the
	// __Host- prefix). Turn it off only for plain-HTTP development on
	// localhost.
	SecureCookie bool
	SessionTTL   time.Duration // absolute lifetime, default 12h
	SessionIdle  time.Duration // idle timeout, default 1h
	Environment  string
	Version      string
	MailKind     string // mail transport, shown on the overview
	FreeAccess   bool   // NOVER_FREE_ACCESS: the default of the free access setting
	Pools        store.AddressPools
	Logger       *slog.Logger
	// RequireTOTP refuses administrators without two-step sign-in (for
	// the dashboard on the public address). Administrators who have it
	// set up always need their code.
	RequireTOTP bool
	// ClientIP returns the client address for rate limiting (behind a
	// reverse proxy, from X-Forwarded-For). Default: the connection's.
	ClientIP func(*http.Request) string
	// Stripe is nil when card payments are not configured.
	Stripe *billing.Client
	// StripeSetupHint is shown when Stripe is not configured.
	StripeSetupHint string
}

// Handler is the dashboard's HTTP handler.
type Handler struct {
	cfg     Config
	st      *store.Store
	log     *slog.Logger
	pages   map[string]*template.Template
	mux     *http.ServeMux
	loginIP *ratelimit.Limiter
	loginEm *ratelimit.Limiter
	totpLim *ratelimit.Limiter
	pending *pendingLogins
}

// New creates the dashboard handler.
func New(cfg Config, st *store.Store) (*Handler, error) {
	if cfg.SessionTTL == 0 {
		cfg.SessionTTL = 12 * time.Hour
	}
	if cfg.SessionIdle == 0 {
		cfg.SessionIdle = time.Hour
	}
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.DiscardHandler)
	}
	if !cfg.Pools.IPv4.IsValid() {
		cfg.Pools = store.DefaultPools
	}
	if cfg.ClientIP == nil {
		cfg.ClientIP = remoteIP
	}
	h := &Handler{cfg: cfg, st: st, log: cfg.Logger, pages: map[string]*template.Template{},
		loginIP: ratelimit.New(time.Minute, 10, 5), loginEm: ratelimit.New(15*time.Minute, 10, 5),
		totpLim: ratelimit.New(15*time.Minute, 10, 5), pending: &pendingLogins{m: map[string]pendingLogin{}}}
	names, err := fs.Glob(templateFS, "templates/*.html")
	if err != nil {
		return nil, err
	}
	for _, n := range names {
		base := strings.TrimSuffix(strings.TrimPrefix(n, "templates/"), ".html")
		if base == "layout" {
			continue
		}
		t, err := template.New("layout.html").Funcs(funcs).ParseFS(templateFS, "templates/layout.html", n)
		if err != nil {
			return nil, fmt.Errorf("admin: template %s: %w", n, err)
		}
		h.pages[base] = t
	}
	h.routes()
	return h, nil
}

func (h *Handler) routes() {
	m := http.NewServeMux()
	static, _ := fs.Sub(staticFS, "static")
	m.Handle("GET /admin/static/", http.StripPrefix("/admin/static/", http.FileServerFS(static)))
	m.HandleFunc("GET /admin/login", h.loginPage)
	m.HandleFunc("POST /admin/login", h.loginSubmit)
	m.HandleFunc("POST /admin/login/code", h.loginCode)
	m.HandleFunc("POST /admin/logout", h.authed(h.logout))
	m.HandleFunc("GET /admin/{$}", h.authed(h.overview))
	m.HandleFunc("GET /admin/users", h.authed(h.users))
	m.HandleFunc("GET /admin/users/{id}", h.authed(h.userDetail))
	m.HandleFunc("POST /admin/users/{id}/{action}", h.authed(h.userAction))
	m.HandleFunc("GET /admin/devices", h.authed(h.devices))
	m.HandleFunc("POST /admin/devices/{id}/delete", h.authed(h.deleteDevice))
	m.HandleFunc("GET /admin/servers", h.authed(h.servers))
	m.HandleFunc("GET /admin/servers/new", h.authed(h.serverForm))
	m.HandleFunc("POST /admin/servers", h.authed(h.serverCreate))
	m.HandleFunc("GET /admin/servers/{id}", h.authed(h.serverForm))
	m.HandleFunc("POST /admin/servers/{id}", h.authed(h.serverUpdate))
	m.HandleFunc("POST /admin/servers/{id}/token", h.authed(h.serverToken))
	m.HandleFunc("POST /admin/servers/{id}/delete", h.authed(h.serverDelete))
	m.HandleFunc("GET /admin/subscriptions", h.authed(h.subscriptions))
	m.HandleFunc("GET /admin/audit", h.authed(h.audit))
	m.HandleFunc("GET /admin/plans", h.authed(h.plans))
	m.HandleFunc("GET /admin/plans/new", h.authed(h.planForm))
	m.HandleFunc("POST /admin/plans", h.authed(h.planSave))
	m.HandleFunc("GET /admin/plans/{id}", h.authed(h.planForm))
	m.HandleFunc("POST /admin/plans/{id}", h.authed(h.planSave))
	m.HandleFunc("POST /admin/plans/{id}/delete", h.authed(h.planDelete))
	m.HandleFunc("GET /admin/codes", h.authed(h.codes))
	m.HandleFunc("POST /admin/codes", h.authed(h.codesCreate))
	m.HandleFunc("GET /admin/codes/{id}", h.authed(h.codeBatch))
	m.HandleFunc("POST /admin/codes/{id}/disable", h.authed(h.codesDisable))
	m.HandleFunc("GET /admin/payments", h.authed(h.payments))
	m.HandleFunc("GET /admin/settings", h.authed(h.settings))
	m.HandleFunc("POST /admin/settings/{section}", h.authed(h.settingsSave))
	m.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/admin/", http.StatusSeeOther)
	})
	h.mux = m
}

// ServeHTTP adds security headers and dispatches.
func (h *Handler) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	hd := w.Header()
	hd.Set("Content-Security-Policy", "default-src 'none'; style-src 'self'; img-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
	hd.Set("X-Content-Type-Options", "nosniff")
	hd.Set("X-Frame-Options", "DENY")
	// same-origin (not no-referrer): with no-referrer browsers send
	// "Origin: null" on form posts, which sameOrigin rightly refuses.
	hd.Set("Referrer-Policy", "same-origin")
	hd.Set("Cache-Control", "no-store")
	if h.cfg.SecureCookie {
		hd.Set("Strict-Transport-Security", "max-age=63072000")
	}
	r.Body = http.MaxBytesReader(w, r.Body, 64<<10)
	h.mux.ServeHTTP(w, r)
}

// ------------------------------------------------------------- sessions

func (h *Handler) cookieName() string {
	if h.cfg.SecureCookie {
		return "__Host-nover_admin"
	}
	return "nover_admin"
}

// csrfToken is bound to the session token, so it needs no storage.
func csrfToken(sessionToken string) string {
	m := hmac.New(sha256.New, []byte(sessionToken))
	m.Write([]byte("nover-admin-csrf"))
	return base64.RawURLEncoding.EncodeToString(m.Sum(nil))
}

type actx struct {
	user    store.User
	session store.Session
	csrf    string
}

func (h *Handler) authed(next func(http.ResponseWriter, *http.Request, *actx)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		c, err := r.Cookie(h.cookieName())
		if err != nil || !secret.ValidTokenFormat(c.Value, secret.AdminPrefix) {
			h.toLogin(w, r)
			return
		}
		sess, u, err := h.st.SessionByToken(r.Context(), secret.HashToken(c.Value), "admin", h.cfg.SessionIdle)
		if errors.Is(err, store.ErrNotFound) || err == nil && (u.Role != "admin" || h.cfg.RequireTOTP && !u.TOTP) {
			h.toLogin(w, r)
			return
		}
		if err != nil {
			h.fail(w, r, err)
			return
		}
		a := &actx{user: u, session: sess, csrf: csrfToken(c.Value)}
		if r.Method == http.MethodPost {
			if !sameOrigin(r) || !hmac.Equal([]byte(r.PostFormValue("csrf")), []byte(a.csrf)) {
				http.Error(w, "Invalid form token. Reload the page and try again.", http.StatusForbidden)
				return
			}
		}
		next(w, r, a)
	}
}

// sameOrigin rejects cross-site form posts when the browser tells us the
// origin (all current browsers do).
func sameOrigin(r *http.Request) bool {
	o := r.Header.Get("Origin")
	if o == "" {
		return r.Header.Get("Sec-Fetch-Site") == "" || r.Header.Get("Sec-Fetch-Site") == "same-origin"
	}
	u, err := url.Parse(o)
	return err == nil && u.Host == r.Host
}

func (h *Handler) toLogin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "Your session has ended. Sign in again.", http.StatusUnauthorized)
		return
	}
	http.Redirect(w, r, "/admin/login", http.StatusSeeOther)
}

func (h *Handler) loginPage(w http.ResponseWriter, r *http.Request) {
	h.render(w, r, "login", nil, map[string]any{})
}

func (h *Handler) loginSubmit(w http.ResponseWriter, r *http.Request) {
	if !sameOrigin(r) {
		http.Error(w, "Cross-site request refused.", http.StatusForbidden)
		return
	}
	email := strings.ToLower(strings.TrimSpace(r.PostFormValue("email")))
	password := r.PostFormValue("password")
	ip := h.cfg.ClientIP(r)
	fail := func(msg string) {
		w.WriteHeader(http.StatusUnauthorized)
		h.render(w, r, "login", nil, map[string]any{"Error": msg, "Email": email})
	}
	if ok, _ := h.loginIP.Allow(ip); !ok {
		fail("Too many attempts. Wait a minute and try again.")
		return
	}
	if ok, _ := h.loginEm.Allow(email); !ok {
		fail("Too many attempts. Wait a few minutes and try again.")
		return
	}
	u, err := h.st.UserByEmail(r.Context(), email)
	if err != nil && !errors.Is(err, store.ErrNotFound) {
		h.fail(w, r, err)
		return
	}
	ok, err := secret.VerifyPassword(r.Context(), password, u.PasswordHash)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	if !ok || u.ID == "" || u.Role != "admin" || u.DisabledAt != nil {
		fail("Wrong e-mail or password, or the account is not an administrator.")
		return
	}
	if u.TOTP {
		tok, err := h.pending.add(u.ID)
		if err != nil {
			h.fail(w, r, err)
			return
		}
		h.render(w, r, "logincode", nil, map[string]any{"Token": tok})
		return
	}
	if h.cfg.RequireTOTP {
		fail("This dashboard needs two-step sign-in, and this account has not set it up. On the server, run: " +
			"sudo napi admin-2fa -email " + u.Email)
		return
	}
	h.startSession(w, r, u, "password")
}

// loginCode is the second step: the code from the authenticator app.
func (h *Handler) loginCode(w http.ResponseWriter, r *http.Request) {
	if !sameOrigin(r) {
		http.Error(w, "Cross-site request refused.", http.StatusForbidden)
		return
	}
	ctx := r.Context()
	tok := r.PostFormValue("token")
	userID, ok := h.pending.use(tok)
	if !ok {
		w.WriteHeader(http.StatusUnauthorized)
		h.render(w, r, "login", nil, map[string]any{"Error": "The sign-in took too long or had too many wrong codes. Start again."})
		return
	}
	again := func(msg string) {
		w.WriteHeader(http.StatusUnauthorized)
		h.render(w, r, "logincode", nil, map[string]any{"Token": tok, "Error": msg})
	}
	if ok, _ := h.totpLim.Allow(userID); !ok {
		again("Too many attempts. Wait a few minutes and try again.")
		return
	}
	key, last, err := h.st.TOTP(ctx, userID)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	step, valid := totp.Verify(key, r.PostFormValue("code"), time.Now())
	if !valid || key == nil || step <= last {
		again("Wrong code. Use the current code from your authenticator app.")
		return
	}
	if used, err := h.st.UseTOTPStep(ctx, userID, step); err != nil {
		h.fail(w, r, err)
		return
	} else if !used {
		again("That code was already used. Wait for the next one.")
		return
	}
	h.pending.done(tok)
	u, err := h.st.UserByID(ctx, userID)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	if u.Role != "admin" || u.DisabledAt != nil {
		w.WriteHeader(http.StatusUnauthorized)
		h.render(w, r, "login", nil, map[string]any{"Error": "The account is not an administrator."})
		return
	}
	h.startSession(w, r, u, "password and code")
}

func (h *Handler) startSession(w http.ResponseWriter, r *http.Request, u store.User, how string) {
	tok, hash, err := secret.NewToken(secret.AdminPrefix)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	if _, err := h.st.CreateSession(r.Context(), u.ID, "admin", "Admin dashboard", hash, time.Now().Add(h.cfg.SessionTTL)); err != nil {
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), u.ID, "admin.login", u.Email, how)
	http.SetCookie(w, &http.Cookie{Name: h.cookieName(), Value: tok, Path: "/", HttpOnly: true,
		Secure: h.cfg.SecureCookie, SameSite: http.SameSiteStrictMode, MaxAge: int(h.cfg.SessionTTL.Seconds())})
	http.Redirect(w, r, "/admin/", http.StatusSeeOther)
}

// pendingLogins holds sign-ins that passed the password and wait for the
// code: in memory, for pendingTTL, with a few tries each.
type pendingLogins struct {
	mu sync.Mutex
	m  map[string]pendingLogin // by token hash
}

type pendingLogin struct {
	userID string
	exp    time.Time
	tries  int
}

const (
	pendingTTL   = 5 * time.Minute
	pendingTries = 5
	pendingMax   = 1000
)

func (p *pendingLogins) add(userID string) (string, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	tok := base64.RawURLEncoding.EncodeToString(b)
	p.mu.Lock()
	defer p.mu.Unlock()
	now := time.Now()
	for k, v := range p.m {
		if now.After(v.exp) {
			delete(p.m, k)
		}
	}
	if len(p.m) >= pendingMax {
		return "", errors.New("too many pending sign-ins")
	}
	p.m[pendingKey(tok)] = pendingLogin{userID: userID, exp: now.Add(pendingTTL)}
	return tok, nil
}

// use counts a try and returns the user, while the sign-in is valid.
func (p *pendingLogins) use(tok string) (string, bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	k := pendingKey(tok)
	v, ok := p.m[k]
	if !ok || time.Now().After(v.exp) || v.tries >= pendingTries {
		delete(p.m, k)
		return "", false
	}
	v.tries++
	p.m[k] = v
	return v.userID, true
}

func (p *pendingLogins) done(tok string) {
	p.mu.Lock()
	delete(p.m, pendingKey(tok))
	p.mu.Unlock()
}

func pendingKey(tok string) string {
	h := sha256.Sum256([]byte("nover-admin-pending:" + tok))
	return string(h[:])
}

func (h *Handler) logout(w http.ResponseWriter, r *http.Request, a *actx) {
	_ = h.st.DeleteSession(r.Context(), a.user.ID, a.session.ID)
	http.SetCookie(w, &http.Cookie{Name: h.cookieName(), Value: "", Path: "/", HttpOnly: true,
		Secure: h.cfg.SecureCookie, SameSite: http.SameSiteStrictMode, MaxAge: -1})
	http.Redirect(w, r, "/admin/login", http.StatusSeeOther)
}

// remoteIP is the address of the connection (the default ClientIP).
func remoteIP(r *http.Request) string {
	ap, err := netip.ParseAddrPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return ap.Addr().Unmap().String()
}

// ------------------------------------------------------------- rendering

type page struct {
	Title   string
	Nav     string
	User    *store.User
	CSRF    string
	Env     string
	Version string
	Flash   string
	Data    map[string]any
}

var flashes = map[string]string{
	"saved":          "Saved.",
	"deleted":        "Deleted.",
	"disabled":       "Account disabled and signed out everywhere.",
	"enabled":        "Account enabled.",
	"verified":       "E-mail address marked as verified.",
	"signedout":      "All sessions of this account were signed out.",
	"subscription":   "Subscription updated.",
	"plan-deleted":   "Plan deleted.",
	"codes-disabled": "Codes disabled. They can no longer be redeemed.",
	"role":           "Role updated.",
	"device-deleted": "Device removed. Nodes drop it at their next sync.",
}

func (h *Handler) render(w http.ResponseWriter, r *http.Request, name string, a *actx, data map[string]any) {
	t := h.pages[name]
	p := page{Title: titles[name], Nav: name, Env: h.cfg.Environment, Version: h.cfg.Version, Data: data,
		Flash: flashes[r.URL.Query().Get("ok")]}
	if a != nil {
		p.User, p.CSRF = &a.user, a.csrf
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	if err := t.ExecuteTemplate(w, "layout.html", p); err != nil {
		h.log.Error("admin render", "page", name, "err", err)
	}
}

var titles = map[string]string{
	"login": "Sign in", "overview": "Overview", "users": "Users", "user": "User", "devices": "Devices",
	"servers": "Servers", "server": "Server", "subscriptions": "Subscriptions", "audit": "Audit log",
	"token": "Node token", "logincode": "Two-step sign-in", "plans": "Plans", "plan": "Plan", "codes": "Codes",
	"codebatch": "Code batch", "codesnew": "New codes", "payments": "Payments", "settings": "Settings",
}

func (h *Handler) fail(w http.ResponseWriter, r *http.Request, err error) {
	if errors.Is(err, context.Canceled) {
		return
	}
	h.log.Error("admin request failed", "route", r.Pattern, "err", err)
	http.Error(w, "Something went wrong. The error was logged.", http.StatusInternalServerError)
}

func (h *Handler) notFound(w http.ResponseWriter) {
	http.Error(w, "Not found.", http.StatusNotFound)
}

func redirect(w http.ResponseWriter, r *http.Request, path, ok string) {
	if ok != "" {
		path += "?ok=" + ok
	}
	http.Redirect(w, r, path, http.StatusSeeOther)
}

const perPage = 50

func pageParam(r *http.Request) int {
	p, _ := strconv.Atoi(r.URL.Query().Get("page"))
	return max(p, 1)
}

type pager struct {
	Page, Pages, Total int
	Q                  string
}

func (p pager) Prev() int { return p.Page - 1 }
func (p pager) Next() int { return p.Page + 1 }
func (p pager) HasPrev() bool {
	return p.Page > 1
}
func (p pager) HasNext() bool { return p.Page < p.Pages }

func newPager(page, total int, q string) pager {
	return pager{Page: page, Pages: max(1, (total+perPage-1)/perPage), Total: total, Q: q}
}

var funcs = template.FuncMap{
	"time": func(t any) string {
		switch v := t.(type) {
		case time.Time:
			return v.UTC().Format("2006-01-02 15:04 UTC")
		case *time.Time:
			if v == nil {
				return "—"
			}
			return v.UTC().Format("2006-01-02 15:04 UTC")
		}
		return ""
	},
	"date": func(t *time.Time) string {
		if t == nil {
			return ""
		}
		return t.UTC().Format("2006-01-02")
	},
	"ago": func(t *time.Time) string {
		if t == nil {
			return "never"
		}
		d := time.Since(*t).Round(time.Second)
		switch {
		case d < time.Minute:
			return fmt.Sprintf("%ds ago", int(d.Seconds()))
		case d < time.Hour:
			return fmt.Sprintf("%dm ago", int(d.Minutes()))
		case d < 48*time.Hour:
			return fmt.Sprintf("%dh ago", int(d.Hours()))
		}
		return fmt.Sprintf("%dd ago", int(d.Hours()/24))
	},
	"bytes": func(p *int64) string {
		if p == nil {
			return "—"
		}
		v := float64(*p)
		for _, u := range []string{"B", "KB", "MB", "GB", "TB"} {
			if v < 1000 {
				return fmt.Sprintf("%.1f %s", v, u)
			}
			v /= 1000
		}
		return fmt.Sprintf("%.1f PB", v)
	},
	"num": func(p *int) string {
		if p == nil {
			return "—"
		}
		return strconv.Itoa(*p)
	},
	"uptime": func(p *int64) string {
		if p == nil {
			return "—"
		}
		d := time.Duration(*p) * time.Second
		if d >= 24*time.Hour {
			return fmt.Sprintf("%dd %dh", int(d.Hours())/24, int(d.Hours())%24)
		}
		return fmt.Sprintf("%dh %dm", int(d.Hours()), int(d.Minutes())%60)
	},
	"optnum": func(p *int) string {
		if p == nil {
			return ""
		}
		return strconv.Itoa(*p)
	},
	"deref": func(p *string) string {
		if p == nil {
			return ""
		}
		return *p
	},
	"addr": func(p *netip.Addr) string {
		if p == nil {
			return ""
		}
		return p.String()
	},
	"join": strings.Join,
	// money formats an amount in the smallest currency unit.
	"money": func(minor any, currency string) string {
		var v int64
		switch x := minor.(type) {
		case int:
			v = int64(x)
		case int64:
			v = x
		case *int:
			if x == nil {
				return "—"
			}
			v = int64(*x)
		}
		return fmt.Sprintf("%s %d.%02d", strings.ToUpper(currency), v/100, v%100)
	},
	"per": func(interval string) string {
		switch interval {
		case "month":
			return "/ month"
		case "year":
			return "/ year"
		}
		return ""
	},
	"status": func(s *store.Server) string { return s.Status(time.Now()) },
}
