package api

import (
	"crypto/rand"
	"errors"
	"net/http"
	"net/netip"
	"strings"
	"time"
	"unicode/utf8"

	"golang.org/x/crypto/curve25519"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

var platforms = map[string]bool{"windows": true, "android": true, "linux": true, "macos": true, "ios": true, "other": true}

type deviceJSON struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	Platform  string    `json:"platform"`
	PublicKey string    `json:"public_key"`
	IPv4      string    `json:"ipv4"`
	IPv6      string    `json:"ipv6"`
	CreatedAt time.Time `json:"created_at"`
}

func (s *Server) toDeviceJSON(d store.Device) deviceJSON {
	a4, a6 := s.cfg.Pools.Addrs(d.IPIndex)
	return deviceJSON{d.ID, d.Name, d.Platform, d.PublicKey, a4.String(), a6.String(), d.CreatedAt}
}

// ValidDeviceKey parses a public key and rejects keys no handshake could
// use (all-zero or low-order points), which would otherwise break peer
// configuration on the nodes.
func ValidDeviceKey(s string) (string, bool) {
	k, err := core.ParsePublicKey(strings.TrimSpace(s))
	if err != nil || k.IsZero() {
		return "", false
	}
	var scalar [32]byte
	if _, err := rand.Read(scalar[:]); err != nil {
		return "", false
	}
	if _, err := curve25519.X25519(scalar[:], k[:]); err != nil {
		return "", false
	}
	return k.String(), true
}

func validDeviceName(name string) (string, bool) {
	if utf8.RuneCountInString(strings.TrimSpace(name)) > 64 {
		return "", false
	}
	name = cleanClientName(name)
	return name, name != ""
}

