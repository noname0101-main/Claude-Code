package secret

import (
	"bytes"
	"context"
	"strings"
	"testing"
)

func TestPasswordRoundTrip(t *testing.T) {
	ctx := context.Background()
	h, err := HashPassword(ctx, "correct horse battery")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(h, "$argon2id$v=19$m=19456,t=2,p=1$") || NeedsRehash(h) {
		t.Fatalf("hash %q", h)
	}
	if ok, err := VerifyPassword(ctx, "correct horse battery", h); !ok || err != nil {
		t.Fatal("correct password rejected")
	}
	if ok, _ := VerifyPassword(ctx, "correct horse batterY", h); ok {
		t.Fatal("wrong password accepted")
	}
	if ok, _ := VerifyPassword(ctx, "anything", ""); ok {
		t.Fatal("empty hash accepted")
	}
	h2, _ := HashPassword(ctx, "correct horse battery")
	if h == h2 {
		t.Fatal("salt not random")
	}
	for _, bad := range []string{"$argon2i$v=19$m=1,t=1,p=1$AA$AA", "$argon2id$v=19$m=99999999,t=1,p=1$AA$AA", "plaintext"} {
		if ok, err := VerifyPassword(ctx, "x", bad); ok || err == nil {
			t.Fatalf("accepted %q", bad)
		}
	}
}

func TestPolicy(t *testing.T) {
	for pw, ok := range map[string]bool{
		"short":                  false,
		"exactly10!":             true,
		strings.Repeat("a", 128): true,
		strings.Repeat("a", 129): false,
		"æøåæøåæøåæ":             true,
		"me@example.com":         false,
	} {
		if err := CheckPolicy(pw, "me@example.com"); (err == nil) != ok {
			t.Errorf("%q: %v", pw, err)
		}
	}
}

func TestTokensAndCodes(t *testing.T) {
	tok, h, err := NewToken(SessionPrefix)
	if err != nil || !ValidTokenFormat(tok, SessionPrefix) || string(HashToken(tok)) != string(h) {
		t.Fatal("token")
	}
	if ValidTokenFormat(tok, NodePrefix) || ValidTokenFormat(tok+"x", SessionPrefix) {
		t.Fatal("format check too lax")
	}
	seen := map[string]bool{}
	for range 200 {
		c, ch, err := NewCode()
		if err != nil || len(c) != CodeLen || seen[c] {
			t.Fatal("code")
		}
		seen[c] = true
		for _, r := range c {
			if !strings.ContainsRune(codeAlphabet, r) {
				t.Fatalf("bad char in %q", c)
			}
		}
		spaced := strings.ToLower(c[:5]) + " - " + c[5:]
		if string(HashCode(spaced)) != string(ch) {
			t.Fatal("code normalisation")
		}
	}
}

func TestRedeemCode(t *testing.T) {
	code, hash, hint, err := NewRedeemCode()
	if err != nil {
		t.Fatal(err)
	}
	if len(code) != 19 || code[4] != '-' || code[9] != '-' || code[14] != '-' || hint != code[15:] {
		t.Fatalf("format: %q hint %q", code, hint)
	}
	for _, typed := range []string{code, strings.ToLower(code), strings.ReplaceAll(code, "-", " "), " " + strings.ReplaceAll(code, "-", "") + " "} {
		if !bytes.Equal(HashRedeemCode(typed), hash) {
			t.Errorf("%q does not match", typed)
		}
	}
	if bytes.Equal(HashRedeemCode(code), HashCode(code)) {
		t.Fatal("redeem codes and e-mail codes share a hash space")
	}
	other, _, _, _ := NewRedeemCode()
	if other == code {
		t.Fatal("two equal codes")
	}
}
