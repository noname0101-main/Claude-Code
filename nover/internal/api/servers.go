package api

import (
	"encoding/json"
	"errors"
	"net/http"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

type serverJSON struct {
	ID          string `json:"id"`
	CountryCode string `json:"country_code"`
	Country     string `json:"country"`
	City        string `json:"city"`
	Status      string `json:"status"`
	Load        *int   `json:"load"`
	Recommended bool   `json:"recommended"`
	Favorite    bool   `json:"favorite"`
	Endpoint    string `json:"endpoint"`
	PublicKey   string `json:"public_key"`
	// Where the server is (decimal degrees), as entered by an administrator;
	// null when not entered.
	Latitude  *float64 `json:"latitude"`
	Longitude *float64 `json:"longitude"`
}

// recommend marks, per country and overall, the online server with the
// lowest reported load. Servers that never reported a load are only
// recommended when no server in that group reported one.
func recommend(list []serverJSON) {
	best := map[string]int{} // country code ("" = overall) -> index
	better := func(i, j int) bool {
		li, lj := list[i].Load, list[j].Load
		switch {
		case li == nil && lj == nil:
			return list[i].ID < list[j].ID
		case li == nil:
			return false
		case lj == nil:
			return true
		case *li != *lj:
			return *li < *lj
		default:
			return list[i].ID < list[j].ID
		}
	}
	for i := range list {
		if list[i].Status != "online" {
			continue
		}
		for _, k := range []string{"", list[i].CountryCode} {
			if j, ok := best[k]; !ok || better(i, j) {
				best[k] = i
			}
		}
	}
	for _, i := range best {
		list[i].Recommended = true
	}
}

func (s *Server) listServers(w http.ResponseWriter, r *http.Request, a *authCtx) {
	servers, err := s.st.ListServers(r.Context(), false)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	favs, err := s.st.Favorites(r.Context(), a.user.ID)
	if err != nil {
		s.internal(w, r, err)
		return
	}
	now := time.Now()
	out := make([]serverJSON, 0, len(servers))
	for _, x := range servers {
		j := serverJSON{ID: x.ID, CountryCode: x.CountryCode, Country: x.Country, City: x.City,
			Status: x.Status(now), Favorite: favs[x.ID], Endpoint: x.Endpoint, PublicKey: x.PublicKey}
		if j.Status == "online" {
			j.Load = x.Load
		}
		if x.Location != nil {
			lat, lon := x.Location.Latitude, x.Location.Longitude
			j.Latitude, j.Longitude = &lat, &lon
		}
		out = append(out, j)
	}
	recommend(out)
	writeJSON(w, http.StatusOK, map[string]any{"servers": out, "updated_at": now.UTC()})
}

func (s *Server) setFavorite(on bool) func(http.ResponseWriter, *http.Request, *authCtx) {
	return func(w http.ResponseWriter, r *http.Request, a *authCtx) {
		id := r.PathValue("id")
		if on {
			srv, err := s.st.ServerByID(r.Context(), id)
			if errors.Is(err, store.ErrNotFound) || err == nil && srv.AdminStatus == "disabled" {
				writeError(w, http.StatusNotFound, "not_found", "Server not found.")
				return
			}
			if err != nil {
				s.internal(w, r, err)
				return
			}
		}
		err := s.st.SetFavorite(r.Context(), a.user.ID, id, on)
		if errors.Is(err, store.ErrNotFound) {
			writeError(w, http.StatusNotFound, "not_found", "Server not found.")
			return
		}
		if err != nil {
			s.internal(w, r, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	}
}

// publicServerJSON is what anyone may see about a server, without signing
// in: where it is and whether it is up. No endpoint, key, load or counts.
type publicServerJSON struct {
	ID          string   `json:"id"`
	CountryCode string   `json:"country_code"`
	Country     string   `json:"country"`
	City        string   `json:"city"`
	Status      string   `json:"status"`
	Latitude    *float64 `json:"latitude"`
	Longitude   *float64 `json:"longitude"`
}

// publicServersTTL is how long one answer of GET /v1/public/servers is
// reused, so unauthenticated callers cannot make every request a database
// query.
const publicServersTTL = 15 * time.Second

type publicServersCache struct {
	mu   sync.Mutex
	at   time.Time
	body []byte
}

// publicServers lists the servers that are not disabled, for the website.
// Any origin may read it (it holds nothing that is not meant to be public).
func (s *Server) publicServers(w http.ResponseWriter, r *http.Request) {
	c := &s.public
	c.mu.Lock()
	defer c.mu.Unlock()
	now := time.Now()
	if c.body == nil || now.Sub(c.at) >= publicServersTTL {
		servers, err := s.st.ListServers(r.Context(), false)
		if err != nil {
			s.internal(w, r, err)
			return
		}
		out := make([]publicServerJSON, 0, len(servers))
		for _, x := range servers {
			j := publicServerJSON{ID: x.ID, CountryCode: x.CountryCode, Country: x.Country, City: x.City,
				Status: x.Status(now)}
			if x.Location != nil {
				lat, lon := x.Location.Latitude, x.Location.Longitude
				j.Latitude, j.Longitude = &lat, &lon
			}
			out = append(out, j)
		}
		body, err := json.Marshal(map[string]any{"servers": out, "updated_at": now.UTC()})
		if err != nil {
			s.internal(w, r, err)
			return
		}
		c.body, c.at = append(body, '\n'), now
	}
	h := w.Header()
	h.Set("Access-Control-Allow-Origin", "*")
	h.Set("Cache-Control", "public, max-age=15")
	h.Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(c.body)
}

// publicInfo tells the website what a new user gets: whether sign-up is
// open, and whether accounts without a subscription get the free plan. It
// reads only the API's settings, so the site never says more than is true.
func (s *Server) publicInfo(w http.ResponseWriter, r *http.Request) {
	set, err := s.settings(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	h := w.Header()
	h.Set("Access-Control-Allow-Origin", "*")
	h.Set("Cache-Control", "public, max-age=60")
	writeJSON(w, http.StatusOK, map[string]bool{
		"registration": s.cfg.AllowRegistration,
		"free_access":  set.FreeAccessOr(s.cfg.FreeAccess) && s.cfg.AllowRegistration,
		"sales_open":   s.sales(set).Open,
	})
}
