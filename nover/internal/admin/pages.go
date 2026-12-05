package admin

import (
	"errors"
	"math"
	"net/http"
	"net/netip"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

func (h *Handler) overview(w http.ResponseWriter, r *http.Request, a *actx) {
	o, err := h.st.Overview(r.Context())
	if err != nil {
		h.fail(w, r, err)
		return
	}
	servers, err := h.st.ListServers(r.Context(), false)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	schema, _ := h.st.SchemaVersion(r.Context())
	sales, err := h.st.SalesOverview(r.Context(), "dkk")
	if err != nil {
		h.fail(w, r, err)
		return
	}
	status, _, err := h.salesStatus(r)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "overview", a, map[string]any{"O": o, "Servers": servers, "Mail": h.cfg.MailKind, "Schema": schema,
		"S": status, "Sales": sales, "TOTP": a.user.TOTP, "Public": h.cfg.RequireTOTP})
}

func (h *Handler) users(w http.ResponseWriter, r *http.Request, a *actx) {
	q := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
	p := pageParam(r)
	list, total, err := h.st.ListUsers(r.Context(), q, perPage, (p-1)*perPage)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "users", a, map[string]any{"Users": list, "P": newPager(p, total, q)})
}

func (h *Handler) userDetail(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	u, err := h.st.UserByID(r.Context(), id)
	if errors.Is(err, store.ErrNotFound) {
		h.notFound(w)
		return
	}
	if err != nil {
		h.fail(w, r, err)
		return
	}
	sub, err := h.st.SubscriptionFor(r.Context(), id)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	devs, err := h.st.ListDevices(r.Context(), id)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	sessions, err := h.st.ListSessions(r.Context(), id, "app")
	if err != nil {
		h.fail(w, r, err)
		return
	}
	plans, err := h.st.ListPlans(r.Context())
	if err != nil {
		h.fail(w, r, err)
		return
	}
	payments, err := h.st.PaymentsForUser(r.Context(), id)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	codes, err := h.st.CodesRedeemedBy(r.Context(), id)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	customer, err := h.st.StripeCustomer(r.Context(), id)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	set, err := h.st.Settings(r.Context())
	if err != nil {
		h.fail(w, r, err)
		return
	}
	type devView struct {
		store.Device
		IPv4, IPv6 string
	}
	dv := make([]devView, 0, len(devs))
	for _, d := range devs {
		a4, a6 := h.cfg.Pools.Addrs(d.IPIndex)
		dv = append(dv, devView{d, a4.String(), a6.String()})
	}
	h.render(w, r, "user", a, map[string]any{"U": u, "Sub": sub, "Devices": dv, "Sessions": sessions,
		"Plans": plans, "Self": u.ID == a.user.ID, "Payments": payments, "Codes": codes, "Customer": customer,
		"StripeBase": h.stripeBase(), "FreeAccess": set.FreeAccessOr(h.cfg.FreeAccess)})
}

