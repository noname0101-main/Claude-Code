package api

import (
	"context"
	"errors"
	"net/http"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

type planJSON struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

type subscriptionJSON struct {
	Status           string     `json:"status"`
	Plan             *planJSON  `json:"plan"`
	CurrentPeriodEnd *time.Time `json:"current_period_end"`
}

// FreePlanID and FreePlanName describe the plan that free access (see
// Config.FreeAccess) gives. It has no row in the plans table and no end date.
const (
	FreePlanID   = "free"
	FreePlanName = "NOVER Gratis"
)

// subscriptionFor returns the subscription that decides the user's access:
// their own while it is active, otherwise the free plan while FreeAccess is
// on, otherwise their own (inactive or nil).
func (s *Server) subscriptionFor(ctx context.Context, userID string) (*store.Subscription, error) {
	sub, err := s.st.SubscriptionFor(ctx, userID)
	if err != nil || sub.Active() {
		return sub, err
	}
	if free, err := s.freeAccess(ctx); err != nil || !free {
		return sub, err
	}
	return &store.Subscription{
		UserID: userID,
		Plan:   store.Plan{ID: FreePlanID, Name: FreePlanName, MaxDevices: s.cfg.DefaultMaxDevices},
		Status: "active",
		Source: "free",
	}, nil
}

func (s *Server) maxDevices(sub *store.Subscription) int {
	if sub.Active() {
		return sub.Plan.MaxDevices
	}
	return s.cfg.DefaultMaxDevices
}

func toSubscriptionJSON(sub *store.Subscription) subscriptionJSON {
	if sub == nil {
		return subscriptionJSON{Status: "none"}
	}
	return subscriptionJSON{Status: sub.Status, Plan: &planJSON{ID: sub.Plan.ID, Name: sub.Plan.Name},
		CurrentPeriodEnd: sub.CurrentPeriodEnd}
}

func (s *Server) account(w http.ResponseWriter, r *http.Request, a *authCtx) {
	sub, err := s.subscriptionFor(r.Context(), a.user.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	n, err := s.st.CountDevices(r.Context(), a.user.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"user":         toUserJSON(a.user),
		"subscription": toSubscriptionJSON(sub),
		"limits":       map[string]int{"max_devices": s.maxDevices(sub)},
		"devices":      n,
	})
}

func (s *Server) verifyRequest(w http.ResponseWriter, r *http.Request, a *authCtx) {
	if ok, wait := s.rl.verifyUser.Allow(a.user.ID); !ok {
		s.rateLimited(w, wait)
		return
	}
	if a.user.EmailVerifiedAt == nil {
		s.sendCode(a.user, "verify_email")
	}
	w.WriteHeader(http.StatusAccepted)
}

func (s *Server) verifyConfirm(w http.ResponseWriter, r *http.Request, a *authCtx) {
	var in struct {
		Code string `json:"code"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if ok, wait := s.rl.verifyUser.Allow(a.user.ID); !ok {
		s.rateLimited(w, wait)
		return
	}
	ok, err := s.st.ConsumeCode(r.Context(), a.user.ID, "verify_email", secret.HashCode(in.Code))
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if !ok {
		writeError(w, http.StatusBadRequest, "invalid_code", "The code is wrong or has expired. Request a new one.")
		return
	}
	if err := s.st.SetEmailVerified(r.Context(), a.user.ID); err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// checkPassword verifies the caller's current password (rate limited).
func (s *Server) checkPassword(w http.ResponseWriter, r *http.Request, a *authCtx, password string) bool {
	if ok, wait := s.rl.loginEmail.Allow(a.user.Email); !ok {
		s.rateLimited(w, wait)
		return false
	}
	ok, err := secret.VerifyPassword(r.Context(), password, a.user.PasswordHash)
	if err != nil {
		s.internal(w, r, err)
		return false
	}
	if !ok {
		writeError(w, http.StatusUnauthorized, "invalid_credentials", "Your current password is wrong.")
		return false
	}
	return true
}

func (s *Server) changePassword(w http.ResponseWriter, r *http.Request, a *authCtx) {
	var in struct {
		Current string `json:"current_password"`
		New     string `json:"new_password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if err := secret.CheckPolicy(in.New, a.user.Email); err != nil {
		writeError(w, http.StatusBadRequest, "weak_password", "Password must be 10 to 128 characters and not your e-mail address.")
		return
	}
	if !s.checkPassword(w, r, a, in.Current) {
		return
	}
	hash, err := secret.HashPassword(r.Context(), in.New)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if err := s.st.SetPassword(r.Context(), a.user.ID, hash); err != nil {
		s.internal(w, r, err)
		return
	}
	if err := s.st.DeleteSessions(r.Context(), a.user.ID, a.session.ID); err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) deleteAccount(w http.ResponseWriter, r *http.Request, a *authCtx) {
	var in struct {
		Password string `json:"password"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if !s.checkPassword(w, r, a, in.Password) {
		return
	}
	if a.user.Role == "admin" {
		writeError(w, http.StatusForbidden, "forbidden", "Administrator accounts are removed by another administrator.")
		return
	}
	if err := billing.CancelForUser(r.Context(), s.st, s.cfg.Stripe, a.user.ID); err != nil {
		s.log.Error("cancel Stripe subscription before deleting an account", "err", err)
		writeError(w, http.StatusServiceUnavailable, "payment_provider",
			"Your paid subscription could not be stopped right now, so the account was not deleted. Please try again later.")
		return
	}
	if err := s.st.DeleteUser(r.Context(), a.user.ID); err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) listSessions(w http.ResponseWriter, r *http.Request, a *authCtx) {
	list, err := s.st.ListSessions(r.Context(), a.user.ID, "app")
	if err != nil {
		s.internal(w, r, err)
		return
	}
	type sessionInfo struct {
		ID         string    `json:"id"`
		ClientName string    `json:"client_name"`
		CreatedAt  time.Time `json:"created_at"`
		LastUsedAt time.Time `json:"last_used_at"`
		ExpiresAt  time.Time `json:"expires_at"`
		Current    bool      `json:"current"`
	}
	out := make([]sessionInfo, 0, len(list))
	for _, x := range list {
		out = append(out, sessionInfo{x.ID, x.ClientName, x.CreatedAt, x.LastUsedAt, x.ExpiresAt, x.ID == a.session.ID})
	}
	writeJSON(w, http.StatusOK, map[string]any{"sessions": out})
}

func (s *Server) deleteSession(w http.ResponseWriter, r *http.Request, a *authCtx) {
	id := r.PathValue("id")
	if !validUUID(id) {
		writeError(w, http.StatusNotFound, "not_found", "Session not found.")
		return
	}
	err := s.st.DeleteSession(r.Context(), a.user.ID, id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "Session not found.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func validUUID(s string) bool {
	if len(s) != 36 {
		return false
	}
	for i, c := range s {
		switch {
		case i == 8 || i == 13 || i == 18 || i == 23:
			if c != '-' {
				return false
			}
		case c >= '0' && c <= '9', c >= 'a' && c <= 'f', c >= 'A' && c <= 'F':
		default:
			return false
		}
	}
	return true
}
