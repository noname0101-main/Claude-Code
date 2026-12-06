package api

import (
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

const weakPasswordDA = "Adgangskoden skal være 10 til 128 tegn og må ikke være din e-mailadresse."

// ------------------------------------------------------------- sign in

func (u *webUI) loginPage(w http.ResponseWriter, r *http.Request) {
	u.render(w, r, http.StatusOK, "login", nil, "", map[string]any{"Next": safeNext(r.URL.Query().Get("videre")),
		"Registration": u.s.cfg.AllowRegistration})
}

func (u *webUI) loginSubmit(w http.ResponseWriter, r *http.Request) {
	email, _ := NormalizeEmail(r.PostFormValue("email"))
	next := safeNext(r.PostFormValue("videre"))
	fail := func(status int, msg string) {
		u.render(w, r, status, "login", nil, msg, map[string]any{"Email": r.PostFormValue("email"), "Next": next,
			"Registration": u.s.cfg.AllowRegistration})
	}
	if ok, wait := u.s.rl.loginIP.Allow(u.s.clientIP(r).String()); !ok {
		fail(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	if ok, wait := u.s.rl.loginEmail.Allow(email); !ok {
		fail(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	usr, err := u.s.st.UserByEmail(r.Context(), email)
	if err != nil && !errors.Is(err, store.ErrNotFound) {
		u.fail(w, r, err)
		return
	}
	password := r.PostFormValue("password")
	ok, err := secret.VerifyPassword(r.Context(), password, usr.PasswordHash) // empty hash: dummy check
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if !ok || usr.ID == "" {
		fail(http.StatusUnauthorized, "Forkert e-mail eller adgangskode.")
		return
	}
	if usr.DisabledAt != nil {
		fail(http.StatusForbidden, "Kontoen er spærret. Skriv til os, hvis du mener, det er en fejl.")
		return
	}
	if secret.NeedsRehash(usr.PasswordHash) {
		if h, err := secret.HashPassword(r.Context(), password); err == nil {
			_ = u.s.st.SetPassword(r.Context(), usr.ID, h)
		}
	}
	if err := u.signIn(r.Context(), w, usr.ID); err != nil {
		u.fail(w, r, err)
		return
	}
	http.Redirect(w, r, next, http.StatusSeeOther)
}

func (u *webUI) signupPage(w http.ResponseWriter, r *http.Request) {
	u.render(w, r, http.StatusOK, "signup", nil, "", map[string]any{"Open": u.s.cfg.AllowRegistration,
		"Next": safeNext(r.URL.Query().Get("videre"))})
}

func (u *webUI) signupSubmit(w http.ResponseWriter, r *http.Request) {
	next := safeNext(r.PostFormValue("videre"))
	fail := func(status int, msg string) {
		u.render(w, r, status, "signup", nil, msg, map[string]any{"Open": u.s.cfg.AllowRegistration,
			"Email": r.PostFormValue("email"), "Next": next})
	}
	if !u.s.cfg.AllowRegistration {
		fail(http.StatusForbidden, "Der kan ikke oprettes konti lige nu.")
		return
	}
	email, ok := NormalizeEmail(r.PostFormValue("email"))
	if !ok {
		fail(http.StatusBadRequest, "Skriv en gyldig e-mailadresse.")
		return
	}
	password := r.PostFormValue("password")
	if err := secret.CheckPolicy(password, email); err != nil {
		fail(http.StatusBadRequest, weakPasswordDA)
		return
	}
	if ok, wait := u.s.rl.registerIP.Allow(u.s.clientIP(r).String()); !ok {
		fail(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	usr, err := u.s.createAccount(r.Context(), email, password)
	if errors.Is(err, store.ErrConflict) {
		fail(http.StatusConflict, "Der findes allerede en konto med denne e-mail. Log ind, eller nulstil adgangskoden.")
		return
	}
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if err := u.signIn(r.Context(), w, usr.ID); err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, next, "")
}

func (u *webUI) forgotPage(w http.ResponseWriter, r *http.Request) {
	u.render(w, r, http.StatusOK, "forgot", nil, "", map[string]any{"Mail": u.s.mail.Kind() != "none"})
}

// forgotSubmit sends a reset code. The answer is the same whether or not
// the account exists.
func (u *webUI) forgotSubmit(w http.ResponseWriter, r *http.Request) {
	email, valid := NormalizeEmail(r.PostFormValue("email"))
	if ok, wait := u.s.rl.resetIP.Allow(u.s.clientIP(r).String()); !ok {
		u.render(w, r, http.StatusTooManyRequests, "forgot", nil, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.",
			map[string]any{"Mail": u.s.mail.Kind() != "none", "Email": r.PostFormValue("email")})
		return
	}
	if !valid {
		u.render(w, r, http.StatusBadRequest, "forgot", nil, "Skriv en gyldig e-mailadresse.",
			map[string]any{"Mail": u.s.mail.Kind() != "none", "Email": r.PostFormValue("email")})
		return
	}
	u.s.startReset(email)
	u.render(w, r, http.StatusOK, "reset", nil, "", map[string]any{"Email": email})
}

func (u *webUI) resetSubmit(w http.ResponseWriter, r *http.Request) {
	email, _ := NormalizeEmail(r.PostFormValue("email"))
	fail := func(status int, msg string) {
		u.render(w, r, status, "reset", nil, msg, map[string]any{"Email": email})
	}
	if ok, wait := u.s.rl.confirmIP.Allow(u.s.clientIP(r).String()); !ok {
		fail(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	if ok, wait := u.s.rl.confirmEmail.Allow(email); !ok {
		fail(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	password := r.PostFormValue("password")
	if err := secret.CheckPolicy(password, email); err != nil {
		fail(http.StatusBadRequest, weakPasswordDA)
		return
	}
	err := u.s.finishReset(r.Context(), email, r.PostFormValue("code"), password)
	if errors.Is(err, errInvalidCode) {
		fail(http.StatusBadRequest, "Koden er forkert eller udløbet. Bed om en ny.")
		return
	}
	if err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, "/konto/log-ind", "nulstillet")
}

func (u *webUI) logout(w http.ResponseWriter, r *http.Request, a *wctx) {
	_ = u.s.st.DeleteSession(r.Context(), a.user.ID, a.session.ID)
	u.setCookie(w, "", -1)
	webRedirect(w, r, "/konto/log-ind", "ude")
}

// ------------------------------------------------------------- overview

// subView is the customer's access, as the panel explains it.
type subView struct {
	Has        bool // there is a subscription row (or free access)
	Active     bool
	Free       bool // free access for everyone
	PlanName   string
	MaxDevices int
	Source     string
	End        *time.Time // access ends (nil: no end date)
	RenewsAt   *time.Time
	AutoRenews bool
	Canceling  bool // paid, stopped at the end of the period
	PastDue    bool // a renewal payment failed and is being retried
	Deferred   bool // paid subscription whose first charge is still ahead
}

func (u *webUI) subView(r *http.Request, userID string) (subView, *store.Subscription, error) {
	own, err := u.s.st.SubscriptionFor(r.Context(), userID)
	if err != nil {
		return subView{}, nil, err
	}
	eff, err := u.s.subscriptionFor(r.Context(), userID)
	if err != nil {
		return subView{}, nil, err
	}
	v := subView{MaxDevices: u.s.maxDevices(eff)}
	if eff == nil {
		return v, own, nil
	}
	v.Has, v.Active, v.PlanName, v.Source = true, eff.Active(), eff.Plan.Name, eff.Source
	v.Free = eff.Source == "free"
	v.End = eff.CurrentPeriodEnd
	if eff.Source == "stripe" {
		v.RenewsAt = eff.RenewsAt
		v.AutoRenews = eff.AutoRenews()
		v.Canceling = eff.Active() && eff.CancelAtPeriodEnd
		v.PastDue = eff.StripeStatus == "past_due"
		v.Deferred = eff.StripeStatus == "trialing"
		if eff.RenewsAt != nil {
			// Access shown to the customer ends with the paid period, not
			// with the short grace period after it.
			v.End = eff.RenewsAt
		}
	}
	return v, own, nil
}

// buyBlock says why the customer cannot start a purchase now ("" if they
// can), given their own subscription.
func buyBlock(own *store.Subscription, sales salesState) string {
	switch {
	case !sales.Open:
		return sales.Reason
	case own == nil || !own.Active():
		return ""
	case own.Source == "stripe" && !own.CancelAtPeriodEnd:
		return "Du har allerede et abonnement, der fornyes automatisk. Du kan skifte kort eller opsige det under Betaling."
	case own.Source == "stripe":
		return "Dit abonnement er opsagt, men løber stadig. Vil du fortsætte, kan du genoptage det under Betaling."
	case own.CurrentPeriodEnd == nil:
		return "Du har adgang uden udløbsdato, så du behøver ikke købe."
	}
	return ""
}

// firstCharge is when a new purchase is first charged: when the customer's
// current access (from a code or granted by us) ends, if that is far
// enough ahead for Stripe; otherwise now (zero time).
func firstCharge(own *store.Subscription, now time.Time) time.Time {
	if own == nil || !own.Active() || own.Source == "stripe" || own.CurrentPeriodEnd == nil {
		return time.Time{}
	}
	// A margin on top of Stripe's minimum, for the time the customer
	// spends on the payment page.
	if own.CurrentPeriodEnd.Sub(now) < billing.MinFirstChargeDelay+time.Hour {
		return time.Time{}
	}
	return own.CurrentPeriodEnd.UTC().Truncate(time.Second)
}

func (u *webUI) overview(w http.ResponseWriter, r *http.Request, a *wctx) {
	u.overviewWith(w, r, a, http.StatusOK, "")
}

// overviewWith shows the overview, with an error message after a form on
// it failed.
func (u *webUI) overviewWith(w http.ResponseWriter, r *http.Request, a *wctx, status int, msg string) {
	ctx := r.Context()
	sv, own, err := u.subView(r, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	plans, err := u.s.st.PlansForSale(ctx)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	set, err := u.s.settings(ctx)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	payments, err := u.s.st.PaymentsForUser(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	codes, err := u.s.st.CodesRedeemedBy(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	n, err := u.s.st.CountDevices(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	customer, err := u.s.st.StripeCustomer(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	sales := u.s.sales(set)
	u.render(w, r, status, "overview", a, msg, map[string]any{
		"Sub": sv, "Plans": plans, "Sales": sales, "BuyBlock": buyBlock(own, sales),
		"FirstCharge": firstCharge(own, time.Now()), "Payments": payments, "Codes": codes, "Devices": n,
		"Portal": customer != "" && u.s.cfg.Stripe != nil, "Mail": u.s.mail.Kind() != "none",
		"FreeForAll": set.FreeAccessOr(u.s.cfg.FreeAccess),
	})
}

// ------------------------------------------------------------- buying

func (u *webUI) buyContext(r *http.Request, a *wctx) (plan store.Plan, own *store.Subscription, block string, err error) {
	ctx := r.Context()
	plan, err = u.s.st.PlanByID(ctx, r.PathValue("plan"))
	if errors.Is(err, store.ErrNotFound) || err == nil && (!plan.ForSale || plan.PriceMinor == nil) {
		return plan, nil, "", store.ErrNotFound
	}
	if err != nil {
		return
	}
	own, err = u.s.st.SubscriptionFor(ctx, a.user.ID)
	if err != nil {
		return
	}
	set, err := u.s.settings(ctx)
	if err != nil {
		return
	}
	return plan, own, buyBlock(own, u.s.sales(set)), nil
}

func (u *webUI) buyData(plan store.Plan, own *store.Subscription, r *http.Request) map[string]any {
	set, _ := u.s.settings(r.Context())
	sales := u.s.sales(set)
	return map[string]any{"Plan": plan, "FirstCharge": firstCharge(own, time.Now()),
		"FreeForAll": set.FreeAccessOr(u.s.cfg.FreeAccess), "Blocked": buyBlock(own, sales) != ""}
}

func (u *webUI) buyPage(w http.ResponseWriter, r *http.Request, a *wctx) {
	plan, own, block, err := u.buyContext(r, a)
	if errors.Is(err, store.ErrNotFound) {
		u.message(w, r, a, http.StatusNotFound, "Abonnementet findes ikke", "Det abonnement, linket peger på, findes ikke eller sælges ikke længere. Se de abonnementer, der kan købes, på Min konto.")
		return
	}
	if err != nil {
		u.fail(w, r, err)
		return
	}
	u.render(w, r, http.StatusOK, "buy", a, block, u.buyData(plan, own, r))
}

func (u *webUI) buySubmit(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	plan, own, block, err := u.buyContext(r, a)
	if errors.Is(err, store.ErrNotFound) {
		u.message(w, r, a, http.StatusNotFound, "Abonnementet findes ikke", "Det abonnement, linket peger på, findes ikke eller sælges ikke længere. Se de abonnementer, der kan købes, på Min konto.")
		return
	}
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if block != "" {
		u.render(w, r, http.StatusConflict, "buy", a, block, u.buyData(plan, own, r))
		return
	}
	if r.PostFormValue("vilkaar") != "ja" || r.PostFormValue("start") != "ja" {
		u.render(w, r, http.StatusBadRequest, "buy", a, "Sæt begge flueben for at gå videre til betaling.", u.buyData(plan, own, r))
		return
	}
	customer, err := u.s.st.StripeCustomer(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if customer == "" {
		if customer, err = u.s.cfg.Stripe.CreateCustomer(ctx, a.user.Email, a.user.ID); err == nil {
			err = u.s.st.SetStripeCustomer(ctx, a.user.ID, customer)
		}
		if err != nil {
			u.s.log.Error("stripe: create customer", "err", err)
			u.render(w, r, http.StatusBadGateway, "buy", a, "Vi kunne ikke få forbindelse til betalingen. Prøv igen om lidt.", u.buyData(plan, own, r))
			return
		}
	}
	base := u.s.cfg.PublicURL + "/konto/"
	checkout, err := u.s.cfg.Stripe.CreateCheckout(ctx, billing.Checkout{Customer: customer, UserID: a.user.ID,
		PlanID: plan.ID, PlanName: plan.Name, AmountMinor: *plan.PriceMinor, Currency: plan.Currency,
		Interval: plan.Interval, SuccessURL: base + "betalt?session_id={CHECKOUT_SESSION_ID}",
		CancelURL: base + "?ok=afbrudt", Locale: "da", FirstCharge: firstCharge(own, time.Now())})
	if err != nil {
		u.s.log.Error("stripe: create checkout", "err", err)
		u.render(w, r, http.StatusBadGateway, "buy", a, "Vi kunne ikke få forbindelse til betalingen. Prøv igen om lidt.", u.buyData(plan, own, r))
		return
	}
	http.Redirect(w, r, checkout, http.StatusSeeOther)
}

// paid is where Stripe sends the customer after paying. The subscription
// is read from Stripe right away, so it shows without waiting for the
// webhook (which brings the same state, too).
func (u *webUI) paid(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	id := r.URL.Query().Get("session_id")
	if u.s.cfg.Stripe == nil || id == "" {
		webRedirect(w, r, "/konto/", "")
		return
	}
	customer, err := u.s.st.StripeCustomer(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	res, err := u.s.cfg.Stripe.CheckoutSession(ctx, id)
	if err != nil || customer == "" || res.Customer != customer || !res.Complete || res.Subscription == "" {
		if err != nil {
			u.s.log.Warn("stripe: read checkout session", "err", err)
		}
		webRedirect(w, r, "/konto/", "betalt-snart")
		return
	}
	if err := u.s.syncStripeSubscription(ctx, res.Subscription); err != nil {
		u.s.log.Warn("stripe: sync after checkout", "err", err)
		webRedirect(w, r, "/konto/", "betalt-snart")
		return
	}
	webRedirect(w, r, "/konto/", "betalt")
}

// portal opens Stripe's customer portal: card, invoices, cancel or resume.
func (u *webUI) portal(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	customer, err := u.s.st.StripeCustomer(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if customer == "" || u.s.cfg.Stripe == nil {
		u.message(w, r, a, http.StatusNotFound, "Ingen betalinger", "Du har ikke betalt med kort hos os, så der er ingen betalinger eller kort at administrere.")
		return
	}
	link, err := u.s.cfg.Stripe.PortalSession(ctx, customer, u.s.cfg.PublicURL+"/konto/", u.s.cfg.StripePortalConfig)
	if err != nil {
		u.s.log.Error("stripe: portal session", "err", err)
		u.message(w, r, a, http.StatusBadGateway, "Betalingssiden kunne ikke åbnes", "Vi kunne ikke få forbindelse til betalingsudbyderen. Prøv igen om lidt.")
		return
	}
	http.Redirect(w, r, link, http.StatusSeeOther)
}

// redeem adds a code's days to the customer's subscription.
func (u *webUI) redeem(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	again := func(status int, msg string) { u.overviewWith(w, r, a, status, msg) }
	if ok, wait := u.s.rl.codeUser.Allow(a.user.ID); !ok {
		again(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	if ok, wait := u.s.rl.codeIP.Allow(u.s.clientIP(r).String()); !ok {
		again(http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	code := strings.TrimSpace(r.PostFormValue("kode"))
	if code == "" || len(code) > 64 {
		again(http.StatusBadRequest, "Skriv koden.")
		return
	}
	res, err := u.s.st.RedeemCode(ctx, a.user.ID, secret.HashRedeemCode(code))
	switch {
	case errors.Is(err, store.ErrCodeInvalid):
		again(http.StatusBadRequest, "Koden findes ikke, er brugt eller er udløbet. Tjek, at du har skrevet den rigtigt.")
		return
	case errors.Is(err, store.ErrCodeAutoRenew):
		again(http.StatusConflict, "Du har et betalt abonnement, der stadig løber. Koden kan bruges, når det er slut.")
		return
	case errors.Is(err, store.ErrCodeUnlimited):
		again(http.StatusConflict, "Du har allerede adgang uden udløbsdato. Gem koden, eller giv den til en anden.")
		return
	case err != nil:
		u.fail(w, r, err)
		return
	}
	_ = u.s.st.Audit(ctx, a.user.ID, "code.redeem", a.user.Email, res.PlanName)
	webRedirect(w, r, "/konto/", "kode")
}

// ------------------------------------------------------------- devices

func (u *webUI) devices(w http.ResponseWriter, r *http.Request, a *wctx) {
	list, err := u.s.st.ListDevices(r.Context(), a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	sub, err := u.s.subscriptionFor(r.Context(), a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	u.render(w, r, http.StatusOK, "devices", a, "", map[string]any{"Devices": list, "Max": u.s.maxDevices(sub)})
}

func (u *webUI) renameDevice(w http.ResponseWriter, r *http.Request, a *wctx) {
	name, ok := validDeviceName(r.PostFormValue("name"))
	if !ok {
		u.message(w, r, a, http.StatusBadRequest, "Navnet blev ikke gemt", "Et enhedsnavn skal være 1 til 64 tegn. Gå tilbage og prøv igen.")
		return
	}
	_, err := u.s.st.RenameDevice(r.Context(), a.user.ID, r.PathValue("id"), name)
	if errors.Is(err, store.ErrNotFound) {
		u.message(w, r, a, http.StatusNotFound, "Enheden findes ikke", "Enheden er måske allerede slettet, fra appen eller i en anden fane.")
		return
	}
	if err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, "/konto/enheder", "gemt")
}

func (u *webUI) deleteDevice(w http.ResponseWriter, r *http.Request, a *wctx) {
	err := u.s.st.DeleteDevice(r.Context(), a.user.ID, r.PathValue("id"))
	if errors.Is(err, store.ErrNotFound) {
		u.message(w, r, a, http.StatusNotFound, "Enheden findes ikke", "Enheden er måske allerede slettet, fra appen eller i en anden fane.")
		return
	}
	if err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, "/konto/enheder", "slettet")
}

// ------------------------------------------------------------- settings

func (u *webUI) settingsData(r *http.Request, a *wctx) (map[string]any, error) {
	apps, err := u.s.st.ListSessions(r.Context(), a.user.ID, "app")
	if err != nil {
		return nil, err
	}
	webs, err := u.s.st.ListSessions(r.Context(), a.user.ID, "web")
	if err != nil {
		return nil, err
	}
	return map[string]any{"Apps": apps, "Webs": webs, "Current": a.session.ID, "Mail": u.s.mail.Kind() != "none",
		"Admin": a.user.Role == "admin"}, nil
}

func (u *webUI) settingsPage(w http.ResponseWriter, r *http.Request, a *wctx) {
	u.settingsWith(w, r, a, http.StatusOK, "")
}

func (u *webUI) settingsWith(w http.ResponseWriter, r *http.Request, a *wctx, status int, msg string) {
	data, err := u.settingsData(r, a)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	u.render(w, r, status, "settings", a, msg, data)
}

func (u *webUI) verifySend(w http.ResponseWriter, r *http.Request, a *wctx) {
	if ok, wait := u.s.rl.verifyUser.Allow(a.user.ID); !ok {
		u.settingsWith(w, r, a, http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	if a.user.EmailVerifiedAt == nil {
		u.s.sendCode(a.user, "verify_email")
	}
	webRedirect(w, r, "/konto/indstillinger", "sendt")
}

func (u *webUI) verifyConfirm(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	if ok, wait := u.s.rl.verifyUser.Allow(a.user.ID); !ok {
		u.settingsWith(w, r, a, http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return
	}
	ok, err := u.s.st.ConsumeCode(ctx, a.user.ID, "verify_email", secret.HashCode(r.PostFormValue("code")))
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if !ok {
		u.settingsWith(w, r, a, http.StatusBadRequest, "Koden er forkert eller udløbet. Bed om en ny.")
		return
	}
	if err := u.s.st.SetEmailVerified(ctx, a.user.ID); err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, "/konto/indstillinger", "bekraeftet")
}

// checkPassword verifies the customer's current password (rate limited)
// and shows the settings page with an error if it is wrong.
func (u *webUI) checkPassword(w http.ResponseWriter, r *http.Request, a *wctx, password string) bool {
	if ok, wait := u.s.rl.loginEmail.Allow(a.user.Email); !ok {
		u.settingsWith(w, r, a, http.StatusTooManyRequests, "For mange forsøg. Vent "+waitText(wait)+" og prøv igen.")
		return false
	}
	ok, err := secret.VerifyPassword(r.Context(), password, a.user.PasswordHash)
	if err != nil {
		u.fail(w, r, err)
		return false
	}
	if !ok {
		u.settingsWith(w, r, a, http.StatusUnauthorized, "Din nuværende adgangskode er forkert.")
		return false
	}
	return true
}

func (u *webUI) changePassword(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	next := r.PostFormValue("new")
	if err := secret.CheckPolicy(next, a.user.Email); err != nil {
		u.settingsWith(w, r, a, http.StatusBadRequest, weakPasswordDA)
		return
	}
	if !u.checkPassword(w, r, a, r.PostFormValue("current")) {
		return
	}
	hash, err := secret.HashPassword(ctx, next)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	if err := u.s.st.SetPassword(ctx, a.user.ID, hash); err != nil {
		u.fail(w, r, err)
		return
	}
	if err := u.s.st.DeleteSessions(ctx, a.user.ID, a.session.ID); err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, "/konto/indstillinger", "adgangskode")
}

func (u *webUI) signOutEverywhere(w http.ResponseWriter, r *http.Request, a *wctx) {
	if err := u.s.st.DeleteSessions(r.Context(), a.user.ID, a.session.ID); err != nil {
		u.fail(w, r, err)
		return
	}
	webRedirect(w, r, "/konto/indstillinger", "logget-ud")
}

// export sends everything NOVER stores about the customer, as JSON.
func (u *webUI) export(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	sub, err := u.s.st.SubscriptionFor(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	devs, err := u.s.st.ListDevices(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	var sessions []store.Session
	for _, kind := range []string{"app", "web"} {
		list, err := u.s.st.ListSessions(ctx, a.user.ID, kind)
		if err != nil {
			u.fail(w, r, err)
			return
		}
		sessions = append(sessions, list...)
	}
	payments, err := u.s.st.PaymentsForUser(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	codes, err := u.s.st.CodesRedeemedBy(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	customer, err := u.s.st.StripeCustomer(ctx, a.user.ID)
	if err != nil {
		u.fail(w, r, err)
		return
	}
	type device struct {
		Name      string    `json:"name"`
		Platform  string    `json:"platform"`
		PublicKey string    `json:"public_key"`
		CreatedAt time.Time `json:"created_at"`
	}
	type session struct {
		Kind       string    `json:"kind"`
		ClientName string    `json:"client_name"`
		CreatedAt  time.Time `json:"created_at"`
		LastUsedAt time.Time `json:"last_used_at"`
		ExpiresAt  time.Time `json:"expires_at"`
	}
	type payment struct {
		Invoice     string    `json:"stripe_invoice"`
		Plan        string    `json:"plan"`
		AmountMinor int64     `json:"amount_minor"`
		Currency    string    `json:"currency"`
		PaidAt      time.Time `json:"paid_at"`
	}
	type code struct {
		LastCharacters string    `json:"last_characters"`
		Plan           string    `json:"plan"`
		Days           int       `json:"days"`
		RedeemedAt     time.Time `json:"redeemed_at"`
	}
	out := map[string]any{
		"exported_at": time.Now().UTC(),
		"account": map[string]any{"email": a.user.Email, "email_verified_at": a.user.EmailVerifiedAt,
			"created_at": a.user.CreatedAt, "role": a.user.Role},
		"subscription":    nil,
		"stripe_customer": customer,
		"devices":         []device{},
		"sessions":        []session{},
		"payments":        []payment{},
		"codes":           []code{},
		"note": "NOVER does not log the websites you visit or the traffic of your devices. " +
			"Card details are held by Stripe, never by NOVER.",
	}
	if sub != nil {
		out["subscription"] = map[string]any{"plan": sub.Plan.Name, "status": sub.Status, "source": sub.Source,
			"current_period_end": sub.CurrentPeriodEnd, "renews_at": sub.RenewsAt, "cancel_at_period_end": sub.CancelAtPeriodEnd}
	}
	var dl []device
	for _, d := range devs {
		dl = append(dl, device{d.Name, d.Platform, d.PublicKey, d.CreatedAt})
	}
	var sl []session
	for _, x := range sessions {
		sl = append(sl, session{x.Kind, x.ClientName, x.CreatedAt, x.LastUsedAt, x.ExpiresAt})
	}
	var pl []payment
	for _, p := range payments {
		pl = append(pl, payment{p.StripeInvoiceID, p.PlanName, p.AmountMinor, p.Currency, p.PaidAt})
	}
	var cl []code
	for _, c := range codes {
		cl = append(cl, code{c.Hint, c.PlanName, c.Days, c.RedeemedAt})
	}
	if dl != nil {
		out["devices"] = dl
	}
	if sl != nil {
		out["sessions"] = sl
	}
	if pl != nil {
		out["payments"] = pl
	}
	if cl != nil {
		out["codes"] = cl
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Content-Disposition", `attachment; filename="nover-data.json"`)
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	_ = enc.Encode(out)
}

func (u *webUI) deleteAccount(w http.ResponseWriter, r *http.Request, a *wctx) {
	ctx := r.Context()
	if a.user.Role == "admin" {
		u.settingsWith(w, r, a, http.StatusForbidden, "Administratorkonti slettes af en anden administrator.")
		return
	}
	if r.PostFormValue("confirm") != "ja" {
		u.settingsWith(w, r, a, http.StatusBadRequest, "Sæt flueben for at bekræfte, at kontoen skal slettes.")
		return
	}
	if !u.checkPassword(w, r, a, r.PostFormValue("password")) {
		return
	}
	if err := billing.CancelForUser(ctx, u.s.st, u.s.cfg.Stripe, a.user.ID); err != nil {
		u.s.log.Error("cancel Stripe subscription before deleting an account", "err", err)
		u.settingsWith(w, r, a, http.StatusServiceUnavailable,
			"Vi kunne ikke stoppe dit betalte abonnement lige nu, så kontoen er ikke slettet. Prøv igen om lidt.")
		return
	}
	if err := u.s.st.DeleteUser(ctx, a.user.ID); err != nil {
		u.fail(w, r, err)
		return
	}
	u.setCookie(w, "", -1)
	webRedirect(w, r, "/konto/log-ind", "konto-slettet")
}

// ------------------------------------------------------------- terms

func (u *webUI) terms(w http.ResponseWriter, r *http.Request) {
	plans, err := u.s.st.PlansForSale(r.Context())
	if err != nil {
		u.fail(w, r, err)
		return
	}
	var a *wctx
	u.render(w, r, http.StatusOK, "terms", a, "", map[string]any{"Plans": plans})
}