func (h *Handler) userAction(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	ctx := r.Context()
	u, err := h.st.UserByID(ctx, id)
	if errors.Is(err, store.ErrNotFound) {
		h.notFound(w)
		return
	}
	if err != nil {
		h.fail(w, r, err)
		return
	}
	back := "/admin/users/" + id
	self := u.ID == a.user.ID
	var ok, detail string
	switch r.PathValue("action") {
	case "disable":
		if self {
			http.Error(w, "You cannot disable your own account.", http.StatusBadRequest)
			return
		}
		err, ok = h.st.SetDisabled(ctx, id, true), "disabled"
	case "enable":
		err, ok = h.st.SetDisabled(ctx, id, false), "enabled"
	case "verify":
		err, ok = h.st.SetEmailVerified(ctx, id), "verified"
	case "signout":
		err, ok = h.st.DeleteSessions(ctx, id, ""), "signedout"
	case "role":
		role := r.PostFormValue("role")
		if role != "user" && role != "admin" || self {
			http.Error(w, "Invalid role change.", http.StatusBadRequest)
			return
		}
		err, ok, detail = h.st.SetRole(ctx, id, role), "role", role
	case "subscription":
		plan, status := r.PostFormValue("plan"), r.PostFormValue("status")
		if status != "active" && status != "canceled" {
			http.Error(w, "Invalid status.", http.StatusBadRequest)
			return
		}
		var end *time.Time
		if v := strings.TrimSpace(r.PostFormValue("end")); v != "" {
			t, perr := time.Parse("2006-01-02", v)
			if perr != nil {
				http.Error(w, "End date must be YYYY-MM-DD.", http.StatusBadRequest)
				return
			}
			t = t.Add(24*time.Hour - time.Second) // end of that day (UTC)
			end = &t
		}
		note := strings.TrimSpace(r.PostFormValue("note"))
		if len(note) > 500 {
			http.Error(w, "Note too long.", http.StatusBadRequest)
			return
		}
		err, ok = h.st.SetSubscription(ctx, id, plan, status, end, "manual", note), "subscription"
		detail = plan + " " + status
		if end != nil {
			detail += " until " + end.Format("2006-01-02")
		}
	case "delete":
		if self || r.PostFormValue("confirm") != u.Email {
			http.Error(w, "Type the account's e-mail address to confirm. You cannot delete yourself.", http.StatusBadRequest)
			return
		}
		if err := billing.CancelForUser(ctx, h.st, h.cfg.Stripe, id); err != nil {
			h.log.Error("cancel Stripe subscription before deleting an account", "err", err)
			http.Error(w, "The account has a paid Stripe subscription that could not be canceled, so it was not deleted. "+
				"Cancel it in the Stripe dashboard, or try again.", http.StatusServiceUnavailable)
			return
		}
		if err := h.st.DeleteUser(ctx, id); err != nil {
			h.fail(w, r, err)
			return
		}
		_ = h.st.Audit(ctx, a.user.ID, "user.delete", u.Email, "")
		redirect(w, r, "/admin/users", "deleted")
		return
	default:
		h.notFound(w)
		return
	}
	if err != nil {
		if errors.Is(err, store.ErrNotFound) || errors.Is(err, store.ErrConflict) {
			http.Error(w, "Invalid request (unknown plan?).", http.StatusBadRequest)
			return
		}
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(ctx, a.user.ID, "user."+r.PathValue("action"), u.Email, detail)
	redirect(w, r, back, ok)
}

func (h *Handler) devices(w http.ResponseWriter, r *http.Request, a *actx) {
	q := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
	p := pageParam(r)
	list, total, err := h.st.ListAllDevices(r.Context(), q, perPage, (p-1)*perPage)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "devices", a, map[string]any{"Devices": list, "P": newPager(p, total, q)})
}

func (h *Handler) deleteDevice(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	err := h.st.DeleteDevice(r.Context(), "", id)
	if errors.Is(err, store.ErrNotFound) {
		h.notFound(w)
		return
	}
	if err != nil {
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "device.delete", id, "")
	back := r.PostFormValue("back")
	if !strings.HasPrefix(back, "/admin/") || strings.HasPrefix(back, "//") {
		back = "/admin/devices"
	}
	redirect(w, r, back, "device-deleted")
}

func (h *Handler) subscriptions(w http.ResponseWriter, r *http.Request, a *actx) {
	p := pageParam(r)
	list, err := h.st.ListSubscriptions(r.Context(), perPage+1, (p-1)*perPage)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	more := len(list) > perPage
	if more {
		list = list[:perPage]
	}
	h.render(w, r, "subscriptions", a, map[string]any{"Subs": list, "Page": p, "Prev": p - 1, "Next": p + 1, "More": more})
}

func (h *Handler) audit(w http.ResponseWriter, r *http.Request, a *actx) {
	list, err := h.st.ListAudit(r.Context(), 200)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "audit", a, map[string]any{"Entries": list})
}

// ------------------------------------------------------------- servers

func (h *Handler) servers(w http.ResponseWriter, r *http.Request, a *actx) {
	list, err := h.st.ListServers(r.Context(), true)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "servers", a, map[string]any{"Servers": list})
}

func (h *Handler) serverForm(w http.ResponseWriter, r *http.Request, a *actx) {
	data := map[string]any{"New": true, "S": store.Server{AdminStatus: "active"}}
	if id := r.PathValue("id"); id != "" {
		s, err := h.st.ServerByID(r.Context(), id)
		if errors.Is(err, store.ErrNotFound) {
			h.notFound(w)
			return
		}
		if err != nil {
			h.fail(w, r, err)
			return
		}
		data = map[string]any{"New": false, "S": s}
	}
	h.render(w, r, "server", a, data)
}

