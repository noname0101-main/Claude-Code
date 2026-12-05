// Package api implements the NOVER REST API (see docs/API.md).
package api

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/netip"
	"runtime/debug"
	"strings"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// Config configures the API server.
type Config struct {
	Environment          string // "production" or "development"
	PublicURL            string // external base URL, e.g. https://api.example.com
	TrustedProxies       []netip.Prefix
	Pools                store.AddressPools
	DefaultDNS           []string // DNS for servers without their own
	MTU                  int
	Keepalive            int
	SessionTTL           time.Duration
	SessionIdle          time.Duration
	DefaultMaxDevices    int  // device limit without an active subscription
	AllowRegistration    bool // false: only administrators create accounts
	RequireVerifiedEmail bool // e-mail must be verified before connecting
	TrialDays            int  // >0: new accounts get a trial subscription
	// FreeAccess gives every enabled account without an active subscription
	// the free plan (FreePlan), for as long as it is on. Turning it off takes
	// that access away again within one node sync.
	// It is the default; an administrator can override it in the
	// dashboard (store.Settings).
	FreeAccess bool
	Version    string
	Logger     *slog.Logger
	Mailer     Mailer

	// WebsiteURL is the public website, e.g. https://example.com (links
	// from the customer panel).
	WebsiteURL string
	// Stripe is nil when card payments are not configured.
	Stripe              *billing.Client
	StripeWebhookSecret string // whsec_...
	StripePortalConfig  string // bpc_..., or "" for the account default
}

// Server is the API HTTP handler.
type Server struct {
	cfg   Config
	st    *store.Store
	log   *slog.Logger
	mail  Mailer
	rl    *limiters
	bg    sync.WaitGroup
	ctx   context.Context
	stop  context.CancelFunc
	check *checkCache
	// The last answer of GET /v1/public/servers.
	public publicServersCache
	set    settingsCache
	web    *webUI
	admin  http.Handler
}

// New creates the API server.
func New(cfg Config, st *store.Store) *Server {
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.DiscardHandler)
	}
	if cfg.MTU == 0 {
		cfg.MTU = 1420
	}
	if cfg.Keepalive == 0 {
		cfg.Keepalive = 25
	}
	if cfg.SessionTTL == 0 {
		cfg.SessionTTL = 365 * 24 * time.Hour
	}
	if cfg.SessionIdle == 0 {
		cfg.SessionIdle = 90 * 24 * time.Hour
	}
	if cfg.DefaultMaxDevices == 0 {
		cfg.DefaultMaxDevices = 5
	}
	if !cfg.Pools.IPv4.IsValid() {
		cfg.Pools = store.DefaultPools
	}
	if cfg.Mailer == nil {
		cfg.Mailer = NoMailer{}
	}
	cfg.PublicURL = strings.TrimRight(cfg.PublicURL, "/")
	cfg.WebsiteURL = strings.TrimRight(cfg.WebsiteURL, "/")
	ctx, cancel := context.WithCancel(context.Background())
	s := &Server{cfg: cfg, st: st, log: cfg.Logger, mail: cfg.Mailer, rl: newLimiters(), ctx: ctx, stop: cancel,
		check: newCheckCache()}
	s.web = newWebUI(s)
	return s
}

// MountAdmin serves the admin dashboard under /admin/ on the API's own
// address. Call it before Handler.
func (s *Server) MountAdmin(h http.Handler) { s.admin = h }

// PruneExpired deletes expired and idle sessions and old one-time codes.
// Run it periodically.
func (s *Server) PruneExpired(ctx context.Context) error {
	return s.st.PruneExpired(ctx, s.cfg.SessionIdle)
}

// Close waits for background work (e-mails) to finish.
func (s *Server) Close() {
	s.stop()
	s.bg.Wait()
}

