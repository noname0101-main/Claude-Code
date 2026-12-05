// Command nover-api runs the NOVER account and server API, the admin
// dashboard, and administrative commands against the database.
package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/base64"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/signal"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/admin"
	"github.com/noname0101-main/Claude-Code/nover/internal/api"
	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// version is set at build time (-ldflags "-X main.version=...").
var version = "dev"

const usage = `nover-api: NOVER account and server API

Usage:
  nover-api serve                          run the API (and admin dashboard)
  nover-api migrate                        apply database migrations
  nover-api create-admin -email E          create an administrator; the password
                                           is read from stdin (one line) or
                                           generated and printed if stdin is empty
  nover-api set-password -email E          set an account's password and sign it
                                           out everywhere; the password is read
                                           from stdin (one line) or generated and
                                           printed if stdin is empty
  nover-api server add -id ID -country-code CC -country NAME -city CITY
                       -endpoint HOST:PORT -public-key KEY -exit-ipv4 IP
                       [-exit-ipv6 IP] [-dns IP,IP] [-status active|maintenance]
                       [-latitude DEG -longitude DEG]
                                           add a VPN node; prints its node token.
                                           The location (both or neither) places
                                           it on the apps' world map
  nover-api server token -id ID            issue a new node token
  nover-api server list                    list nodes and their status
  nover-api grant -email E [-days N | -until YYYY-MM-DD | -forever | -cancel]
                                           grant or cancel a subscription
  nover-api admin-2fa -email E [-off]      set up two-step sign-in (an
                                           authenticator app) for an
                                           administrator, or turn it off
  nover-api stripe-setup                   connect card payments: asks for the
                                           Stripe secret key (hidden), creates
                                           the webhook and customer portal in
                                           Stripe, saves the keys and restarts
                                           the API. Run as root on the server
  nover-api version

Configuration is read from the environment; see docs/DEPLOYMENT.md.
`

func main() {
	if len(os.Args) < 2 {
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	var err error
	switch os.Args[1] {
	case "serve":
		err = serve()
	case "migrate":
		err = withStore(func(ctx context.Context, st *store.Store) error {
			v, err := st.Migrate(ctx)
			if err == nil {
				fmt.Printf("database schema is at version %d\n", v)
			}
			return err
		})
	case "create-admin":
		err = createAdmin(os.Args[2:])
	case "set-password":
		err = setPasswordCmd(os.Args[2:])
	case "server":
		err = serverCmd(os.Args[2:])
	case "grant":
		err = grant(os.Args[2:])
	case "admin-2fa":
		err = adminTOTPCmd(os.Args[2:])
	case "stripe-setup":
		err = stripeSetupCmd(os.Args[2:])
	case "version", "-version", "--version":
		fmt.Println("nover-api", version)
	case "help", "-h", "-help", "--help":
		fmt.Print(usage)
	default:
		fmt.Fprint(os.Stderr, usage)
		os.Exit(2)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "nover-api:", err)
		os.Exit(1)
	}
}

// ----------------------------------------------------------- configuration

func env(key, def string) string {
	if v, ok := os.LookupEnv(key); ok && strings.TrimSpace(v) != "" {
		return strings.TrimSpace(v)
	}
	return def
}

func envBool(key string, def bool) (bool, error) {
	v := env(key, "")
	if v == "" {
		return def, nil
	}
	b, err := strconv.ParseBool(v)
	if err != nil {
		return false, fmt.Errorf("%s: %q is not a boolean", key, v)
	}
	return b, nil
}

func envInt(key string, def int) (int, error) {
	v := env(key, "")
	if v == "" {
		return def, nil
	}
	n, err := strconv.Atoi(v)
	if err != nil || n < 0 {
		return 0, fmt.Errorf("%s: %q is not a non-negative number", key, v)
	}
	return n, nil
}

// readSecretFile reads a secret from the file named by the environment
// variable key; the file may be read by its owner only.
func readSecretFile(key string) (string, error) {
	path := env(key, "")
	if path == "" {
		return "", nil
	}
	v, err := readSecretPath(path)
	if err != nil {
		return "", fmt.Errorf("%s: %w", key, err)
	}
	return v, nil
}

