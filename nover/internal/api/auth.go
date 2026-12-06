package api

import (
	"context"
	"errors"
	"net/http"
	"net/mail"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

const codeTTL = 30 * time.Minute

// authCtx is the authenticated caller.
type authCtx struct {
	user    store.User
	session store.Session
}

// authed wraps a handler that needs an app session.
func (s *Server) authed(h func(http.ResponseWriter, *http.Request, *authCtx)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		tok, ok := bearer(r)
		if !ok || !secret.ValidTokenFormat(tok, secret.SessionPrefix) {
			writeError(w, http.StatusUnauthorized, "unauthorized", "Please sign in.")
			return
		}
		sess, u, err := s.st.SessionByToken(r.Context(), secret.HashToken(tok), "app", s.cfg.SessionIdle)
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusUnauthorized, "unauthorized", "Your session has ended. Please sign in again.")
			return
		}
		if err != nil {
			s.internal(w, r, err)
			return
		}
		h(w, r, &authCtx{user: u, session: sess})
	}
}

func bearer(r *http.Request) (string, bool) {
	h := r.Header.Get("Authorization")
	if len(h) < 8 || !strings.EqualFold(h[:7], "bearer ") {
		return "", false
	}
	return strings.TrimSpace(h[7:]), true
}

// NormalizeEmail trims and lower-cases an address and checks its syntax.
func NormalizeEmail(s string) (string, bool) {
	s = strings.ToLower(strings.TrimSpace(s))
	if len(s) < 3 || len(s) > 254 {
		return "", false
	}
	a, err := mail.ParseAddress(s)
	if err != nil || a.Address != s || !strings.Contains(s[strings.LastIndexByte(s, '@')+1:], ".") {
		return "", false
	}
	return s, true
}

func cleanClientName(s string) string {
	s = strings.TrimSpace(s)
	s = strings.Map(func(r rune) rune {
		if r < 32 || r == 127 {
			return -1
		}
		return r
	}, s)
	if utf8.RuneCountInString(s) > 64 {
		s = string([]rune(s)[:64])
	}
	return s
}

type userJSON struct {
	ID            string    `json:"id"`
	Email         string    `json:"email"`
	EmailVerified bool      `json:"email_verified"`
	Role          string    `json:"role"`
	CreatedAt     time.Time `json:"created_at"`
}

func toUserJSON(u store.User) userJSON {
	return userJSON{ID: u.ID, Email: u.Email, EmailVerified: u.EmailVerifiedAt != nil, Role: u.Role, CreatedAt: u.CreatedAt}
}

type sessionJSON struct {
	Token     string    `json:"token"`
	ExpiresAt time.Time `json:"expires_at"`
}

// newSession creates an app session and returns its token.
func (s *Server) newSession(ctx context.Context, userID, clientName string) (sessionJSON, error) {
	tok, hash, err := secret.NewToken(secret.SessionPrefix)
	if err != nil {
		return sessionJSON{}, err
	}
	exp := time.Now().Add(s.cfg.SessionTTL).UTC().Truncate(time.Second)
	if _, err := s.st.CreateSession(ctx, userID, "app", cleanClientName(clientName), hash, exp); err != nil {
		return sessionJSON{}, err
	}
	return sessionJSON{Token: tok, ExpiresAt: exp}, nil
}

type credentials struct {
	Email      string `json:"email"`
	Password   string `json:"password"`
	ClientName string `json:"client_name"`
}

func (s *Server) register(w http.ResponseWriter, r *http.Request) {
	if !s.cfg.AllowRegistration {
		writeError(w, http.StatusForbidden, "forbidden", "Sign-up is closed.")
		return
	}
	var in credentials
	if !readJSON(w, r, &in) {
		return
	}
	email, ok := NormalizeEmail(in.Email)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_request", "Please enter a valid e-mail address.")
		return
	}
	if err := secret.CheckPolicy(in.Password, email); err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "Password must be 10 to 128 characters and not your e-mail address.")
		return
	}
	// Counted after validation: only attempts that cost a password hash
	// (or probe for an existing address) use up the budget.
	if ok, wait := s.rl.registerIP.Allow(s.clientIP(r).String()); !ok {
		s.rateLimited(w, wait)
		return
	}
	u, err := s.createAccount(r.Context(), email, in.Password)
	if errors.Is(err, store.ErrConflict) {
		writeError(w, http.StatusConflict, "email_taken", "An account with this e-mail already exists.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	sess, err := s.newSession(r.Context(), u.ID, in.ClientName)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"user": toUserJSON(u), "session": sess})
}

// createAccount creates a customer account (with the sign-up trial, if
// configured) and e-mails a confirmation code. The caller has checked the
// address and the password policy.
func (s *Server) createAccount(ctx context.Context, email, password string) (store.User, error) {
	hash, err := secret.HashPassword(ctx, password)
	if err != nil {
		return store.User{}, err
	}
	u, err := s.st.CreateUser(ctx, email, hash, "user")
	if err != nil {
		return store.User{}, err
	}
	if s.cfg.TrialDays > 0 {
		end := time.Now().Add(time.Duration(s.cfg.TrialDays) * 24 * time.Hour)
		if err := s.st.SetSubscription(ctx, u.ID, "standard", "active", &end, "trial", ""); err != nil {
			return store.User{}, err
		}
	}
	s.sendCode(u, "verify_email")
	return u, nil
}

func (s *Server) login(w http.ResponseWriter, r *http.Request) {
	var in credentials
	if !readJSON(w, r, &in) {
		return
	}
	email, _ := NormalizeEmail(in.Email)
	if ok, wait := s.rl.loginIP.Allow(s.clientIP(r).String()); !ok {
		s.rateLimited(w, wait)
		return
	}
	if ok, wait := s.rl.loginEmail.Allow(email); !ok {
		s.rateLimited(w, wait)
		return
	}
	u, err := s.st.UserByEmail(r.Context(), email)
	if err != nil && !errors.Is(err, store.ErrNotFound) {
		s.internal(w, r, err)
		return
	}
	ok, err := secret.VerifyPassword(r.Context(), in.Password, u.PasswordHash) // empty hash: dummy check
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if !ok || u.ID == "" {
		writeError(w, http.StatusUnauthorized, "invalid_credentials", "Wrong e-mail or password.")
		return
	}
	if u.DisabledAt != nil {
		writeError(w, http.StatusForbidden, "forbidden", "This account is disabled.")
		return
	}
	if secret.NeedsRehash(u.PasswordHash) {
		if h, err := secret.HashPassword(r.Context(), in.Password); err == nil {
			_ = s.st.SetPassword(r.Context(), u.ID, h)
		}
	}
	sess, err := s.newSession(r.Context(), u.ID, in.ClientName)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"user": toUserJSON(u), "session": sess})
}

