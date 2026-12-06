package admin

import (
	"errors"
	"fmt"
	"net/http"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// stripeBase is the Stripe dashboard for links ("" without Stripe).
func (h *Handler) stripeBase() string {
	switch {
	case h.cfg.Stripe == nil:
		return ""
	case h.cfg.Stripe.TestMode():
		return "https://dashboard.stripe.com/test"
	}
	return "https://dashboard.stripe.com"
}

// salesStatus is what the dashboard says about selling.
type salesStatus struct {
	Stripe     bool // configured
	TestMode   bool
	Seller     bool // seller details complete
	ForSale    int  // plans for sale
	SalesOpen  bool // the switch
	Selling    bool // customers can buy now
	FreeAccess bool // effective
	FreeSet    bool // set in the dashboard (not the default)
	FreeEnv    bool // NOVER_FREE_ACCESS
	SetupHint  string
}

func (h *Handler) salesStatus(r *http.Request) (salesStatus, store.Settings, error) {
	set, err := h.st.Settings(r.Context())
	if err != nil {
		return salesStatus{}, set, err
	}
	plans, err := h.st.PlansForSale(r.Context())
	if err != nil {
		return salesStatus{}, set, err
	}
	s := salesStatus{Stripe: h.cfg.Stripe != nil, Seller: set.SellerComplete(), ForSale: len(plans),
		SalesOpen: set.SalesOpen, FreeAccess: set.FreeAccessOr(h.cfg.FreeAccess), FreeSet: set.FreeAccess != nil,
		FreeEnv: h.cfg.FreeAccess, SetupHint: h.cfg.StripeSetupHint}
	s.TestMode = s.Stripe && h.cfg.Stripe.TestMode()
	s.Selling = s.Stripe && s.Seller && s.SalesOpen && s.ForSale > 0
	return s, set, nil
}

// ------------------------------------------------------------- plans

func (h *Handler) plans(w http.ResponseWriter, r *http.Request, a *actx) {
	list, err := h.st.ListPlans(r.Context())
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "plans", a, map[string]any{"Plans": list})
}

func (h *Handler) planForm(w http.ResponseWriter, r *http.Request, a *actx) {
	data := map[string]any{"New": true, "P": store.Plan{MaxDevices: 5, Currency: "dkk", Interval: "month"}, "Price": ""}
	if id := r.PathValue("id"); id != "" {
		p, err := h.st.PlanByID(r.Context(), id)
		if errors.Is(err, store.ErrNotFound) {
			h.notFound(w)
			return
		}
		if err != nil {
			h.fail(w, r, err)
			return
		}
		data = map[string]any{"New": false, "P": p, "Price": priceInput(p.PriceMinor)}
	}
	h.render(w, r, "plan", a, data)
}

