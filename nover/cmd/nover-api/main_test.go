package main

import (
	"context"
	"crypto/sha256"
	"strings"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

func TestSetPassword(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	old, err := secret.HashPassword(ctx, "old-password-123")
	if err != nil {
		t.Fatal(err)
	}
	u, err := st.CreateUser(ctx, "owner@example.com", old, "admin")
	if err != nil {
		t.Fatal(err)
	}
	h := sha256.Sum256([]byte("token"))
	for _, kind := range []string{"app", "admin"} {
		if _, err := st.CreateSession(ctx, u.ID, kind, "test", h[:], time.Now().Add(time.Hour)); err != nil {
			t.Fatal(err)
		}
		h[0]++
	}

	if err := setPassword(ctx, st, "owner@example.com", "new-password-456"); err != nil {
		t.Fatal(err)
	}
	got, err := st.UserByID(ctx, u.ID)
	if err != nil {
		t.Fatal(err)
	}
	for pw, want := range map[string]bool{"new-password-456": true, "old-password-123": false} {
		if ok, err := secret.VerifyPassword(ctx, pw, got.PasswordHash); err != nil || ok != want {
			t.Errorf("VerifyPassword(%q) = %v, %v; want %v", pw, ok, err, want)
		}
	}
	for _, kind := range []string{"app", "admin"} {
		if s, err := st.ListSessions(ctx, u.ID, kind); err != nil || len(s) != 0 {
			t.Errorf("%s sessions after the change: %d, %v; want none", kind, len(s), err)
		}
	}

	if err := setPassword(ctx, st, "nobody@example.com", "new-password-456"); err == nil || !strings.Contains(err.Error(), "no account") {
		t.Errorf("unknown account: err = %v", err)
	}
}
