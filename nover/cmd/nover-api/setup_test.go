package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base32"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/billing/billingtest"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
	"github.com/noname0101-main/Claude-Code/nover/internal/totp"
)

func TestStripeSetup(t *testing.T) {
	fake := billingtest.New()
	defer fake.Close()
	tmp := t.TempDir()
	envFile := filepath.Join(tmp, "api.env")
	if err := os.WriteFile(envFile, []byte("# NOVER API\nNOVER_PUBLIC_URL=\"https://api.example.com/\"\nNOVER_WEBSITE_URL=https://example.com\nNOVER_STRIPE_DIR=/old\n"), 0o640); err != nil {
		t.Fatal(err)
	}
	envBefore, err := os.Stat(envFile)
	if err != nil {
		t.Fatal(err)
	}
	// Unix mode bits say who may read a file; on Windows its ACL does, and
	// Go reports every writable file as 0666.
	unixModes := runtime.GOOS != "windows"
	// An endpoint from an earlier run, and one for another address.
	fake.Endpoints["we_old"] = "https://api.example.com/v1/stripe/webhook"
	fake.Endpoints["we_other"] = "https://shop.example.com/hook"
	dir := filepath.Join(tmp, "stripe")
	o := stripeSetupOpts{EnvFile: envFile, Dir: dir, UID: -1, GID: -1}
	newClient := func(key string) (*billing.Client, error) {
		c, err := billing.New(key)
		if err != nil {
			return nil, err
		}
		return c.WithBaseURL(fake.URL), nil
	}
	run := func(key string) (string, error) {
		var out bytes.Buffer
		err := stripeSetup(context.Background(), o, bufio.NewReader(strings.NewReader("")),
			func() (string, error) { return key, nil }, &out, newClient)
		return out.String(), err
	}
	if _, err := run("pk_test_publishablekey"); err == nil || !strings.Contains(err.Error(), "not a Stripe secret key") {
		t.Fatal("publishable key accepted:", err)
	}
	out, err := run(billingtest.Key)
	if err != nil {
		t.Fatal(err, out)
	}
	if !strings.Contains(out, "Mode: TEST") || !strings.Contains(out, "we_old") {
		t.Fatal(out)
	}
	if _, ok := fake.Endpoints["we_old"]; ok {
		t.Fatal("old endpoint for the same address kept")
	}
	if _, ok := fake.Endpoints["we_other"]; !ok {
		t.Fatal("another address's endpoint removed")
	}
	if len(fake.Webhooks) != 1 || fake.Webhooks[0].Get("url") != "https://api.example.com/v1/stripe/webhook" {
		t.Fatal(fake.Webhooks)
	}
	pc := fake.PortalConfigs[0]
	if pc.Get("default_return_url") != "https://api.example.com/konto/" || pc.Get("business_profile[privacy_policy_url]") != "https://example.com/privatliv" ||
		pc.Get("business_profile[terms_of_service_url]") != "https://api.example.com/konto/vilkaar" {
		t.Fatal(pc)
	}
	for _, f := range []string{"secret-key", "webhook-secret", "portal-config"} {
		fi, err := os.Stat(filepath.Join(dir, f))
		if err != nil || (unixModes && fi.Mode().Perm() != 0o600) {
			t.Fatal(f, err)
		}
	}
	env, _ := os.ReadFile(envFile)
	if !strings.Contains(string(env), "NOVER_STRIPE_DIR="+dir+"\n") || strings.Contains(string(env), "=/old") || !strings.HasPrefix(string(env), "# NOVER API\n") {
		t.Fatal(string(env))
	}
	if fi, _ := os.Stat(envFile); fi.Mode() != envBefore.Mode() {
		t.Fatal("env file mode changed:", envBefore.Mode(), "->", fi.Mode())
	}
	// The API reads back what was saved.
	c, wh, portal, err := stripeConfig(dir)
	if err != nil || !c.TestMode() || wh != "whsec_fakesecret" || !strings.HasPrefix(portal, "bpc_") {
		t.Fatal(err, wh, portal)
	}
	if unixModes {
		if err := os.Chmod(filepath.Join(dir, "secret-key"), 0o644); err != nil {
			t.Fatal(err)
		}
		if _, _, _, err := stripeConfig(dir); err == nil || !strings.Contains(err.Error(), "chmod 600") {
			t.Fatal("readable key accepted:", err)
		}
	}

	// A live key needs LIVE typed.
	live := func(answer string) error {
		var out bytes.Buffer
		return stripeSetup(context.Background(), o, bufio.NewReader(strings.NewReader(answer)),
			func() (string, error) { return billingtest.LiveKey, nil }, &out, newClient)
	}
	before := len(fake.Webhooks)
	if err := live("yes\n"); err == nil || len(fake.Webhooks) != before {
		t.Fatal("live set up without LIVE typed:", err)
	}
	if err := live("LIVE\n"); err != nil {
		t.Fatal(err)
	}
	if len(fake.Endpoints) != 2 {
		t.Fatal("endpoints:", fake.Endpoints)
	}

	// The public address must be https.
	if err := os.WriteFile(envFile, []byte("NOVER_PUBLIC_URL=http://api.example.com\n"), 0o640); err != nil {
		t.Fatal(err)
	}
	if _, err := run(billingtest.Key); err == nil || !strings.Contains(err.Error(), "https://") {
		t.Fatal("http address accepted:", err)
	}
}

