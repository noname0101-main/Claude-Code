package store_test

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

func TestPlans(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	sale, err := st.PlansForSale(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(sale) != 2 || sale[0].ID != "maaned" || *sale[0].PriceMinor != 4900 || sale[0].Interval != "month" ||
		sale[1].ID != "aar" || *sale[1].PriceMinor != 44900 || sale[1].Interval != "year" || sale[0].MaxDevices != 5 {
		t.Fatalf("seeded plans: %+v", sale)
	}
	all, _ := st.ListPlans(ctx)
	if len(all) != 3 || all[2].ID != "standard" || all[2].PriceMinor != nil || all[2].ForSale {
		t.Fatalf("all plans: %+v", all)
	}
	// A plan for sale needs a price and an interval.
	if err := st.SavePlan(ctx, store.Plan{ID: "bad", Name: "Bad", MaxDevices: 1, ForSale: true}); err == nil {
		t.Fatal("unpriced plan for sale accepted")
	}
	price := 9900
	if err := st.SavePlan(ctx, store.Plan{ID: "familie", Name: "Familie", MaxDevices: 10, PriceMinor: &price, Interval: "month", ForSale: true, Sort: 3}); err != nil {
		t.Fatal(err)
	}
	p, err := st.PlanByID(ctx, "familie")
	if err != nil || p.MaxDevices != 10 || p.Currency != "dkk" || *p.PriceMinor != 9900 {
		t.Fatalf("saved plan: %+v %v", p, err)
	}
	u, _ := st.CreateUser(ctx, "p@example.com", "x", "user")
	_ = st.SetSubscription(ctx, u.ID, "familie", "active", nil, "manual", "")
	if err := st.DeletePlan(ctx, "familie"); !errors.Is(err, store.ErrInUse) {
		t.Fatalf("delete plan in use: %v", err)
	}
	_ = st.SetSubscription(ctx, u.ID, "standard", "active", nil, "manual", "")
	if err := st.DeletePlan(ctx, "familie"); err != nil {
		t.Fatal(err)
	}
	if err := st.DeletePlan(ctx, "familie"); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("delete missing plan: %v", err)
	}
}