// readSecretPath reads a secret from a file that only its owner may read.
func readSecretPath(path string) (string, error) {
	fi, err := os.Stat(path)
	if err != nil {
		return "", err
	}
	if fi.Mode().Perm()&0o077 != 0 {
		return "", fmt.Errorf("%s must not be readable by group or others (chmod 600)", path)
	}
	b, err := os.ReadFile(path)
	return strings.TrimSpace(string(b)), err
}

// stripeConfig reads the Stripe keys that "nover-api stripe-setup" saved
// in dir: secret-key and webhook-secret, and portal-config if there is one.
func stripeConfig(dir string) (c *billing.Client, webhookSecret, portalConfig string, err error) {
	key, err := readSecretPath(filepath.Join(dir, "secret-key"))
	if err != nil {
		return nil, "", "", fmt.Errorf("NOVER_STRIPE_DIR: %w", err)
	}
	if c, err = billing.New(key); err != nil {
		return nil, "", "", fmt.Errorf("NOVER_STRIPE_DIR: secret-key: %w", err)
	}
	if webhookSecret, err = readSecretPath(filepath.Join(dir, "webhook-secret")); err != nil {
		return nil, "", "", fmt.Errorf("NOVER_STRIPE_DIR: %w", err)
	}
	if !strings.HasPrefix(webhookSecret, "whsec_") {
		return nil, "", "", errors.New("NOVER_STRIPE_DIR: webhook-secret is not a Stripe signing secret (whsec_...)")
	}
	portalConfig, err = readSecretPath(filepath.Join(dir, "portal-config"))
	if errors.Is(err, os.ErrNotExist) {
		portalConfig, err = "", nil
	}
	if err != nil {
		return nil, "", "", fmt.Errorf("NOVER_STRIPE_DIR: %w", err)
	}
	if portalConfig != "" && !strings.HasPrefix(portalConfig, "bpc_") {
		return nil, "", "", errors.New("NOVER_STRIPE_DIR: portal-config is not a portal configuration (bpc_...)")
	}
	return c, webhookSecret, portalConfig, nil
}

func databaseURL() (string, error) {
	if u := env("NOVER_DATABASE_URL", ""); u != "" {
		return u, nil
	}
	u, err := readSecretFile("NOVER_DATABASE_URL_FILE")
	if err != nil {
		return "", err
	}
	if u == "" {
		return "", errors.New("set NOVER_DATABASE_URL or NOVER_DATABASE_URL_FILE")
	}
	return u, nil
}

