package main

import (
	"bufio"
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"os/user"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"golang.org/x/term"
	"rsc.io/qr"

	"github.com/noname0101-main/Claude-Code/nover/internal/api"
	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/securefile"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/totp"
)

// ----------------------------------------------------------- admin-2fa

func adminTOTPCmd(args []string) error {
	fs := flag.NewFlagSet("admin-2fa", flag.ExitOnError)
	email := fs.String("email", "", "administrator e-mail address")
	off := fs.Bool("off", false, "turn two-step sign-in off")
	_ = fs.Parse(args)
	addr, ok := api.NormalizeEmail(*email)
	if !ok {
		return errors.New("-email: a valid e-mail address is required")
	}
	return withStore(func(ctx context.Context, st *store.Store) error {
		return adminTOTP(ctx, st, addr, *off, bufio.NewReader(os.Stdin), os.Stdout)
	})
}

// adminTOTP sets up two-step sign-in for the administrator addr: it shows
// a new key (as a QR code and as text) and saves it once the user has typed
// a code from the app. With off it removes the key. Either way the
// account's dashboard sessions end.
func adminTOTP(ctx context.Context, st *store.Store, addr string, off bool, in *bufio.Reader, out io.Writer) error {
	u, err := st.UserByEmail(ctx, addr)
	if errors.Is(err, store.ErrNotFound) {
		return fmt.Errorf("no account with the e-mail address %s", addr)
	}
	if err != nil {
		return err
	}
	if u.Role != "admin" {
		return fmt.Errorf("%s is not an administrator", addr)
	}
	if off {
		if !u.TOTP {
			fmt.Fprintln(out, "Two-step sign-in is already off for", addr+".")
			return nil
		}
		if err := st.SetTOTP(ctx, u.ID, nil); err != nil {
			return err
		}
		if err := st.DeleteSessionsOfKind(ctx, u.ID, "admin"); err != nil {
			return err
		}
		_ = st.Audit(ctx, "", "admin.totp.off", addr, "command line")
		fmt.Fprintln(out, "Two-step sign-in is off for", addr+", and its dashboard sessions are signed out.")
		fmt.Fprintln(out, "The dashboard on the public address refuses this account until it is set up again.")
		return nil
	}
	key, err := totp.NewSecret()
	if err != nil {
		return err
	}
	fmt.Fprintln(out, "Two-step sign-in for", addr)
	fmt.Fprintln(out)
	fmt.Fprintln(out, "1. Open an authenticator app on your phone (Google Authenticator, Microsoft")
	fmt.Fprintln(out, "   Authenticator, 1Password, Bitwarden, Aegis, ...) and add an account.")
	fmt.Fprintln(out, "2. Scan this QR code:")
	fmt.Fprintln(out)
	if err := terminalQR(out, totp.URI(key, "NOVER", addr)); err != nil {
		fmt.Fprintln(out, "   (the QR code could not be drawn:", err.Error()+")")
	}
	fmt.Fprintln(out)
	fmt.Fprintln(out, "   No QR code above, or it does not scan? Choose \"enter a setup key\" in the")
	fmt.Fprintln(out, "   app and type this key (time based, 6 digits, 30 seconds):")
	fmt.Fprintln(out)
	fmt.Fprintln(out, "   ", totp.GroupedSecret(key))
	fmt.Fprintln(out)
	fmt.Fprintln(out, "3. Type the 6-digit code the app shows, to check that it works.")
	for range 3 {
		fmt.Fprint(out, "Code: ")
		line, err := in.ReadString('\n')
		if strings.TrimSpace(line) == "" && err != nil {
			return errors.New("no code entered; nothing was changed")
		}
		step, ok := totp.Verify(key, line, time.Now())
		if !ok {
			fmt.Fprintln(out, "That code does not match. Type the code the app shows now; if it keeps")
			fmt.Fprintln(out, "failing, check that the phone's clock is set automatically.")
			continue
		}
		if err := st.SetTOTP(ctx, u.ID, key); err != nil {
			return err
		}
		if _, err := st.UseTOTPStep(ctx, u.ID, step); err != nil {
			return err
		}
		if err := st.DeleteSessionsOfKind(ctx, u.ID, "admin"); err != nil {
			return err
		}
		detail := "set up"
		if u.TOTP {
			detail = "replaced"
		}
		_ = st.Audit(ctx, "", "admin.totp.on", addr, "command line, "+detail)
		fmt.Fprintln(out)
		fmt.Fprintln(out, "Done. Sign in to the dashboard with your password and then a code from the app.")
		fmt.Fprintln(out, "Lost the phone? Run this command again (a new key), or with -off.")
		return nil
	}
	return errors.New("three codes did not match; nothing was changed. Run the command again")
}

