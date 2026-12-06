package api

import (
	"io"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"testing"

	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

func TestMountAdmin(t *testing.T) {
	st, _ := testdb.New(t)
	srv := New(Config{Environment: "development", PublicURL: "https://api.nover.test",
		TrustedProxies: []netip.Prefix{netip.MustParsePrefix("127.0.0.1/32")}}, st)
	defer srv.Close()
	var client string
	srv.MountAdmin(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		client = srv.ClientIP(r).String()
		io.WriteString(w, "admin "+r.URL.Path)
	}))
	hs := httptest.NewServer(srv.Handler())
	defer hs.Close()
	c := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

	req, _ := http.NewRequest("GET", hs.URL+"/admin/login", nil)
	req.Header.Set("X-Forwarded-For", "198.51.100.7")
	res, err := c.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(res.Body)
	res.Body.Close()
	if string(body) != "admin /admin/login" || client != "198.51.100.7" {
		t.Fatalf("%q from %s", body, client)
	}
	res, err = c.Get(hs.URL + "/admin")
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != http.StatusSeeOther || res.Header.Get("Location") != "/admin/" {
		t.Fatal(res.StatusCode, res.Header.Get("Location"))
	}

	// Without MountAdmin there is no dashboard on the API's address.
	h := newHarness(t, nil)
	res, err = c.Get(h.http.URL + "/admin/")
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	if res.StatusCode != http.StatusNotFound {
		t.Fatal("dashboard served without MountAdmin:", res.StatusCode)
	}
}
