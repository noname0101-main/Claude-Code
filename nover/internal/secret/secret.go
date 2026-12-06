// Package secret handles passwords, session/node tokens and one-time codes.
package secret

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"runtime"
	"strings"
	"unicode/utf8"

	"golang.org/x/crypto/argon2"
)

// Argon2id parameters (OWASP recommendation: 19 MiB, 2 passes, 1 lane).
const (
	argonMemory  = 19 * 1024
	argonTime    = 2
	argonThreads = 1
	argonKeyLen  = 32
	saltLen      = 16
)

// Password length limits (characters).
const (
	MinPasswordLen = 10
	MaxPasswordLen = 128
)

// ErrWeakPassword is returned for passwords outside the policy.
var ErrWeakPassword = fmt.Errorf("password must be %d to %d characters", MinPasswordLen, MaxPasswordLen)

// hashSlots bounds concurrent Argon2 computations (memory and CPU).
var hashSlots = make(chan struct{}, max(2, runtime.GOMAXPROCS(0)))

// CheckPolicy validates a new password.
func CheckPolicy(password, email string) error {
	n := utf8.RuneCountInString(password)
	if n < MinPasswordLen || n > MaxPasswordLen || !utf8.ValidString(password) {
		return ErrWeakPassword
	}
	if email != "" && strings.EqualFold(strings.TrimSpace(password), email) {
		return errors.New("password must not be your e-mail address")
	}
	return nil
}

func acquire(ctx context.Context) error {
	select {
	case hashSlots <- struct{}{}:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func release() { <-hashSlots }

// HashPassword returns an Argon2id PHC string.
func HashPassword(ctx context.Context, password string) (string, error) {
	salt := make([]byte, saltLen)
	if _, err := rand.Read(salt); err != nil {
		return "", err
	}
	if err := acquire(ctx); err != nil {
		return "", err
	}
	key := argon2.IDKey([]byte(password), salt, argonTime, argonMemory, argonThreads, argonKeyLen)
	release()
	enc := base64.RawStdEncoding
	return fmt.Sprintf("$argon2id$v=%d$m=%d,t=%d,p=%d$%s$%s", argon2.Version, argonMemory, argonTime, argonThreads,
		enc.EncodeToString(salt), enc.EncodeToString(key)), nil
}

// dummyHash is verified against when an account does not exist, so login
// takes the same time either way.
var dummyHash = func() string {
	h, _ := HashPassword(context.Background(), "nover-dummy-password-for-timing")
	return h
}()

// VerifyPassword checks a password against a PHC string. An empty hash
// verifies against a dummy hash and always fails.
func VerifyPassword(ctx context.Context, password, phc string) (bool, error) {
	if phc == "" {
		_, _ = VerifyPassword(ctx, password, dummyHash)
		return false, nil
	}
	parts := strings.Split(phc, "$")
	if len(parts) != 6 || parts[1] != "argon2id" {
		return false, errors.New("unsupported password hash")
	}
	var v int
	var m, t uint32
	var p uint8
	if _, err := fmt.Sscanf(parts[2], "v=%d", &v); err != nil || v != argon2.Version {
		return false, errors.New("unsupported argon2 version")
	}
	if _, err := fmt.Sscanf(parts[3], "m=%d,t=%d,p=%d", &m, &t, &p); err != nil || m > 1<<20 || t > 16 || p == 0 {
		return false, errors.New("bad argon2 parameters")
	}
	enc := base64.RawStdEncoding
	salt, err1 := enc.DecodeString(parts[4])
	want, err2 := enc.DecodeString(parts[5])
	if err1 != nil || err2 != nil || len(want) == 0 {
		return false, errors.New("bad password hash encoding")
	}
	if err := acquire(ctx); err != nil {
		return false, err
	}
	got := argon2.IDKey([]byte(password), salt, t, m, p, uint32(len(want)))
	release()
	return subtle.ConstantTimeCompare(got, want) == 1, nil
}

// NeedsRehash reports whether a hash uses outdated parameters.
func NeedsRehash(phc string) bool {
	return !strings.HasPrefix(phc, fmt.Sprintf("$argon2id$v=%d$m=%d,t=%d,p=%d$", argon2.Version, argonMemory, argonTime, argonThreads))
}

// Token prefixes.
const (
	SessionPrefix = "nvs_"
	NodePrefix    = "nvn_"
	AdminPrefix   = "nva_"
	WebPrefix     = "nvw_" // customer panel sessions
)

// NewToken returns a random token with the prefix and its storage hash.
func NewToken(prefix string) (token string, hash []byte, err error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", nil, err
	}
	token = prefix + base64.RawURLEncoding.EncodeToString(b)
	return token, HashToken(token), nil
}

// HashToken returns the storage hash of a token or code.
func HashToken(token string) []byte {
	h := sha256.Sum256([]byte(token))
	return h[:]
}

// ValidTokenFormat reports whether s looks like a token with the prefix
// (cheap pre-check before any database lookup).
func ValidTokenFormat(s, prefix string) bool {
	if !strings.HasPrefix(s, prefix) || len(s) != len(prefix)+43 {
		return false
	}
	_, err := base64.RawURLEncoding.DecodeString(s[len(prefix):])
	return err == nil
}

// codeAlphabet avoids look-alike characters (0/O, 1/I/L).
const codeAlphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

// CodeLen is the length of e-mailed one-time codes (~49 bits).
const CodeLen = 10

// NewCode returns a random one-time code and its storage hash.
func NewCode() (string, []byte, error) {
	code, err := randomCode(CodeLen)
	if err != nil {
		return "", nil, err
	}
	return code, HashCode(code), nil
}

// randomCode returns n random characters of codeAlphabet.
func randomCode(n int) (string, error) {
	b := make([]byte, n)
	out := make([]byte, n)
	limit := byte(256 - 256%len(codeAlphabet))
	for i := 0; i < n; {
		if _, err := rand.Read(b); err != nil {
			return "", err
		}
		for _, c := range b {
			if c < limit && i < n { // rejection sampling: no modulo bias
				out[i] = codeAlphabet[int(c)%len(codeAlphabet)]
				i++
			}
		}
	}
	return string(out), nil
}

// HashCode normalises user input (case, spaces, dashes) and hashes it.
func HashCode(input string) []byte {
	s := strings.ToUpper(strings.NewReplacer(" ", "", "-", "").Replace(strings.TrimSpace(input)))
	return HashToken("code:" + s)
}

// RedeemCodeLen is the length of a redeemable subscription code (~79 bits),
// shown in groups of four: XXXX-XXXX-XXXX-XXXX.
const RedeemCodeLen = 16

// NewRedeemCode returns a random redeemable code (grouped), its storage
// hash and its last four characters (to find it again).
func NewRedeemCode() (code string, hash []byte, hint string, err error) {
	raw, err := randomCode(RedeemCodeLen)
	if err != nil {
		return "", nil, "", err
	}
	var b strings.Builder
	for i := 0; i < len(raw); i += 4 {
		if i > 0 {
			b.WriteByte('-')
		}
		b.WriteString(raw[i : i+4])
	}
	return b.String(), HashRedeemCode(raw), raw[len(raw)-4:], nil
}

// HashRedeemCode normalises a typed redeemable code and hashes it. Input
// that cannot be a code hashes to a value no code has.
func HashRedeemCode(input string) []byte {
	s := strings.ToUpper(strings.NewReplacer(" ", "", "-", "").Replace(strings.TrimSpace(input)))
	return HashToken("redeem:" + s)
}
