package api

import (
	"errors"
	"net/http"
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