func withStore(f func(context.Context, *store.Store) error) error {
	dsn, err := databaseURL()
	if err != nil {
		return err
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	st, err := store.Open(ctx, dsn)
	if err != nil {
		return err
	}
	defer st.Close()
	return f(ctx, st)
}

func newLogger() *slog.Logger {
	level := slog.LevelInfo
	switch env("NOVER_LOG_LEVEL", "info") {
	case "debug":
		level = slog.LevelDebug
	case "warn":
		level = slog.LevelWarn
	case "error":
		level = slog.LevelError
	}
	return slog.New(slog.NewJSONHandler(os.Stderr, &slog.HandlerOptions{Level: level}))
}

func mailer(production bool) (api.Mailer, error) {
	if host := env("NOVER_SMTP_HOST", ""); host != "" {
		port, err := envInt("NOVER_SMTP_PORT", 587)
		if err != nil {
			return nil, err
		}
		pw, err := readSecretFile("NOVER_SMTP_PASSWORD_FILE")
		if err != nil {
			return nil, err
		}
		from := env("NOVER_SMTP_FROM", "")
		if from == "" {
			return nil, errors.New("NOVER_SMTP_FROM is required with NOVER_SMTP_HOST")
		}
		return api.SMTPMailer{Host: host, Port: port, Username: env("NOVER_SMTP_USER", ""), Password: pw, From: from}, nil
	}
	if dir := env("NOVER_MAIL_DIR", ""); dir != "" {
		if production {
			return nil, errors.New("NOVER_MAIL_DIR is for development only; configure SMTP in production")
		}
		return api.DirMailer{Dir: dir}, nil
	}
	return api.NoMailer{}, nil
}

func serve() error {
	log := newLogger()
	environment := env("NOVER_ENV", "production")
	if environment != "production" && environment != "development" {
		return errors.New(`NOVER_ENV must be "production" or "development"`)
	}
	production := environment == "production"
	cfg := api.Config{Environment: environment, Version: version, Logger: log}
	cfg.PublicURL = env("NOVER_PUBLIC_URL", "")
	if production && !strings.HasPrefix(cfg.PublicURL, "https://") {
		return errors.New("NOVER_PUBLIC_URL must be an https:// URL in production")
	}
	if cfg.PublicURL == "" {
		cfg.PublicURL = "http://127.0.0.1:8080"
	}
	cfg.WebsiteURL = env("NOVER_WEBSITE_URL", "")
	if cfg.WebsiteURL != "" && production && !strings.HasPrefix(cfg.WebsiteURL, "https://") {
		return errors.New("NOVER_WEBSITE_URL must be an https:// URL in production")
	}
	for _, p := range strings.FieldsFunc(env("NOVER_TRUSTED_PROXIES", ""), func(r rune) bool { return r == ',' || r == ' ' }) {
		pfx, err := netip.ParsePrefix(p)
		if err != nil {
			a, aerr := netip.ParseAddr(p)
			if aerr != nil {
				return fmt.Errorf("NOVER_TRUSTED_PROXIES: %q is not an address or prefix", p)
			}
			pfx = netip.PrefixFrom(a, a.BitLen())
		}
		cfg.TrustedProxies = append(cfg.TrustedProxies, pfx.Masked())
	}
	for _, d := range strings.FieldsFunc(env("NOVER_DNS", "10.64.0.1"), func(r rune) bool { return r == ',' || r == ' ' }) {
		a, err := netip.ParseAddr(d)
		if err != nil {
			return fmt.Errorf("NOVER_DNS: %q is not an address", d)
		}
		cfg.DefaultDNS = append(cfg.DefaultDNS, a.String())
	}
	var err error
	if cfg.AllowRegistration, err = envBool("NOVER_ALLOW_REGISTRATION", true); err != nil {
		return err
	}
	if cfg.RequireVerifiedEmail, err = envBool("NOVER_REQUIRE_VERIFIED_EMAIL", false); err != nil {
		return err
	}
	if cfg.FreeAccess, err = envBool("NOVER_FREE_ACCESS", false); err != nil {
		return err
	}
	if cfg.TrialDays, err = envInt("NOVER_TRIAL_DAYS", 0); err != nil {
		return err
	}
	if cfg.DefaultMaxDevices, err = envInt("NOVER_DEFAULT_MAX_DEVICES", 5); err != nil {
		return err
	}
	if cfg.Mailer, err = mailer(production); err != nil {
		return err
	}
	if cfg.Mailer.Kind() == "none" {
		log.Warn("no mail transport configured: password reset and e-mail verification codes cannot be delivered")
	}
	autoMigrate, err := envBool("NOVER_AUTO_MIGRATE", true)
	if err != nil {
		return err
	}
	secureCookie, err := envBool("NOVER_ADMIN_SECURE_COOKIE", production)
	if err != nil {
		return err
	}
	adminPublic, err := envBool("NOVER_ADMIN_PUBLIC", false)
	if err != nil {
		return err
	}
	if dir := env("NOVER_STRIPE_DIR", ""); dir != "" {
		if cfg.Stripe, cfg.StripeWebhookSecret, cfg.StripePortalConfig, err = stripeConfig(dir); err != nil {
			return err
		}
		mode := "live"
		if cfg.Stripe.TestMode() {
			mode = "test (no real money)"
		}
		log.Info("card payments: Stripe", "mode", mode)
	} else {
		log.Info("card payments are not configured (run nover-api stripe-setup)")
	}

	return withStore(func(ctx context.Context, st *store.Store) error {
		if autoMigrate {
			v, err := st.Migrate(ctx)
			if err != nil {
				return fmt.Errorf("migrate: %w", err)
			}
			log.Info("database schema", "version", v)
		} else if v, err := st.SchemaVersion(ctx); err != nil || v == 0 {
			return errors.New("database is not migrated; run nover-api migrate")
		}
		a := api.New(cfg, st)
		defer a.Close()
		adminCfg := admin.Config{SecureCookie: secureCookie, Environment: environment, Version: version,
			MailKind: cfg.Mailer.Kind(), FreeAccess: cfg.FreeAccess, Pools: cfg.Pools, Logger: log,
			Stripe: cfg.Stripe, StripeSetupHint: "sudo nover-api stripe-setup"}
		if adminPublic {
			// On the API's public address: two-step sign-in for everyone,
			// and the client address from the reverse proxy.
			pc := adminCfg
			pc.SecureCookie = secureCookie || strings.HasPrefix(cfg.PublicURL, "https://")
			pc.RequireTOTP = true
			pc.ClientIP = func(r *http.Request) string { return a.ClientIP(r).String() }
			ph, err := admin.New(pc, st)
			if err != nil {
				return err
			}
			a.MountAdmin(ph)
			log.Info("admin dashboard on the public address, two-step sign-in required", "url", cfg.PublicURL+"/admin/")
		}
		servers := []*http.Server{{
			Addr: env("NOVER_LISTEN", ":8080"), Handler: a.Handler(),
			ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 30 * time.Second, WriteTimeout: 30 * time.Second,
			IdleTimeout: 120 * time.Second, MaxHeaderBytes: 16 << 10,
			ErrorLog: slog.NewLogLogger(log.Handler(), slog.LevelDebug),
		}}
		if addr := env("NOVER_ADMIN_LISTEN", "127.0.0.1:8081"); addr != "off" {
			ah, err := admin.New(adminCfg, st)
			if err != nil {
				return err
			}
			servers = append(servers, &http.Server{Addr: addr, Handler: ah, ReadHeaderTimeout: 10 * time.Second,
				ReadTimeout: 30 * time.Second, WriteTimeout: 30 * time.Second, MaxHeaderBytes: 16 << 10,
				ErrorLog: slog.NewLogLogger(log.Handler(), slog.LevelDebug)})
		}
		cert, key := env("NOVER_TLS_CERT", ""), env("NOVER_TLS_KEY", "")
		if (cert == "") != (key == "") {
			return errors.New("set both NOVER_TLS_CERT and NOVER_TLS_KEY, or neither")
		}
		errc := make(chan error, len(servers))
		for i, s := range servers {
			ln, err := net.Listen("tcp", s.Addr)
			if err != nil {
				return err
			}
			name := map[bool]string{true: "api", false: "admin"}[i == 0]
			log.Info("listening", "server", name, "addr", ln.Addr().String(), "tls", cert != "")
			go func() {
				var err error
				if cert != "" {
					s.TLSConfig = &tls.Config{MinVersion: tls.VersionTLS12}
					err = s.ServeTLS(ln, cert, key)
				} else {
					err = s.Serve(ln)
				}
				if !errors.Is(err, http.ErrServerClosed) {
					errc <- fmt.Errorf("%s: %w", name, err)
				}
			}()
		}
		go func() { // housekeeping
			t := time.NewTicker(time.Hour)
			defer t.Stop()
			for {
				if err := a.PruneExpired(ctx); err != nil && ctx.Err() == nil {
					log.Warn("prune expired sessions", "err", err)
				}
				select {
				case <-ctx.Done():
					return
				case <-t.C:
				}
			}
		}()
		var runErr error
		select {
		case <-ctx.Done():
			log.Info("shutting down")
		case runErr = <-errc:
		}
		sctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		for _, s := range servers {
			_ = s.Shutdown(sctx)
		}
		return runErr
	})
}

// ----------------------------------------------------------- admin commands

func createAdmin(args []string) error {
	fs := flag.NewFlagSet("create-admin", flag.ExitOnError)
	email := fs.String("email", "", "administrator e-mail address")
	_ = fs.Parse(args)
	addr, ok := api.NormalizeEmail(*email)
	if !ok {
		return errors.New("-email: a valid e-mail address is required")
	}
	pw, generated, err := readPassword(addr)
	if err != nil {
		return err
	}
	return withStore(func(ctx context.Context, st *store.Store) error {
		hash, err := secret.HashPassword(ctx, pw)
		if err != nil {
			return err
		}
		u, err := st.CreateUser(ctx, addr, hash, "admin")
		if errors.Is(err, store.ErrConflict) {
			return errors.New("an account with this e-mail exists; promote it in the admin dashboard instead")
		}
		if err != nil {
			return err
		}
		_ = st.SetEmailVerified(ctx, u.ID)
		_ = st.Audit(ctx, "", "admin.create", addr, "command line")
		fmt.Println("created administrator", addr)
		if generated {
			fmt.Println("password:", pw)
			fmt.Println("(shown once; change it by resetting the password)")
		}
		return nil
	})
}

// readPassword reads a password for addr as one line from stdin when stdin
// is not a terminal. With nothing there it generates one, which the caller
// prints once. The password must meet the account password policy.
func readPassword(addr string) (pw string, generated bool, err error) {
	if fi, err := os.Stdin.Stat(); err == nil && fi.Mode()&os.ModeCharDevice == 0 {
		line, err := bufio.NewReader(os.Stdin).ReadString('\n')
		if err != nil && line == "" && !errors.Is(err, io.EOF) {
			return "", false, err
		}
		pw = strings.TrimRight(line, "\r\n")
	}
	if pw == "" {
		var b [18]byte
		if _, err := rand.Read(b[:]); err != nil {
			return "", false, err
		}
		pw, generated = base64.RawURLEncoding.EncodeToString(b[:]), true
	}
	if err := secret.CheckPolicy(pw, addr); err != nil {
		return "", false, fmt.Errorf("password: %w", err)
	}
	return pw, generated, nil
}

func setPasswordCmd(args []string) error {
	fs := flag.NewFlagSet("set-password", flag.ExitOnError)
	email := fs.String("email", "", "account e-mail address")
	_ = fs.Parse(args)
	addr, ok := api.NormalizeEmail(*email)
	if !ok {
		return errors.New("-email: a valid e-mail address is required")
	}
	pw, generated, err := readPassword(addr)
	if err != nil {
		return err
	}
	return withStore(func(ctx context.Context, st *store.Store) error {
		if err := setPassword(ctx, st, addr, pw); err != nil {
			return err
		}
		fmt.Println("password changed for", addr+"; it is signed out everywhere")
		if generated {
			fmt.Println("password:", pw)
			fmt.Println("(shown once)")
		}
		return nil
	})
}

// setPassword replaces the password of the account addr (a normalised
// e-mail address) and deletes all its sessions, apps and dashboard alike.
func setPassword(ctx context.Context, st *store.Store, addr, pw string) error {
	u, err := st.UserByEmail(ctx, addr)
	if errors.Is(err, store.ErrNotFound) {
		return fmt.Errorf("no account with the e-mail address %s", addr)
	}
	if err != nil {
		return err
	}
	hash, err := secret.HashPassword(ctx, pw)
	if err != nil {
		return err
	}
	if err := st.SetPassword(ctx, u.ID, hash); err != nil {
		return err
	}
	if err := st.DeleteSessions(ctx, u.ID, ""); err != nil {
		return err
	}
	_ = st.Audit(ctx, "", "password.set", addr, "command line")
	return nil
}

func serverCmd(args []string) error {
	if len(args) == 0 {
		return errors.New("server: add, token or list")
	}
	switch args[0] {
	case "add":
		fs := flag.NewFlagSet("server add", flag.ExitOnError)
		vals := map[string]*string{}
		for _, f := range []string{"id", "country-code", "country", "city", "endpoint", "public-key", "exit-ipv4", "exit-ipv6", "dns", "capacity-mbps", "latitude", "longitude"} {
			vals[strings.ReplaceAll(f, "-", "_")] = fs.String(f, "", f)
		}
		status := fs.String("status", "active", "active or maintenance")
		allowPrivate := fs.Bool("allow-private-exit", false, "accept private exit addresses (test deployments)")
		_ = fs.Parse(args[1:])
		get := func(k string) string {
			if k == "admin_status" {
				return *status
			}
			if v, ok := vals[k]; ok {
				return *v
			}
			return ""
		}
		in, err := admin.ServerInputFromForm(get, *allowPrivate)
		if err != nil {
			return err
		}
		tok, hash, err := secret.NewToken(secret.NodePrefix)
		if err != nil {
			return err
		}
		return withStore(func(ctx context.Context, st *store.Store) error {
			if _, err := st.CreateServer(ctx, in, hash); err != nil {
				if errors.Is(err, store.ErrConflict) {
					return errors.New("a server with this ID, endpoint or public key exists")
				}
				return err
			}
			_ = st.Audit(ctx, "", "server.create", in.ID, in.Endpoint)
			fmt.Fprintln(os.Stderr, "added", in.ID, "- node token (shown once, store it in /etc/nover/node-token with mode 0600):")
			fmt.Println(tok)
			return nil
		})
	case "token":
		fs := flag.NewFlagSet("server token", flag.ExitOnError)
		id := fs.String("id", "", "server ID")
		_ = fs.Parse(args[1:])
		tok, hash, err := secret.NewToken(secret.NodePrefix)
		if err != nil {
			return err
		}
		return withStore(func(ctx context.Context, st *store.Store) error {
			if err := st.SetServerToken(ctx, *id, hash); err != nil {
				return err
			}
			_ = st.Audit(ctx, "", "server.token", *id, "")
			fmt.Println(tok)
			return nil
		})
	case "list":
		return withStore(func(ctx context.Context, st *store.Store) error {
			list, err := st.ListServers(ctx, true)
			if err != nil {
				return err
			}
			now := time.Now()
			fmt.Printf("%-16s %-4s %-28s %-12s %5s %9s\n", "ID", "CC", "ENDPOINT", "STATUS", "LOAD", "CONNECTED")
			for _, s := range list {
				status := s.Status(now)
				if s.AdminStatus == "disabled" {
					status = "disabled"
				}
				load, conn := "-", "-"
				if s.Load != nil {
					load = strconv.Itoa(*s.Load)
				}
				if s.ConnectedPeers != nil {
					conn = strconv.Itoa(*s.ConnectedPeers)
				}
				fmt.Printf("%-16s %-4s %-28s %-12s %5s %9s\n", s.ID, s.CountryCode, s.Endpoint, status, load, conn)
			}
			return nil
		})
	}
	return fmt.Errorf("server: unknown command %q", args[0])
}

func grant(args []string) error {
	fs := flag.NewFlagSet("grant", flag.ExitOnError)
	email := fs.String("email", "", "account e-mail")
	plan := fs.String("plan", "standard", "plan ID")
	days := fs.Int("days", 0, "grant for N days from now")
	until := fs.String("until", "", "grant until this date (YYYY-MM-DD, UTC)")
	forever := fs.Bool("forever", false, "grant without an end date")
	cancel := fs.Bool("cancel", false, "cancel the subscription")
	note := fs.String("note", "", "note for the audit log")
	_ = fs.Parse(args)
	addr, ok := api.NormalizeEmail(*email)
	if !ok {
		return errors.New("-email is required")
	}
	status, end := "active", (*time.Time)(nil)
	switch {
	case *cancel:
		status = "canceled"
	case *days > 0:
		t := time.Now().Add(time.Duration(*days) * 24 * time.Hour)
		end = &t
	case *until != "":
		t, err := time.Parse("2006-01-02", *until)
		if err != nil {
			return errors.New("-until: YYYY-MM-DD")
		}
		t = t.Add(24*time.Hour - time.Second)
		end = &t
	case *forever:
	default:
		return errors.New("give -days, -until, -forever or -cancel")
	}
	return withStore(func(ctx context.Context, st *store.Store) error {
		u, err := st.UserByEmail(ctx, addr)
		if err != nil {
			return fmt.Errorf("account %s: %w", addr, err)
		}
		if err := st.SetSubscription(ctx, u.ID, *plan, status, end, "manual", *note); err != nil {
			return err
		}
		_ = st.Audit(ctx, "", "user.subscription", addr, *plan+" "+status)
		fmt.Println("subscription of", addr, "is now", status)
		return nil
	})
}