// terminalQR draws text as a QR code with ANSI colours (dark on light,
// whatever the terminal's own colours), two rows per line.
func terminalQR(w io.Writer, text string) error {
	c, err := qr.Encode(text, qr.M)
	if err != nil {
		return err
	}
	const quiet = 4
	n := c.Size + 2*quiet
	dark := func(x, y int) bool {
		x, y = x-quiet, y-quiet
		return x >= 0 && y >= 0 && x < c.Size && y < c.Size && c.Black(x, y)
	}
	var b strings.Builder
	for y := 0; y < n; y += 2 {
		b.WriteString("   ")
		for x := 0; x < n; x++ {
			fg, bg := "97", "107" // white
			if dark(x, y) {
				fg = "30"
			}
			if y+1 < n && dark(x, y+1) {
				bg = "40"
			}
			// Upper half block: the top module in the foreground colour,
			// the bottom one in the background colour.
			fmt.Fprintf(&b, "\x1b[%s;%sm▀", fg, bg)
		}
		b.WriteString("\x1b[0m\n")
	}
	_, err = io.WriteString(w, b.String())
	return err
}

// ----------------------------------------------------------- stripe-setup

func stripeSetupCmd(args []string) error {
	fs := flag.NewFlagSet("stripe-setup", flag.ExitOnError)
	o := stripeSetupOpts{UID: -1, GID: -1}
	fs.StringVar(&o.EnvFile, "env", "/etc/nover/api.env", "the API's environment file")
	fs.StringVar(&o.Dir, "dir", "/etc/nover/stripe", "where to save the Stripe keys")
	owner := fs.String("user", "nover-api", "the user the API runs as; it owns the saved keys")
	restart := fs.Bool("restart", true, "restart the nover-api service afterwards")
	_ = fs.Parse(args)
	if os.Geteuid() != 0 {
		return errors.New("run it as root: sudo nover-api stripe-setup")
	}
	usr, err := user.Lookup(*owner)
	if err != nil {
		return fmt.Errorf("-user: %w", err)
	}
	if o.UID, err = strconv.Atoi(usr.Uid); err != nil {
		return err
	}
	if o.GID, err = strconv.Atoi(usr.Gid); err != nil {
		return err
	}
	in := bufio.NewReader(os.Stdin)
	readKey := func() (string, error) {
		if fd := int(os.Stdin.Fd()); term.IsTerminal(fd) {
			b, err := term.ReadPassword(fd)
			fmt.Println()
			return strings.TrimSpace(string(b)), err
		}
		line, err := in.ReadString('\n')
		if strings.TrimSpace(line) != "" {
			err = nil
		}
		return strings.TrimSpace(line), err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	if err := stripeSetup(ctx, o, in, readKey, os.Stdout, billing.New); err != nil {
		return err
	}
	if !*restart {
		fmt.Println("Restart the API to use the keys: systemctl restart nover-api")
		return nil
	}
	fmt.Println("Restarting nover-api ...")
	cmd := exec.CommandContext(ctx, "systemctl", "restart", "nover-api")
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("the keys are saved, but the restart failed (%w); run: systemctl restart nover-api", err)
	}
	fmt.Println("Done. Check the status with: systemctl status nover-api")
	return nil
}

