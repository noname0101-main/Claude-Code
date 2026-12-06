package api

import (
	"context"
	"errors"
	"net/http"
	"net/netip"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// checkCache caches exit-address lookups for a few seconds: clients poll
// the connection check while connecting.
type checkCache struct {
	mu      sync.Mutex
	entries map[netip.Addr]checkEntry
}

type checkEntry struct {
	serverID string // "" = not a NOVER exit
	expires  time.Time
}

const checkTTL = 10 * time.Second

func newCheckCache() *checkCache { return &checkCache{entries: map[netip.Addr]checkEntry{}} }

func (c *checkCache) lookup(ctx context.Context, st *store.Store, ip netip.Addr) (string, error) {
	now := time.Now()
	c.mu.Lock()
	e, ok := c.entries[ip]
	c.mu.Unlock()
	if ok && now.Before(e.expires) {
		return e.serverID, nil
	}
	id := ""
	srv, err := st.ServerByExitIP(ctx, ip)
	switch {
	case err == nil && srv.AdminStatus != "disabled":
		id = srv.ID
	case err != nil && !errors.Is(err, store.ErrNotFound):
		return "", err
	}
	c.mu.Lock()
	if len(c.entries) > 10000 {
		for k, v := range c.entries {
			if now.After(v.expires) {
				delete(c.entries, k)
			}
		}
		if len(c.entries) > 10000 {
			clear(c.entries)
		}
	}
	c.entries[ip] = checkEntry{id, now.Add(checkTTL)}
	c.mu.Unlock()
	return id, nil
}

// connectionCheck tells a client the address its request came from and
// whether that is a NOVER exit. Nothing is stored or logged.
func (s *Server) connectionCheck(w http.ResponseWriter, r *http.Request) {
	ip := s.clientIP(r)
	if !ip.IsValid() {
		writeError(w, http.StatusBadRequest, "bad_request", "Could not determine your address.")
		return
	}
	if ok, wait := s.rl.checkIP.Allow(ip.String()); !ok {
		s.rateLimited(w, wait)
		return
	}
	id, err := s.check.lookup(r.Context(), s.st, ip)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	out := map[string]any{"ip": ip.String(), "nover": id != ""}
	if id != "" {
		out["server_id"] = id
	}
	writeJSON(w, http.StatusOK, out)
}