var (
	serverIDRE = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{1,30}[a-z0-9]$`)
	ccRE       = regexp.MustCompile(`^[A-Z]{2}$`)
)

// ServerInputFromForm validates the server form (also used by the CLI).
// Private exit addresses are only accepted with allowPrivate (test and
// development deployments).
func ServerInputFromForm(get func(string) string, allowPrivate bool) (store.ServerInput, error) {
	in := store.ServerInput{
		ID:          strings.TrimSpace(get("id")),
		CountryCode: strings.ToUpper(strings.TrimSpace(get("country_code"))),
		Country:     strings.TrimSpace(get("country")),
		City:        strings.TrimSpace(get("city")),
		Endpoint:    strings.TrimSpace(get("endpoint")),
		PublicKey:   strings.TrimSpace(get("public_key")),
		AdminStatus: get("admin_status"),
	}
	switch {
	case !serverIDRE.MatchString(in.ID):
		return in, errors.New("ID: 3 to 32 lowercase letters, digits and dashes, e.g. dk-cph-1")
	case !ccRE.MatchString(in.CountryCode):
		return in, errors.New("country code: two letters (ISO 3166-1), e.g. DK")
	case in.Country == "" || len(in.Country) > 64 || len(in.City) > 64:
		return in, errors.New("country and city: up to 64 characters")
	case in.AdminStatus != "active" && in.AdminStatus != "maintenance" && in.AdminStatus != "disabled":
		return in, errors.New("invalid status")
	}
	if in.City == "" {
		return in, errors.New("city is required")
	}
	host, port, err := splitEndpoint(in.Endpoint)
	if err != nil || host == "" || port == 0 {
		return in, errors.New("endpoint: host:port, e.g. dk-cph-1.example.net:51443")
	}
	k, err := core.ParsePublicKey(in.PublicKey)
	if err != nil || k.IsZero() {
		return in, errors.New("public key: the node's NOVER public key (nover pubkey)")
	}
	in.PublicKey = k.String()
	for _, f := range []struct {
		name string
		dst  **netip.Addr
		v4   bool
	}{{"exit_ipv4", &in.ExitIPv4, true}, {"exit_ipv6", &in.ExitIPv6, false}} {
		v := strings.TrimSpace(get(f.name))
		if v == "" {
			continue
		}
		ip, err := netip.ParseAddr(v)
		if err != nil || ip.Is4() != f.v4 || !ip.IsGlobalUnicast() || ip.IsPrivate() && !allowPrivate {
			return in, errors.New(f.name + ": a public " + map[bool]string{true: "IPv4", false: "IPv6"}[f.v4] + " address")
		}
		*f.dst = &ip
	}
	if in.ExitIPv4 == nil && in.ExitIPv6 == nil {
		return in, errors.New("at least one exit address is needed for the connection check")
	}
	for _, d := range strings.FieldsFunc(get("dns"), func(r rune) bool { return r == ',' || r == ' ' || r == '\n' || r == '\r' }) {
		ip, err := netip.ParseAddr(d)
		if err != nil {
			return in, errors.New("DNS: comma-separated IP addresses")
		}
		in.DNS = append(in.DNS, ip.String())
	}
	if len(in.DNS) > 4 {
		return in, errors.New("DNS: at most 4 servers")
	}
	if v := strings.TrimSpace(get("capacity_mbps")); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n <= 0 || n > 1000000 {
			return in, errors.New("capacity: a positive number of Mbit/s")
		}
		in.CapacityMbps = &n
	}
	loc, err := locationFromForm(get("latitude"), get("longitude"))
	if err != nil {
		return in, err
	}
	in.Location = loc
	return in, nil
}

// locationFromForm parses the optional map position: both fields or
// neither, in decimal degrees.
func locationFromForm(latS, lonS string) (*store.Location, error) {
	latS, lonS = strings.TrimSpace(latS), strings.TrimSpace(lonS)
	if latS == "" && lonS == "" {
		return nil, nil
	}
	bad := errors.New("location: latitude -90 to 90 and longitude -180 to 180 in decimal degrees (e.g. 55.68 and 12.57), or both empty")
	lat, err1 := strconv.ParseFloat(latS, 64)
	lon, err2 := strconv.ParseFloat(lonS, 64)
	if err1 != nil || err2 != nil || math.IsNaN(lat) || math.IsNaN(lon) || lat < -90 || lat > 90 || lon < -180 || lon > 180 {
		return nil, bad
	}
	return &store.Location{Latitude: lat, Longitude: lon}, nil
}

func (h *Handler) allowPrivate() bool { return h.cfg.Environment != "production" }

func splitEndpoint(s string) (string, uint16, error) {
	i := strings.LastIndexByte(s, ':')
	if i <= 0 {
		return "", 0, errors.New("no port")
	}
	host := strings.TrimSuffix(strings.TrimPrefix(s[:i], "["), "]")
	p, err := strconv.ParseUint(s[i+1:], 10, 16)
	if err != nil || p == 0 {
		return "", 0, errors.New("bad port")
	}
	return host, uint16(p), nil
}

func (h *Handler) serverCreate(w http.ResponseWriter, r *http.Request, a *actx) {
	in, err := ServerInputFromForm(r.PostFormValue, h.allowPrivate())
	if err != nil {
		w.WriteHeader(http.StatusBadRequest)
		h.render(w, r, "server", a, map[string]any{"New": true, "S": formServer(in, r), "Error": err.Error()})
		return
	}
	tok, hash, err := secret.NewToken(secret.NodePrefix)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	if _, err := h.st.CreateServer(r.Context(), in, hash); err != nil {
		if errors.Is(err, store.ErrConflict) {
			w.WriteHeader(http.StatusConflict)
			h.render(w, r, "server", a, map[string]any{"New": true, "S": formServer(in, r),
				"Error": "A server with this ID, endpoint or public key already exists."})
			return
		}
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "server.create", in.ID, in.Endpoint)
	h.render(w, r, "token", a, map[string]any{"ID": in.ID, "Token": tok})
}

// formServer keeps the submitted values for re-display after an error.
func formServer(in store.ServerInput, r *http.Request) store.Server {
	return store.Server{ID: in.ID, CountryCode: in.CountryCode, Country: in.Country, City: in.City,
		Endpoint: in.Endpoint, PublicKey: in.PublicKey, ExitIPv4: in.ExitIPv4, ExitIPv6: in.ExitIPv6,
		DNS: in.DNS, CapacityMbps: in.CapacityMbps, AdminStatus: in.AdminStatus, Location: in.Location}
}

func (h *Handler) serverUpdate(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	get := func(k string) string {
		if k == "id" {
			return id
		}
		return r.PostFormValue(k)
	}
	in, err := ServerInputFromForm(get, h.allowPrivate())
	if err != nil {
		w.WriteHeader(http.StatusBadRequest)
		h.render(w, r, "server", a, map[string]any{"New": false, "S": formServer(in, r), "Error": err.Error()})
		return
	}
	if _, err := h.st.UpdateServer(r.Context(), in); err != nil {
		switch {
		case errors.Is(err, store.ErrNotFound):
			h.notFound(w)
		case errors.Is(err, store.ErrConflict):
			w.WriteHeader(http.StatusConflict)
			h.render(w, r, "server", a, map[string]any{"New": false, "S": formServer(in, r),
				"Error": "Another server already uses this endpoint or public key."})
		default:
			h.fail(w, r, err)
		}
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "server.update", id, in.AdminStatus)
	redirect(w, r, "/admin/servers/"+id, "saved")
}

func (h *Handler) serverToken(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	tok, hash, err := secret.NewToken(secret.NodePrefix)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	if err := h.st.SetServerToken(r.Context(), id, hash); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			h.notFound(w)
			return
		}
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "server.token", id, "")
	h.render(w, r, "token", a, map[string]any{"ID": id, "Token": tok, "Rotated": true})
}

func (h *Handler) serverDelete(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	if r.PostFormValue("confirm") != id {
		http.Error(w, "Type the server ID to confirm.", http.StatusBadRequest)
		return
	}
	if err := h.st.DeleteServer(r.Context(), id); err != nil {
		if errors.Is(err, store.ErrNotFound) {
			h.notFound(w)
			return
		}
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "server.delete", id, "")
	redirect(w, r, "/admin/servers", "deleted")
}