type stripeSetupOpts struct {
	EnvFile string // the API's environment file, updated with NOVER_STRIPE_DIR
	Dir     string // where the keys are saved
	UID     int    // owner of the saved files; -1 leaves it
	GID     int
}

// stripeSetup connects a Stripe account: it checks the secret key,
// creates the webhook endpoint and customer portal configuration, and saves
// what the API needs in o.Dir.
func stripeSetup(ctx context.Context, o stripeSetupOpts, in *bufio.Reader, readKey func() (string, error),
	out io.Writer, newClient func(string) (*billing.Client, error)) error {
	vars, err := readEnvFile(o.EnvFile)
	if err != nil {
		return err
	}
	publicURL := strings.TrimRight(vars["NOVER_PUBLIC_URL"], "/")
	if !strings.HasPrefix(publicURL, "https://") {
		return fmt.Errorf("%s: NOVER_PUBLIC_URL must be the API's https:// address; Stripe sends events there", o.EnvFile)
	}
	websiteURL := strings.TrimRight(vars["NOVER_WEBSITE_URL"], "/")

	fmt.Fprintln(out, "This connects NOVER to a Stripe account for card payments.")
	fmt.Fprintln(out)
	fmt.Fprintln(out, "You need the account's secret key: in the Stripe dashboard, Developers, API keys,")
	fmt.Fprintln(out, "Secret key (sk_...). Start with the test key (sk_test_...): nothing is charged")
	fmt.Fprintln(out, "in test mode. Run this command again with the live key when you are ready to sell.")
	fmt.Fprintln(out, "The key is not shown while you paste it.")
	fmt.Fprintln(out)
	fmt.Fprint(out, "Stripe secret key: ")
	key, err := readKey()
	if err != nil && key == "" {
		return fmt.Errorf("reading the key: %w", err)
	}
	if !billing.ValidKey(key) {
		return errors.New("that is not a Stripe secret key (sk_test_..., sk_live_..., or a restricted rk_ key); nothing was changed")
	}
	c, err := newClient(key)
	if err != nil {
		return err
	}
	acct, err := c.Account(ctx)
	if err != nil {
		return fmt.Errorf("the key was refused by Stripe: %w", err)
	}
	name := acct.Settings.Dashboard.DisplayName
	if name == "" {
		name = acct.ID
	}
	fmt.Fprintf(out, "Stripe account: %s (%s, %s)\n", name, acct.ID, strings.ToUpper(acct.Country))
	if c.TestMode() {
		fmt.Fprintln(out, "Mode: TEST. Payments are simulated; use the card 4242 4242 4242 4242.")
	} else {
		fmt.Fprintln(out, "Mode: LIVE. Customers pay real money.")
		if !acct.ChargesEnabled {
			fmt.Fprintln(out, "Note: this account cannot take payments yet. Finish its activation in the Stripe")
			fmt.Fprintln(out, "dashboard first; until then, purchases fail.")
		}
		fmt.Fprint(out, "Type LIVE to continue: ")
		line, _ := in.ReadString('\n')
		if strings.TrimSpace(line) != "LIVE" {
			return errors.New("stopped; nothing was changed")
		}
	}

	webhookURL := publicURL + "/v1/stripe/webhook"
	old, err := c.WebhookEndpoints(ctx)
	if err != nil {
		return fmt.Errorf("listing webhook endpoints: %w", err)
	}
	for _, e := range old {
		if e.URL != webhookURL {
			continue
		}
		// Made by an earlier run of this command: its signing secret is
		// replaced below, so its events would only be refused.
		if err := c.DeleteWebhookEndpoint(ctx, e.ID); err != nil {
			return fmt.Errorf("removing the old webhook endpoint %s: %w", e.ID, err)
		}
		fmt.Fprintln(out, "Removed the earlier webhook endpoint", e.ID, "for", webhookURL)
	}
	privacyURL := ""
	if websiteURL != "" {
		privacyURL = websiteURL + "/privatliv"
	}
	set, err := c.SetUp(ctx, webhookURL, publicURL+"/konto/", privacyURL, publicURL+"/konto/vilkaar")
	if err != nil {
		if set.WebhookID != "" {
			_ = c.DeleteWebhookEndpoint(ctx, set.WebhookID)
		}
		return fmt.Errorf("setting up Stripe: %w; nothing was saved", err)
	}
	fmt.Fprintln(out, "Created the webhook endpoint", set.WebhookID, "and the customer portal", set.PortalConfig)

	if err := os.MkdirAll(o.Dir, 0o700); err != nil {
		return err
	}
	if err := os.Chmod(o.Dir, 0o700); err != nil {
		return err
	}
	if o.UID >= 0 {
		if err := os.Chown(o.Dir, o.UID, o.GID); err != nil {
			return err
		}
	}
	for name, v := range map[string]string{"secret-key": key, "webhook-secret": set.WebhookSecret, "portal-config": set.PortalConfig} {
		if err := writePrivate(filepath.Join(o.Dir, name), v+"\n", o.UID, o.GID); err != nil {
			return err
		}
	}
	if err := setEnvVar(o.EnvFile, "NOVER_STRIPE_DIR", o.Dir); err != nil {
		return err
	}
	fmt.Fprintln(out, "Saved the keys in", o.Dir, "and set NOVER_STRIPE_DIR in", o.EnvFile)
	fmt.Fprintln(out)
	fmt.Fprintln(out, "Next, in the admin dashboard (Settings): fill in the seller details, check the")
	fmt.Fprintln(out, "plans and prices, and open sales.")
	return nil
}