func (s *Server) listDevices(w http.ResponseWriter, r *http.Request, a *authCtx) {
	list, err := s.st.ListDevices(r.Context(), a.user.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	out := make([]deviceJSON, 0, len(list))
	for _, d := range list {
		out = append(out, s.toDeviceJSON(d))
	}
	writeJSON(w, http.StatusOK, map[string]any{"devices": out})
}

func (s *Server) createDevice(w http.ResponseWriter, r *http.Request, a *authCtx) {
	var in struct {
		Name      string `json:"name"`
		Platform  string `json:"platform"`
		PublicKey string `json:"public_key"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	name, ok := validDeviceName(in.Name)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_request", "Device name must be 1 to 64 characters.")
		return
	}
	if !platforms[in.Platform] {
		writeError(w, http.StatusBadRequest, "bad_request", "Unknown platform.")
		return
	}
	key, ok := ValidDeviceKey(in.PublicKey)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_request", "Invalid public key.")
		return
	}
	if ok, wait := s.rl.deviceUser.allow(a.user.ID); !ok {
		s.rateLimited(w, wait)
		return
	}
	sub, err := s.st.SubscriptionFor(r.Context(), a.user.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	d, err := s.st.CreateDevice(r.Context(), a.user.ID, name, in.Platform, key, s.maxDevices(sub))
	switch {
	case errors.Is(err, store.ErrDeviceLimit):
		writeError(w, http.StatusForbidden, "device_limit", "You have reached the device limit of your plan. Remove a device first.")
	case errors.Is(err, store.ErrConflict):
		writeError(w, http.StatusConflict, "conflict", "This key is already registered.")
	case err != nil:
		s.internal(w, r, err)
	default:
		writeJSON(w, http.StatusCreated, s.toDeviceJSON(d))
	}
}

func (s *Server) deviceFromPath(w http.ResponseWriter, r *http.Request, a *authCtx) (string, bool) {
	id := r.PathValue("id")
	if !validUUID(id) {
		writeError(w, http.StatusNotFound, "not_found", "Device not found.")
		return "", false
	}
	return id, true
}

func (s *Server) deviceResult(w http.ResponseWriter, r *http.Request, d store.Device, err error) {
	switch {
	case errors.Is(err, store.ErrNotFound):
		writeError(w, http.StatusNotFound, "not_found", "Device not found.")
	case errors.Is(err, store.ErrConflict):
		writeError(w, http.StatusConflict, "conflict", "This key is already registered.")
	case err != nil:
		s.internal(w, r, err)
	default:
		writeJSON(w, http.StatusOK, s.toDeviceJSON(d))
	}
}

func (s *Server) renameDevice(w http.ResponseWriter, r *http.Request, a *authCtx) {
	id, ok := s.deviceFromPath(w, r, a)
	if !ok {
		return
	}
	var in struct {
		Name string `json:"name"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	name, ok := validDeviceName(in.Name)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_request", "Device name must be 1 to 64 characters.")
		return
	}
	d, err := s.st.RenameDevice(r.Context(), a.user.ID, id, name)
	s.deviceResult(w, r, d, err)
}

func (s *Server) rotateDeviceKey(w http.ResponseWriter, r *http.Request, a *authCtx) {
	id, ok := s.deviceFromPath(w, r, a)
	if !ok {
		return
	}
	var in struct {
		PublicKey string `json:"public_key"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	key, ok := ValidDeviceKey(in.PublicKey)
	if !ok {
		writeError(w, http.StatusBadRequest, "bad_request", "Invalid public key.")
		return
	}
	d, err := s.st.SetDeviceKey(r.Context(), a.user.ID, id, key)
	s.deviceResult(w, r, d, err)
}

func (s *Server) deleteDevice(w http.ResponseWriter, r *http.Request, a *authCtx) {
	id, ok := s.deviceFromPath(w, r, a)
	if !ok {
		return
	}
	err := s.st.DeleteDevice(r.Context(), a.user.ID, id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "Device not found.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// deviceConfig returns the tunnel configuration for one device and server.
// Nothing about the request is stored.
func (s *Server) deviceConfig(w http.ResponseWriter, r *http.Request, a *authCtx) {
	id, ok := s.deviceFromPath(w, r, a)
	if !ok {
		return
	}
	d, err := s.st.DeviceForUser(r.Context(), a.user.ID, id)
	if errors.Is(err, store.ErrNotFound) {
		writeError(w, http.StatusNotFound, "not_found", "Device not found.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	sub, err := s.st.SubscriptionFor(r.Context(), a.user.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if !sub.Active() {
		writeError(w, http.StatusForbidden, "no_subscription", "Your account has no active subscription.")
		return
	}
	if s.cfg.RequireVerifiedEmail && a.user.EmailVerifiedAt == nil {
		writeError(w, http.StatusForbidden, "email_not_verified", "Please confirm your e-mail address first.")
		return
	}
	srv, err := s.st.ServerByID(r.Context(), r.URL.Query().Get("server_id"))
	if errors.Is(err, store.ErrNotFound) || err == nil && srv.AdminStatus == "disabled" {
		writeError(w, http.StatusNotFound, "not_found", "Server not found.")
		return
	}
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if !srv.Online(time.Now()) {
		writeError(w, http.StatusServiceUnavailable, "server_unavailable", "This server is not available right now. Choose another one.")
		return
	}
	a4, a6 := s.cfg.Pools.Addrs(d.IPIndex)
	dns := srv.DNS
	if len(dns) == 0 {
		dns = s.cfg.DefaultDNS
	}
	if dns == nil {
		dns = []string{}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"server":      map[string]string{"id": srv.ID, "endpoint": srv.Endpoint, "public_key": srv.PublicKey},
		"addresses":   []string{netip.PrefixFrom(a4, 32).String(), netip.PrefixFrom(a6, 128).String()},
		"dns":         dns,
		"allowed_ips": []string{"0.0.0.0/0", "::/0"},
		"mtu":         s.cfg.MTU,
		"keepalive":   s.cfg.Keepalive,
		"check_url":   s.cfg.PublicURL + "/v1/connection/check",
	})
}