// Handler returns the HTTP handler with all /v1 routes.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /v1/health", s.health)
	mux.HandleFunc("GET /v1/connection/check", s.connectionCheck)
	mux.HandleFunc("GET /v1/public/servers", s.publicServers)
	mux.HandleFunc("GET /v1/public/info", s.publicInfo)
	mux.HandleFunc("GET /v1/public/plans", s.publicPlans)
	mux.HandleFunc("POST /v1/stripe/webhook", s.stripeWebhook)

	mux.HandleFunc("POST /v1/auth/register", s.register)
	mux.HandleFunc("POST /v1/auth/login", s.login)
	mux.HandleFunc("POST /v1/auth/password-reset/request", s.resetRequest)
	mux.HandleFunc("POST /v1/auth/password-reset/confirm", s.resetConfirm)
	mux.HandleFunc("POST /v1/auth/logout", s.authed(s.logout))

	mux.HandleFunc("GET /v1/account", s.authed(s.account))
	mux.HandleFunc("POST /v1/account/verify-email/request", s.authed(s.verifyRequest))
	mux.HandleFunc("POST /v1/account/verify-email/confirm", s.authed(s.verifyConfirm))
	mux.HandleFunc("POST /v1/account/password", s.authed(s.changePassword))
	mux.HandleFunc("DELETE /v1/account", s.authed(s.deleteAccount))
	mux.HandleFunc("GET /v1/account/sessions", s.authed(s.listSessions))
	mux.HandleFunc("DELETE /v1/account/sessions/{id}", s.authed(s.deleteSession))

	mux.HandleFunc("GET /v1/devices", s.authed(s.listDevices))
	mux.HandleFunc("POST /v1/devices", s.authed(s.createDevice))
	mux.HandleFunc("PATCH /v1/devices/{id}", s.authed(s.renameDevice))
	mux.HandleFunc("PUT /v1/devices/{id}/key", s.authed(s.rotateDeviceKey))
	mux.HandleFunc("DELETE /v1/devices/{id}", s.authed(s.deleteDevice))
	mux.HandleFunc("GET /v1/devices/{id}/config", s.authed(s.deviceConfig))

	mux.HandleFunc("GET /v1/servers", s.authed(s.listServers))
	mux.HandleFunc("PUT /v1/servers/{id}/favorite", s.authed(s.setFavorite(true)))
	mux.HandleFunc("DELETE /v1/servers/{id}/favorite", s.authed(s.setFavorite(false)))

	mux.HandleFunc("GET /v1/node/peers", s.nodeAuthed(s.nodePeers))
	mux.HandleFunc("POST /v1/node/heartbeat", s.nodeAuthed(s.nodeHeartbeat))

	mux.HandleFunc("/v1/", func(w http.ResponseWriter, r *http.Request) {
		writeError(w, http.StatusNotFound, "not_found", "No such endpoint.")
	})
	s.web.routes(mux)
	if s.admin != nil {
		mux.Handle("/admin/", s.admin)
		mux.HandleFunc("GET /admin", func(w http.ResponseWriter, r *http.Request) {
			http.Redirect(w, r, "/admin/", http.StatusSeeOther)
		})
	}
	return s.middleware(mux)
}

// statusWriter records the response status for logging.
type statusWriter struct {
	http.ResponseWriter
	status int
}

func (w *statusWriter) WriteHeader(code int) {
	if w.status == 0 {
		w.status = code
	}
	w.ResponseWriter.WriteHeader(code)
}

func (w *statusWriter) Write(b []byte) (int, error) {
	if w.status == 0 {
		w.status = http.StatusOK
	}
	return w.ResponseWriter.Write(b)
}

// middleware adds panic recovery, security headers, body limits and
// request logging. Logs contain no IP addresses, bodies or tokens.
func (s *Server) middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		sw := &statusWriter{ResponseWriter: w}
		h := w.Header()
		h.Set("Cache-Control", "no-store")
		h.Set("X-Content-Type-Options", "nosniff")
		h.Set("X-Frame-Options", "DENY")
		h.Set("Referrer-Policy", "no-referrer")
		h.Set("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
		if r.TLS != nil || s.cfg.Environment == "production" {
			h.Set("Strict-Transport-Security", "max-age=63072000")
		}
		limit := int64(64 << 10)
		if r.URL.Path == "/v1/stripe/webhook" {
			limit = 1 << 20 // Stripe events can be larger
		}
		r.Body = http.MaxBytesReader(sw, r.Body, limit)
		defer func() {
			if v := recover(); v != nil {
				s.log.Error("panic", "path", r.URL.Path, "err", fmt.Sprint(v), "stack", string(debug.Stack()))
				if sw.status == 0 {
					writeError(sw, http.StatusInternalServerError, "internal", "Internal error.")
				}
			}
			s.log.Debug("request", "method", r.Method, "route", r.Pattern, "status", sw.status,
				"ms", time.Since(start).Milliseconds())
		}()
		next.ServeHTTP(sw, r)
	})
}