func TestStripeSubscription(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	u, _ := st.CreateUser(ctx, "s@example.com", "x", "user")
	if err := st.SetStripeCustomer(ctx, u.ID, "cus_1"); err != nil {
		t.Fatal(err)
	}
	if id, err := st.UserByStripeCustomer(ctx, "cus_1"); err != nil || id != u.ID {
		t.Fatalf("customer lookup: %q %v", id, err)
	}
	if c, _ := st.StripeCustomer(ctx, u.ID); c != "cus_1" {
		t.Fatalf("customer of user: %q", c)
	}
	renew := time.Now().Add(30 * 24 * time.Hour).UTC().Truncate(time.Second)
	active := store.StripeState{SubscriptionID: "sub_1", PlanID: "maaned", Status: "active", Active: true,
		AccessEnd: renew.Add(72 * time.Hour), RenewsAt: renew}
	if ok, err := st.ApplyStripeSubscription(ctx, u.ID, active); err != nil || !ok {
		t.Fatalf("apply: %v %v", ok, err)
	}
	sub, _ := st.SubscriptionFor(ctx, u.ID)
	if !sub.Active() || !sub.AutoRenews() || sub.Source != "stripe" || sub.StripeSubscriptionID != "sub_1" ||
		!sub.RenewsAt.Equal(renew) || sub.Plan.ID != "maaned" {
		t.Fatalf("after apply: %+v", sub)
	}
	// A second, different active subscription does not replace a running one.
	other := active
	other.SubscriptionID = "sub_2"
	if ok, _ := st.ApplyStripeSubscription(ctx, u.ID, other); ok {
		t.Fatal("second subscription replaced the running one")
	}
	// An old subscription ending does not end the current one.
	old := store.StripeState{SubscriptionID: "sub_0", PlanID: "maaned", Status: "canceled"}
	if ok, _ := st.ApplyStripeSubscription(ctx, u.ID, old); ok {
		t.Fatal("old subscription ended the current one")
	}
	// Cancel at period end: still active, no longer renewing.
	active.CancelAtPeriodEnd = true
	_, _ = st.ApplyStripeSubscription(ctx, u.ID, active)
	sub, _ = st.SubscriptionFor(ctx, u.ID)
	if !sub.Active() || sub.AutoRenews() {
		t.Fatalf("cancel at period end: %+v", sub)
	}
	// Codes cannot be added while it runs.
	codeHash := h("code-1")
	if _, err := st.CreateCodeBatch(ctx, "maaned", 30, "", nil, "", []store.NewCode{{Hash: codeHash, Hint: "AAAA"}}); err != nil {
		t.Fatal(err)
	}
	if _, err := st.RedeemCode(ctx, u.ID, codeHash); !errors.Is(err, store.ErrCodeAutoRenew) {
		t.Fatalf("code on Stripe subscription: %v", err)
	}
	// The subscription ends.
	ended := store.StripeState{SubscriptionID: "sub_1", PlanID: "maaned", Status: "canceled"}
	if ok, _ := st.ApplyStripeSubscription(ctx, u.ID, ended); !ok {
		t.Fatal("end not applied")
	}
	sub, _ = st.SubscriptionFor(ctx, u.ID)
	if sub.Active() || sub.Status != "canceled" {
		t.Fatalf("after end: %+v", sub)
	}
	// Now a code works, from now.
	r, err := st.RedeemCode(ctx, u.ID, codeHash)
	if err != nil || r.Days != 30 {
		t.Fatalf("redeem: %+v %v", r, err)
	}
	sub, _ = st.SubscriptionFor(ctx, u.ID)
	if !sub.Active() || sub.Source != "code" || sub.StripeSubscriptionID != "" {
		t.Fatalf("after code: %+v", sub)
	}
	// A late event of the old Stripe subscription does not touch it.
	if ok, _ := st.ApplyStripeSubscription(ctx, u.ID, ended); ok {
		t.Fatal("old Stripe event changed a code subscription")
	}

	// Events and payments are recorded once.
	if seen, _ := st.StripeEventSeen(ctx, "evt_1"); seen {
		t.Fatal("unknown event seen")
	}
	_ = st.MarkStripeEvent(ctx, "evt_1", "invoice.paid")
	_ = st.MarkStripeEvent(ctx, "evt_1", "invoice.paid")
	if seen, _ := st.StripeEventSeen(ctx, "evt_1"); !seen {
		t.Fatal("event not recorded")
	}
	pay := store.Payment{UserID: u.ID, StripeInvoiceID: "in_1", PlanID: "maaned", AmountMinor: 4900, Currency: "dkk", PaidAt: time.Now()}
	if ok, err := st.AddPayment(ctx, pay); err != nil || !ok {
		t.Fatalf("payment: %v %v", ok, err)
	}
	if ok, _ := st.AddPayment(ctx, pay); ok {
		t.Fatal("payment recorded twice")
	}
	sales, err := st.SalesOverview(ctx, "dkk")
	if err != nil || sales.ThisMonth != 4900 || sales.AllTime != 4900 || sales.Payments != 1 || sales.CodeActive != 1 {
		t.Fatalf("sales: %+v %v", sales, err)
	}
	list, _ := st.PaymentsForUser(ctx, u.ID)
	if len(list) != 1 || list[0].PlanName != "NOVER 1 måned" || list[0].Email != "s@example.com" {
		t.Fatalf("payments: %+v", list)
	}
	// Deleting the account keeps the payment without a user.
	if err := st.DeleteUser(ctx, u.ID); err != nil {
		t.Fatal(err)
	}
	all, _ := st.ListPayments(ctx, 10, 0)
	if len(all) != 1 || all[0].UserID != "" {
		t.Fatalf("payments after delete: %+v", all)
	}
}

