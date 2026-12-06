package api

import (
	"errors"
	"net/http"
	"net/netip"
	"unicode/utf8"

	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// nodeAuthed authenticates a VPN node by its node token.
func (s *Server) nodeAuthed(h func(http.ResponseWriter, *http.Request, *store.Server)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		tok, ok := bearer(r)
		if !ok || !secret.ValidTokenFormat(tok, secret.NodePrefix) {
			writeError(w, http.StatusUnauthorized, "unauthorized", "Missing or invalid node token.")
			return
		}
		srv, err := s.st.ServerByNodeToken(r.Context(), secret.HashToken(tok))
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusUnauthorized, "unauthorized", "Missing or invalid node token.")
			return
		}
		if err != nil {
			s.internal(w, r, err)
			return
		}
		h(w, r, &srv)
	}
}

type nodePeer struct {
	PublicKey  string   `json:"public_key"`
	AllowedIPs []string `json:"allowed_ips"`
}

// nodePeers returns every device allowed to connect. Disabled servers get
// an empty set so they drop all sessions.
func (s *Server) nodePeers(w http.ResponseWriter, r *http.Request, srv *store.Server) {
	version, err := s.st.PeerSetVersion(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	free, err := s.freeAccess(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	if srv.AdminStatus == "disabled" {
		version = "disabled"
	} else {
		version = s.peerSetTag(version, free)
	}
	etag := `"` + version + `"`
	if inm := r.Header.Get("If-None-Match"); inm != "" && inm == etag {
		w.Header().Set("ETag", etag)
		w.WriteHeader(http.StatusNotModified)
		return
	}
	peers := []nodePeer{}
	if srv.AdminStatus != "disabled" {
		var list []store.PeerEntry
		version, list, err = s.st.PeerSet(r.Context(), s.cfg.RequireVerifiedEmail, free)
		if err != nil {
			s.internal(w, r, err)
			return
		}
		version = s.peerSetTag(version, free)
		for _, p := range list {
			a4, a6 := s.cfg.Pools.Addrs(p.IPIndex)
			peers = append(peers, nodePeer{p.PublicKey, []string{
				netip.PrefixFrom(a4, 32).String(), netip.PrefixFrom(a6, 128).String()}})
		}
	}
	w.Header().Set("ETag", `"`+version+`"`)
	writeJSON(w, http.StatusOK, map[string]any{"version": version, "peers": peers})
}

// peerSetTag adds the settings that decide who is in the peer set to its
// version, so that nodes fetch the set again when a setting changes.
func (s *Server) peerSetTag(version string, free bool) string {
	if free {
		version += "-free"
	}
	if s.cfg.RequireVerifiedEmail {
		version += "-verified"
	}
	return version
}

func (s *Server) nodeHeartbeat(w http.ResponseWriter, r *http.Request, srv *store.Server) {
	var in struct {
		Version        string `json:"version"`
		Peers          int    `json:"peers"`
		ActivePeers    int    `json:"active_peers"`
		ConnectedPeers int    `json:"connected_peers"`
		RxBytes        int64  `json:"rx_bytes"`
		TxBytes        int64  `json:"tx_bytes"`
		Load           int    `json:"load"`
		UptimeS        int64  `json:"uptime_s"`
	}
	if !readJSON(w, r, &in) {
		return
	}
	if in.Peers < 0 || in.ActivePeers < 0 || in.ConnectedPeers < 0 || in.RxBytes < 0 || in.TxBytes < 0 ||
		in.UptimeS < 0 || in.Load < 0 || in.Load > 100 || len(in.Version) > 64 || !utf8.ValidString(in.Version) {
		writeError(w, http.StatusBadRequest, "bad_request", "Invalid heartbeat.")
		return
	}
	err := s.st.RecordHeartbeat(r.Context(), srv.ID, store.Heartbeat{Version: in.Version, Peers: in.Peers,
		ActivePeers: in.ActivePeers, ConnectedPeers: in.ConnectedPeers, RxBytes: in.RxBytes, TxBytes: in.TxBytes,
		Load: in.Load, UptimeS: in.UptimeS})
	if err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