func TestAdminTOTPCommand(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	hash, _ := secret.HashPassword(ctx, "admin password")
	u, err := st.CreateUser(ctx, "root@example.com", hash, "admin")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.CreateUser(ctx, "user@example.com", hash, "user"); err != nil {
		t.Fatal(err)
	}
	h := [32]byte{1}
	for _, kind := range []string{"app", "admin"} {
		if _, err := st.CreateSession(ctx, u.ID, kind, "test", h[:], time.Now().Add(time.Hour)); err != nil {
			t.Fatal(err)
		}
		h[0]++
	}
	var out bytes.Buffer
	if err := adminTOTP(ctx, st, "user@example.com", false, bufio.NewReader(strings.NewReader("")), &out); err == nil {
		t.Fatal("set up for a user who is not an administrator")
	}
	// Wrong codes three times: nothing changes.
	out.Reset()
	if err := adminTOTP(ctx, st, "root@example.com", false, bufio.NewReader(strings.NewReader("1\n000000\n123456\n")), &out); err == nil {
		t.Fatal("wrong codes accepted")
	}
	if got, _ := st.UserByID(ctx, u.ID); got.TOTP {
		t.Fatal("TOTP saved after wrong codes")
	}
	// The key is shown; a code made from it is accepted. The input is fed
	// through a pipe, so the code can be computed after the key is shown.
	r, w, _ := os.Pipe()
	done := make(chan error, 1)
	out.Reset()
	var mu syncBuffer
	go func() { done <- adminTOTP(ctx, st, "root@example.com", false, bufio.NewReader(r), &mu) }()
	var key []byte
	keyRE := regexp.MustCompile(`(?m)^\s+((?:[A-Z2-7]{4} ){7}[A-Z2-7]{4})$`)
	for i := 0; i < 200 && key == nil; i++ {
		if m := keyRE.FindStringSubmatch(mu.String()); m != nil {
			key, _ = decodeGrouped(m[1])
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if key == nil {
		t.Fatal("no key shown:", mu.String())
	}
	if !strings.Contains(mu.String(), "\x1b[") {
		t.Fatal("no QR code drawn")
	}
	code := totp.Code(key, totp.Step(time.Now()))
	w.WriteString(code + "\n")
	if err := <-done; err != nil {
		t.Fatal(err, mu.String())
	}
	w.Close()
	got, _ := st.UserByID(ctx, u.ID)
	if !got.TOTP {
		t.Fatal("TOTP not saved")
	}
	// The code used to confirm cannot sign in.
	if ok, _ := st.UseTOTPStep(ctx, u.ID, totp.Step(time.Now())); ok {
		t.Fatal("confirmation code can be used again")
	}
	if s, _ := st.ListSessions(ctx, u.ID, "admin"); len(s) != 0 {
		t.Fatal("admin sessions kept")
	}
	if s, _ := st.ListSessions(ctx, u.ID, "app"); len(s) != 1 {
		t.Fatal("app sessions removed")
	}
	out.Reset()
	if err := adminTOTP(ctx, st, "root@example.com", true, nil, &out); err != nil {
		t.Fatal(err)
	}
	if got, _ := st.UserByID(ctx, u.ID); got.TOTP {
		t.Fatal("TOTP still on")
	}
}

// decodeGrouped reverses totp.GroupedSecret.
func decodeGrouped(s string) ([]byte, error) {
	return base32NoPad.DecodeString(strings.ReplaceAll(s, " ", ""))
}

var base32NoPad = base32.StdEncoding.WithPadding(base32.NoPadding)

// syncBuffer is a bytes.Buffer safe for one writer and one reader.
type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}