func TestCodes(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	admin, _ := st.CreateUser(ctx, "admin@example.com", "x", "admin")
	u, _ := st.CreateUser(ctx, "c@example.com", "x", "user")
	codes := []store.NewCode{{Hash: h("A"), Hint: "AAAA"}, {Hash: h("B"), Hint: "BBBB"}, {Hash: h("C"), Hint: "CCCC"}}
	id, err := st.CreateCodeBatch(ctx, "aar", 365, "Gaver", nil, admin.ID, codes)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.RedeemCode(ctx, u.ID, h("nope")); !errors.Is(err, store.ErrCodeInvalid) {
		t.Fatalf("unknown code: %v", err)
	}
	r1, err := st.RedeemCode(ctx, u.ID, h("A"))
	if err != nil || r1.PlanName != "NOVER 12 måneder" {
		t.Fatalf("redeem A: %+v %v", r1, err)
	}
	if _, err := st.RedeemCode(ctx, u.ID, h("A")); !errors.Is(err, store.ErrCodeInvalid) {
		t.Fatal("code redeemed twice")
	}
	// A second code extends from the end, not from now.
	r2, err := st.RedeemCode(ctx, u.ID, h("B"))
	if err != nil || !r2.End.Equal(r1.End.Add(365*24*time.Hour)) {
		t.Fatalf("extend: %v -> %v (%v)", r1.End, r2.End, err)
	}
	if n, err := st.DisableCodes(ctx, id, ""); err != nil || n != 1 {
		t.Fatalf("disable: %d %v", n, err)
	}
	if _, err := st.RedeemCode(ctx, u.ID, h("C")); !errors.Is(err, store.ErrCodeInvalid) {
		t.Fatal("disabled code redeemed")
	}
	b, err := st.CodeBatchByID(ctx, id)
	if err != nil || b.Total != 3 || b.Redeemed != 2 || b.Disabled != 1 || b.Open() != 0 || b.CreatedBy != "admin@example.com" {
		t.Fatalf("batch: %+v %v", b, err)
	}
	rows, _ := st.BatchCodes(ctx, id)
	if len(rows) != 3 || rows[0].RedeemedBy != "c@example.com" || rows[2].DisabledAt == nil {
		t.Fatalf("codes: %+v", rows)
	}
	mine, _ := st.CodesRedeemedBy(ctx, u.ID)
	if len(mine) != 2 || mine[0].Days != 365 {
		t.Fatalf("redeemed by: %+v", mine)
	}
	// Expired batches cannot be redeemed; unlimited subscriptions take no codes.
	past := time.Now().Add(-time.Hour)
	id2, _ := st.CreateCodeBatch(ctx, "maaned", 30, "", &past, "", []store.NewCode{{Hash: h("D"), Hint: "DDDD"}})
	if _, err := st.RedeemCode(ctx, u.ID, h("D")); !errors.Is(err, store.ErrCodeInvalid) {
		t.Fatal("expired batch redeemed")
	}
	_, _ = st.CreateCodeBatch(ctx, "maaned", 30, "", nil, "", []store.NewCode{{Hash: h("E"), Hint: "EEEE"}})
	_ = st.SetSubscription(ctx, u.ID, "standard", "active", nil, "manual", "")
	if _, err := st.RedeemCode(ctx, u.ID, h("E")); !errors.Is(err, store.ErrCodeUnlimited) {
		t.Fatalf("code on unlimited: %v", err)
	}
	list, _ := st.ListCodeBatches(ctx, 10)
	if len(list) != 3 || list[1].ID != id2 && list[0].ID != id2 {
		t.Fatalf("batches: %+v", list)
	}
}

func TestTOTPState(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	u, _ := st.CreateUser(ctx, "t@example.com", "x", "admin")
	if ok, _ := st.UseTOTPStep(ctx, u.ID, 5); ok {
		t.Fatal("step accepted without a secret")
	}
	if err := st.SetTOTP(ctx, u.ID, []byte("0123456789abcdefghij")); err != nil {
		t.Fatal(err)
	}
	got, _ := st.UserByID(ctx, u.ID)
	if !got.TOTP {
		t.Fatal("TOTP not shown on the user")
	}
	sec, last, err := st.TOTP(ctx, u.ID)
	if err != nil || string(sec) != "0123456789abcdefghij" || last != -1 {
		t.Fatalf("state: %q %d %v", sec, last, err)
	}
	if ok, _ := st.UseTOTPStep(ctx, u.ID, 100); !ok {
		t.Fatal("first step refused")
	}
	if ok, _ := st.UseTOTPStep(ctx, u.ID, 100); ok {
		t.Fatal("step reused")
	}
	if ok, _ := st.UseTOTPStep(ctx, u.ID, 99); ok {
		t.Fatal("older step accepted")
	}
	if ok, _ := st.UseTOTPStep(ctx, u.ID, 101); !ok {
		t.Fatal("next step refused")
	}
	_ = st.SetTOTP(ctx, u.ID, nil)
	got, _ = st.UserByID(ctx, u.ID)
	if got.TOTP {
		t.Fatal("TOTP still on after removal")
	}
	// Web sessions are a session kind of their own.
	if _, err := st.CreateSession(ctx, u.ID, "web", "Kundepanel", h("w"), time.Now().Add(time.Hour)); err != nil {
		t.Fatal(err)
	}
	if _, _, err := st.SessionByToken(ctx, h("w"), "app", time.Hour); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("web session usable as app session")
	}
}