var planIDRE = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{0,30}[a-z0-9]$`)

// parseKroner reads a price in kroner ("49", "49,50", "449.00") as øre.
func parseKroner(s string) (int, error) {
	s = strings.TrimSpace(strings.TrimSuffix(strings.TrimSpace(strings.ToLower(s)), "kr"))
	s = strings.TrimSuffix(strings.TrimSpace(s), ".")
	if s == "" {
		return 0, errors.New("empty")
	}
	whole, frac, _ := strings.Cut(strings.ReplaceAll(s, ",", "."), ".")
	if len(frac) > 2 || strings.Contains(frac, ".") {
		return 0, errors.New("at most two decimals")
	}
	for len(frac) < 2 {
		frac += "0"
	}
	w, err1 := strconv.Atoi(whole)
	f, err2 := strconv.Atoi(frac)
	if err1 != nil || err2 != nil || w < 0 || f < 0 || w > 1_000_000 {
		return 0, errors.New("not a price")
	}
	return w*100 + f, nil
}

func priceInput(p *int) string {
	if p == nil {
		return ""
	}
	if *p%100 == 0 {
		return strconv.Itoa(*p / 100)
	}
	return fmt.Sprintf("%d,%02d", *p/100, *p%100)
}

// planFromForm validates the plan form.
func planFromForm(get func(string) string) (store.Plan, string, error) {
	p := store.Plan{ID: strings.TrimSpace(get("id")), Name: strings.TrimSpace(get("name")), Currency: "dkk",
		Interval: get("interval"), ForSale: get("for_sale") == "on"}
	price := strings.TrimSpace(get("price"))
	switch {
	case !planIDRE.MatchString(p.ID):
		return p, price, errors.New("ID: 2 to 32 lowercase letters, digits and dashes, e.g. maaned")
	case p.Name == "" || utf8.RuneCountInString(p.Name) > 64:
		return p, price, errors.New("name: 1 to 64 characters; customers see it")
	case p.Interval != "" && p.Interval != "month" && p.Interval != "year":
		return p, price, errors.New("invalid billing period")
	}
	n, err := strconv.Atoi(strings.TrimSpace(get("max_devices")))
	if err != nil || n < 1 || n > 100 {
		return p, price, errors.New("devices: 1 to 100")
	}
	p.MaxDevices = n
	if s := strings.TrimSpace(get("sort")); s != "" {
		if p.Sort, err = strconv.Atoi(s); err != nil || p.Sort < -1000 || p.Sort > 1000 {
			return p, price, errors.New("order: a number from -1000 to 1000")
		}
	}
	if price != "" {
		v, err := parseKroner(price)
		if err != nil || v < 100 {
			return p, price, errors.New("price: in kroner, at least 1, e.g. 49 or 49,50")
		}
		p.PriceMinor = &v
	}
	if p.ForSale && (p.PriceMinor == nil || p.Interval == "") {
		return p, price, errors.New("a plan for sale needs a price and a billing period")
	}
	return p, price, nil
}

func (h *Handler) planSave(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	isNew := id == ""
	get := func(k string) string {
		if k == "id" && !isNew {
			return id
		}
		return r.PostFormValue(k)
	}
	p, price, err := planFromForm(get)
	if err != nil {
		w.WriteHeader(http.StatusBadRequest)
		h.render(w, r, "plan", a, map[string]any{"New": isNew, "P": p, "Price": price, "Error": err.Error()})
		return
	}
	if isNew {
		if _, err := h.st.PlanByID(r.Context(), p.ID); err == nil {
			w.WriteHeader(http.StatusConflict)
			h.render(w, r, "plan", a, map[string]any{"New": true, "P": p, "Price": price, "Error": "A plan with this ID exists."})
			return
		}
	} else if _, err := h.st.PlanByID(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		h.notFound(w)
		return
	}
	if err := h.st.SavePlan(r.Context(), p); err != nil {
		h.fail(w, r, err)
		return
	}
	detail := p.Name
	if p.PriceMinor != nil {
		detail += fmt.Sprintf(" %d øre/%s", *p.PriceMinor, p.Interval)
	}
	if p.ForSale {
		detail += " for sale"
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "plan.save", p.ID, detail)
	redirect(w, r, "/admin/plans", "saved")
}

func (h *Handler) planDelete(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	err := h.st.DeletePlan(r.Context(), id)
	switch {
	case errors.Is(err, store.ErrNotFound):
		h.notFound(w)
		return
	case errors.Is(err, store.ErrInUse):
		http.Error(w, "Subscriptions or codes use this plan, so it cannot be deleted. Take it off sale instead.", http.StatusConflict)
		return
	case err != nil:
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "plan.delete", id, "")
	redirect(w, r, "/admin/plans", "plan-deleted")
}

// ------------------------------------------------------------- codes

func (h *Handler) codes(w http.ResponseWriter, r *http.Request, a *actx) {
	h.codesPage(w, r, a, http.StatusOK, "", nil)
}

func (h *Handler) codesPage(w http.ResponseWriter, r *http.Request, a *actx, status int, errMsg string, form map[string]string) {
	batches, err := h.st.ListCodeBatches(r.Context(), 200)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	plans, err := h.st.ListPlans(r.Context())
	if err != nil {
		h.fail(w, r, err)
		return
	}
	if form == nil {
		form = map[string]string{"days": "30", "count": "10"}
	}
	w.WriteHeader(status)
	h.render(w, r, "codes", a, map[string]any{"Batches": batches, "Plans": plans, "Error": errMsg, "F": form})
}

// MaxCodesPerBatch limits one batch.
const MaxCodesPerBatch = 500

func (h *Handler) codesCreate(w http.ResponseWriter, r *http.Request, a *actx) {
	ctx := r.Context()
	form := map[string]string{"plan": r.PostFormValue("plan"), "days": strings.TrimSpace(r.PostFormValue("days")),
		"count": strings.TrimSpace(r.PostFormValue("count")), "note": strings.TrimSpace(r.PostFormValue("note")),
		"expires": strings.TrimSpace(r.PostFormValue("expires"))}
	bad := func(msg string) { h.codesPage(w, r, a, http.StatusBadRequest, msg, form) }
	plan, err := h.st.PlanByID(ctx, form["plan"])
	if err != nil {
		bad("Choose a plan.")
		return
	}
	days, err := strconv.Atoi(form["days"])
	if err != nil || days < 1 || days > 3660 {
		bad("Days: 1 to 3660.")
		return
	}
	count, err := strconv.Atoi(form["count"])
	if err != nil || count < 1 || count > MaxCodesPerBatch {
		bad(fmt.Sprintf("Number of codes: 1 to %d.", MaxCodesPerBatch))
		return
	}
	if utf8.RuneCountInString(form["note"]) > 200 {
		bad("Note: up to 200 characters.")
		return
	}
	var expires *time.Time
	if form["expires"] != "" {
		t, err := time.Parse("2006-01-02", form["expires"])
		if err != nil || !t.After(time.Now()) {
			bad("Last day to redeem: a future date (YYYY-MM-DD), or empty.")
			return
		}
		t = t.Add(24*time.Hour - time.Second)
		expires = &t
	}
	codes := make([]string, 0, count)
	rows := make([]store.NewCode, 0, count)
	for range count {
		c, hash, hint, err := secret.NewRedeemCode()
		if err != nil {
			h.fail(w, r, err)
			return
		}
		codes = append(codes, c)
		rows = append(rows, store.NewCode{Hash: hash, Hint: hint})
	}
	id, err := h.st.CreateCodeBatch(ctx, plan.ID, days, form["note"], expires, a.user.ID, rows)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(ctx, a.user.ID, "codes.create", id, fmt.Sprintf("%d × %d days of %s", count, days, plan.ID))
	h.render(w, r, "codesnew", a, map[string]any{"ID": id, "Plan": plan, "Days": days, "Codes": codes,
		"Text": strings.Join(codes, "\n"), "Expires": expires, "Note": form["note"]})
}

func (h *Handler) codeBatch(w http.ResponseWriter, r *http.Request, a *actx) {
	b, err := h.st.CodeBatchByID(r.Context(), r.PathValue("id"))
	if errors.Is(err, store.ErrNotFound) {
		h.notFound(w)
		return
	}
	if err != nil {
		h.fail(w, r, err)
		return
	}
	list, err := h.st.BatchCodes(r.Context(), b.ID)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	h.render(w, r, "codebatch", a, map[string]any{"B": b, "Codes": list})
}

func (h *Handler) codesDisable(w http.ResponseWriter, r *http.Request, a *actx) {
	id := r.PathValue("id")
	if _, err := h.st.CodeBatchByID(r.Context(), id); errors.Is(err, store.ErrNotFound) {
		h.notFound(w)
		return
	} else if err != nil {
		h.fail(w, r, err)
		return
	}
	n, err := h.st.DisableCodes(r.Context(), id, r.PostFormValue("code"))
	if err != nil {
		h.fail(w, r, err)
		return
	}
	_ = h.st.Audit(r.Context(), a.user.ID, "codes.disable", id, fmt.Sprintf("%d codes", n))
	redirect(w, r, "/admin/codes/"+id, "codes-disabled")
}

// ------------------------------------------------------------- payments

func (h *Handler) payments(w http.ResponseWriter, r *http.Request, a *actx) {
	p := pageParam(r)
	list, err := h.st.ListPayments(r.Context(), perPage+1, (p-1)*perPage)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	more := len(list) > perPage
	if more {
		list = list[:perPage]
	}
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
	h.render(w, r, "payments", a, map[string]any{"Payments": list, "Sales": sales, "S": status, "Page": p,
		"Prev": p - 1, "Next": p + 1, "More": more, "StripeBase": h.stripeBase()})
}

// ------------------------------------------------------------- settings

func (h *Handler) settings(w http.ResponseWriter, r *http.Request, a *actx) {
	h.settingsPage(w, r, a, http.StatusOK, "")
}

func (h *Handler) settingsPage(w http.ResponseWriter, r *http.Request, a *actx, status int, errMsg string) {
	st, set, err := h.salesStatus(r)
	if err != nil {
		h.fail(w, r, err)
		return
	}
	w.WriteHeader(status)
	h.render(w, r, "settings", a, map[string]any{"S": st, "Set": set, "Error": errMsg})
}

var cvrRE = regexp.MustCompile(`^[0-9]{8}$`)

func (h *Handler) settingsSave(w http.ResponseWriter, r *http.Request, a *actx) {
	ctx := r.Context()
	bad := func(msg string) { h.settingsPage(w, r, a, http.StatusBadRequest, msg) }
	section := r.PathValue("section")
	var detail string
	switch section {
	case "access":
		switch v := r.PostFormValue("free_access"); v {
		case "default":
			if err := h.st.SetSetting(ctx, "free_access", "", true); err != nil {
				h.fail(w, r, err)
				return
			}
		case "on", "off":
			if err := h.st.SetSetting(ctx, "free_access", strconv.FormatBool(v == "on"), false); err != nil {
				h.fail(w, r, err)
				return
			}
		default:
			bad("Choose a setting for free access.")
			return
		}
		detail = "free access " + r.PostFormValue("free_access")
	case "sales":
		open := r.PostFormValue("sales_open") == "on"
		if open {
			st, _, err := h.salesStatus(r)
			if err != nil {
				h.fail(w, r, err)
				return
			}
			switch {
			case !st.Stripe:
				bad("Card payments are not set up. Run the Stripe setup on the server first.")
				return
			case !st.Seller:
				bad("Fill in the seller details first: customers must see who sells.")
				return
			case st.ForSale == 0:
				bad("No plan is for sale. Put a plan with a price on sale first.")
				return
			}
		}
		if err := h.st.SetSetting(ctx, "sales_open", strconv.FormatBool(open), false); err != nil {
			h.fail(w, r, err)
			return
		}
		detail = "sales open " + strconv.FormatBool(open)
	case "seller":
		name := strings.TrimSpace(r.PostFormValue("name"))
		address := strings.Join(strings.Fields(strings.ReplaceAll(r.PostFormValue("address"), "\n", ", ")), " ")
		address = strings.ReplaceAll(address, " ,", ",")
		cvr := strings.ReplaceAll(strings.TrimSpace(r.PostFormValue("cvr")), " ", "")
		email := strings.ToLower(strings.TrimSpace(r.PostFormValue("email")))
		switch {
		case utf8.RuneCountInString(name) > 120 || utf8.RuneCountInString(address) > 300:
			bad("Name up to 120 and address up to 300 characters.")
			return
		case cvr != "" && !cvrRE.MatchString(cvr):
			bad("CVR number: 8 digits, or empty.")
			return
		case email != "" && (!strings.Contains(email, "@") || len(email) > 254 || strings.ContainsAny(email, " <>\"")):
			bad("E-mail: a valid address customers can write to.")
			return
		}
		if err := h.st.SaveSeller(ctx, name, address, cvr, email); err != nil {
			h.fail(w, r, err)
			return
		}
		detail = "seller details"
	default:
		h.notFound(w)
		return
	}
	_ = h.st.Audit(ctx, a.user.ID, "settings."+section, "", detail)
	redirect(w, r, "/admin/settings", "saved")
}