// writePrivate writes a file that only its owner can read, atomically:
// mode 0600 on Unix, an owner-only DACL on Windows, both from creation.
func writePrivate(path, content string, uid, gid int) error {
	tmp, err := securefile.CreateTemp(filepath.Dir(path), "."+filepath.Base(path)+"-", securefile.OwnerAndSystem)
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if uid >= 0 {
		if err := tmp.Chown(uid, gid); err != nil {
			tmp.Close()
			return err
		}
	}
	if _, err := tmp.WriteString(content); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}

// readEnvFile reads KEY=VALUE lines, as systemd's EnvironmentFile does
// for the simple cases (comments, blank lines, quoted values).
func readEnvFile(path string) (map[string]string, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	vars := map[string]string{}
	for _, line := range strings.Split(string(b), "\n") {
		line = strings.TrimSpace(line)
		if line == "" || line[0] == '#' || line[0] == ';' {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		v = strings.TrimSpace(v)
		if len(v) >= 2 && (v[0] == '"' || v[0] == '\'') && v[len(v)-1] == v[0] {
			v = v[1 : len(v)-1]
		}
		vars[strings.TrimSpace(k)] = v
	}
	return vars, nil
}

// setEnvVar sets key=value in an environment file, replacing an earlier
// line for key, and keeps the file's mode and owner.
func setEnvVar(path, key, value string) error {
	fi, err := os.Stat(path)
	if err != nil {
		return err
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	lines := strings.Split(strings.TrimRight(string(b), "\n"), "\n")
	set := false
	for i, line := range lines {
		k, _, ok := strings.Cut(strings.TrimSpace(line), "=")
		if ok && strings.TrimSpace(k) == key {
			if set {
				lines[i] = "# " + line + "  (replaced by nover-api stripe-setup)"
				continue
			}
			lines[i], set = key+"="+value, true
		}
	}
	if !set {
		lines = append(lines, key+"="+value)
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), "."+filepath.Base(path)+"-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := tmp.Chmod(fi.Mode().Perm()); err != nil {
		tmp.Close()
		return err
	}
	if st, ok := fileOwner(fi); ok {
		_ = tmp.Chown(st.uid, st.gid)
	}
	if _, err := tmp.WriteString(strings.Join(lines, "\n") + "\n"); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}