func (s *Server) health(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Second)
	defer cancel()
	status, code := "ok", http.StatusOK
	if err := s.st.Ping(ctx); err != nil {
		status, code = "degraded", http.StatusServiceUnavailable
	}
	writeJSON(w, code, map[string]any{"status": status, "version": s.cfg.Version, "time": time.Now().UTC()})
}

// ----------------------------------------------------------------- helpers

type apiError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, status int, code, msg string) {
	writeJSON(w, status, map[string]apiError{"error": {Code: code, Message: msg}})
}

func (s *Server) internal(w http.ResponseWriter, r *http.Request, err error) {
	if errors.Is(err, context.Canceled) {
		return
	}
	s.log.Error("request failed", "route", r.Pattern, "err", err)
	writeError(w, http.StatusInternalServerError, "internal", "Something went wrong. Please try again.")
}

// readJSON decodes a JSON body into v.
func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	dec := json.NewDecoder(r.Body)
	if err := dec.Decode(v); err != nil {
		var mbe *http.MaxBytesError
		if errors.As(err, &mbe) {
			writeError(w, http.StatusRequestEntityTooLarge, "bad_request", "Request body too large.")
		} else {
			writeError(w, http.StatusBadRequest, "bad_request", "Invalid JSON body.")
		}
		return false
	}
	if _, err := dec.Token(); err != io.EOF {
		writeError(w, http.StatusBadRequest, "bad_request", "Invalid JSON body.")
		return false
	}
	return true
}

func (s *Server) rateLimited(w http.ResponseWriter, wait time.Duration) {
	w.Header().Set("Retry-After", fmt.Sprint(max(1, int(wait.Seconds()+0.999))))
	writeError(w, http.StatusTooManyRequests, "rate_limited", "Too many attempts. Please wait a moment and try again.")
}

// background runs f after the response, bounded by the server's lifetime.
func (s *Server) background(name string, f func(ctx context.Context) error) {
	s.bg.Add(1)
	go func() {
		defer s.bg.Done()
		ctx, cancel := context.WithTimeout(s.ctx, time.Minute)
		defer cancel()
		if err := f(ctx); err != nil {
			s.log.Warn("background task failed", "task", name, "err", err)
		}
	}()
}

// ClientIP is clientIP, for handlers mounted next to the API.
func (s *Server) ClientIP(r *http.Request) netip.Addr { return s.clientIP(r) }

// clientIP returns the address of the client, honouring X-Forwarded-For
// only from trusted proxies. It is used for rate limiting and the
// connection check and is never stored.
func (s *Server) clientIP(r *http.Request) netip.Addr {
	ap, err := netip.ParseAddrPort(r.RemoteAddr)
	if err != nil {
		return netip.Addr{}
	}
	ip := ap.Addr().Unmap()
	if !s.trusted(ip) {
		return ip
	}
	hops := strings.Split(r.Header.Get("X-Forwarded-For"), ",")
	for i := len(hops) - 1; i >= 0; i-- {
		a, err := netip.ParseAddr(strings.TrimSpace(hops[i]))
		if err != nil {
			return ip
		}
		a = a.Unmap()
		if !s.trusted(a) {
			return a
		}
		ip = a
	}
	return ip
}

func (s *Server) trusted(a netip.Addr) bool {
	for _, p := range s.cfg.TrustedProxies {
		if p.Contains(a) {
			return true
		}
	}
	return false
}