func (s *Server) logout(w http.ResponseWriter, r *http.Request, a *authCtx) {
	if err := s.st.DeleteSession(r.Context(), a.user.ID, a.session.ID); err != nil && !errors.Is(err, store.ErrNotFound) {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// sendCode creates a one-time code and e-mails it in the background.
func (s *Server) sendCode(u store.User, purpose string) {
	s.background("send "+purpose, func(ctx context.Context) error {
		code, hash, err := secret.NewCode()
		if err != nil {
			return err
		}
		if err := s.st.CreateCode(ctx, u.ID, purpose, hash, codeTTL); err != nil {
			return err
		}
		subject, body := codeMail(purpose, code)
		return s.mail.Send(ctx, u.Email, subject, body)
	})
}

func (s *Server) resetRequest(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Email string `json:"email"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	email, valid := NormalizeEmail(in.Email)
	if ok, wait := s.rl.resetIP.Allow(s.clientIP(r).String()); !ok {
		s.rateLimited(w, wait)
		return
	}
	if !valid {
		writeError(w, http.StatusBadRequest, "bad_request", "Please enter a valid e-mail address.")
		return
	}
	s.startReset(email)
	w.WriteHeader(http.StatusAccepted)
}

// startReset e-mails a password reset code if the account exists. Callers
// answer the same either way; the work happens after the response, so
// timing reveals nothing either.
func (s *Server) startReset(email string) {
	if ok, _ := s.rl.resetEmail.Allow(email); !ok {
		return
	}
	s.background("reset lookup", func(ctx context.Context) error {
		u, err := s.st.UserByEmail(ctx, email)
		if errors.Is(err, store.ErrNotFound) {
			return nil
		}
		if err != nil {
			return err
		}
		if u.DisabledAt == nil {
			s.sendCode(u, "reset_password")
		}
		return nil
	})
}

func (s *Server) resetConfirm(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Email       string `json:"email"`
		Code        string `json:"code"`
		NewPassword string `json:"new_password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	email, _ := NormalizeEmail(in.Email)
	if ok, wait := s.rl.confirmIP.Allow(s.clientIP(r).String()); !ok {
		s.rateLimited(w, wait)
		return
	}
	if ok, wait := s.rl.confirmEmail.Allow(email); !ok {
		s.rateLimited(w, wait)
		return
	}
	if err := secret.CheckPolicy(in.NewPassword, email); err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "Password must be 10 to 128 characters and not your e-mail address.")
		return
	}
	err := s.finishReset(r.Context(), email, in.Code, in.NewPassword)
	if errors.Is(err, errInvalidCode) {
		writeError(w, http.StatusBadRequest, "invalid_code", "The code is wrong or has expired. Request a new one.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

var errInvalidCode = errors.New("invalid or expired code")

// finishReset sets a new password with a reset code and signs the account
// out everywhere. The caller has rate limited the attempt and checked the
// password policy.
func (s *Server) finishReset(ctx context.Context, email, code, password string) error {
	u, err := s.st.UserByEmail(ctx, email)
	if errors.Is(err, store.ErrNotFound) {
		return errInvalidCode
	}
	if err != nil {
		return err
	}
	ok, err := s.st.ConsumeCode(ctx, u.ID, "reset_password", secret.HashCode(code))
	if err != nil {
		return err
	}
	if !ok || u.DisabledAt != nil {
		return errInvalidCode
	}
	hash, err := secret.HashPassword(ctx, password)
	if err != nil {
		return err
	}
	if err := s.st.SetPassword(ctx, u.ID, hash); err != nil {
		return err
	}
	_ = s.st.SetEmailVerified(ctx, u.ID) // the code proved ownership
	return s.st.DeleteSessions(ctx, u.ID, "")
}
