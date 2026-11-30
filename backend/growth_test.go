package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

type tclient struct {
	t   *testing.T
	url string
}

func (c tclient) do(method, path, token string, body any, admin bool) (int, map[string]any) {
	c.t.Helper()
	var r io.Reader
	ctype := "application/json"
	switch b := body.(type) {
	case nil:
	case []byte:
		r, ctype = bytes.NewReader(b), "image/png"
	default:
		j, _ := json.Marshal(b)
		r = bytes.NewReader(j)
	}
	req, _ := http.NewRequest(method, c.url+path, r)
	req.Header.Set("Content-Type", ctype)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	if admin {
		req.SetBasicAuth("admin", "admin-secret-123")
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		c.t.Fatal(err)
	}
	defer resp.Body.Close()
	out := map[string]any{}
	json.NewDecoder(resp.Body).Decode(&out)
	return resp.StatusCode, out
}

func signIn(t *testing.T, app *App, email string, days int) (User, string) {
	u, _, err := app.store.UpsertUser(email, days, time.Now())
	if err != nil {
		t.Fatal(err)
	}
	tok, _, _ := app.store.NewSession(u.ID, "test", time.Now())
	return u, tok
}

func TestPromoAndReferral(t *testing.T) {
	app, mail, srv := newTestApp(t)
	c := tclient{t, srv.URL}

	// Admin creates a promo: -20% and +5 days, at most 1 use.
	if code, _ := c.do("POST", "/admin/api/promos", "", map[string]any{"code": "tulpor20", "percent": 20, "bonusDays": 5, "maxUses": 1}, true); code != 200 {
		t.Fatalf("create promo: %d", code)
	}
	if code, _ := c.do("POST", "/admin/api/promos", "", map[string]any{"code": "TULPOR20", "percent": 10}, true); code != 409 {
		t.Fatalf("duplicate promo: %d", code)
	}
	if code, _ := c.do("POST", "/admin/api/promos", "", map[string]any{"code": "ZERO"}, true); code != 400 {
		t.Fatalf("promo without benefit accepted: %d", code)
	}

	inviter, invTok := signIn(t, app, "inviter@example.com", 10)
	friend, frTok := signIn(t, app, "friend@example.com", 0)

	// Referral: the friend enters the inviter's code.
	_, ref := c.do("GET", "/api/referral", invTok, nil, false)
	code := ref["code"].(string)
	if len(code) != 6 || ref["bonusDays"].(float64) != 7 {
		t.Fatalf("referral info: %v", ref)
	}
	if st, out := c.do("POST", "/api/referral", invTok, map[string]string{"code": code}, false); st != 400 || out["error"] != "own_code" {
		t.Fatalf("own code: %d %v", st, out)
	}
	if st, _ := c.do("POST", "/api/referral", frTok, map[string]string{"code": "NOPE99"}, false); st != 400 {
		t.Fatal("unknown code accepted")
	}
	if st, out := c.do("POST", "/api/referral", frTok, map[string]string{"code": strings.ToLower(code)}, false); st != 200 || out["entered"] != true {
		t.Fatalf("enter code: %d %v", st, out)
	}
	if st, _ := c.do("POST", "/api/referral", frTok, map[string]string{"code": code}, false); st != 400 {
		t.Fatal("code entered twice")
	}

	// Promo check shows the discounted price.
	if st, out := c.do("POST", "/api/promo/check", frTok, map[string]string{"code": "Tulpor20", "plan": "d30"}, false); st != 200 || out["price"].(float64) != 20000 {
		t.Fatalf("promo check: %d %v", st, out)
	}
	if st, out := c.do("POST", "/api/promo/check", frTok, map[string]string{"code": "XXX"}, false); st != 400 || out["error"] != "invalid_promo" {
		t.Fatalf("bad promo: %d %v", st, out)
	}

	// The friend pays with the promo: amount 20 000, +30 +5 days, plus the referral +7.
	st, out := c.do("POST", "/api/payments?plan=d30&promo=tulpor20", frTok, pngBytes(t), false)
	if st != 200 {
		t.Fatalf("pay: %d %v", st, out)
	}
	pay := out["payment"].(map[string]any)
	if pay["amount"].(float64) != 20000 || pay["promo"] != "TULPOR20" || pay["bonusDays"].(float64) != 5 {
		t.Fatalf("payment: %v", pay)
	}
	// Same promo again for this user is refused while the first is pending.
	if st, out := c.do("POST", "/api/promo/check", frTok, map[string]string{"code": "TULPOR20"}, false); st != 400 || out["error"] != "promo_already_used" {
		t.Fatalf("promo reuse: %d %v", st, out)
	}
	invBefore, _ := app.store.UserByID(inviter.ID)
	start := time.Now()
	c.do("POST", fmt.Sprintf("/admin/api/payments/%d/approve", int64(pay["id"].(float64))), "", map[string]string{}, true)

	fr, _ := app.store.UserByID(friend.ID)
	if d := fr.ExpiresAt.Sub(start); d < (30+5+7)*24*time.Hour-time.Minute || d > (30+5+7)*24*time.Hour+time.Minute {
		t.Fatalf("friend access: %v", d)
	}
	inv, _ := app.store.UserByID(inviter.ID)
	if d := inv.ExpiresAt.Sub(invBefore.ExpiresAt); d != 7*24*time.Hour {
		t.Fatalf("inviter bonus: %v", d)
	}
	time.Sleep(50 * time.Millisecond)
	found := false
	for _, m := range mail.sent {
		found = found || strings.HasPrefix(m, "inviter@example.com|")
	}
	if !found {
		t.Fatal("inviter not emailed about the bonus")
	}
	_, ref = c.do("GET", "/api/referral", invTok, nil, false)
	if ref["invited"].(float64) != 1 || ref["rewarded"].(float64) != 1 {
		t.Fatalf("referral counts: %v", ref)
	}

	// The promo is used up (max 1) for everyone else.
	_, otherTok := signIn(t, app, "other@example.com", 0)
	if st, out := c.do("POST", "/api/promo/check", otherTok, map[string]string{"code": "TULPOR20"}, false); st != 400 || out["error"] != "promo_used_up" {
		t.Fatalf("used-up promo: %d %v", st, out)
	}
	// Deactivated promos stop working.
	c.do("POST", "/admin/api/promos", "", map[string]any{"code": "OFF", "bonusDays": 3}, true)
	c.do("POST", "/admin/api/promos/off/active", "", map[string]bool{"active": false}, true)
	if st, _ := c.do("POST", "/api/promo/check", otherTok, map[string]string{"code": "OFF"}, false); st != 400 {
		t.Fatal("inactive promo accepted")
	}
	_, list := c.do("GET", "/admin/api/promos", "", nil, true)
	if len(list["promos"].([]any)) != 2 {
		t.Fatalf("promo list: %v", list)
	}

	// Statistics.
	_, s := c.do("GET", "/admin/api/stats", "", nil, true)
	if s["users"].(float64) != 3 || s["revenueAll"].(float64) != 20000 || s["revenueToday"].(float64) != 20000 ||
		s["referrals"].(float64) != 1 || s["promoPayments"].(float64) != 1 || len(s["daily"].([]any)) != 14 {
		t.Fatalf("stats: %v", s)
	}
}

func TestReminders(t *testing.T) {
	app, mail, _ := newTestApp(t)
	now := time.Now()
	app.now = func() time.Time { return now }
	soon, _, _ := app.store.UpsertUser("soon@example.com", 0, now.Add(-10*24*time.Hour))
	app.store.SetExpiry(soon.ID, now.Add(50*time.Hour))
	never, _, _ := app.store.UpsertUser("never@example.com", 0, now) // no access ever: no "ended" mail
	_ = never

	count := func(to string) int {
		n := 0
		for _, m := range mail.sent {
			if strings.HasPrefix(m, to+"|") {
				n++
			}
		}
		return n
	}
	app.sendReminders()
	app.sendReminders() // not sent twice
	if count("soon@example.com") != 1 || count("never@example.com") != 0 {
		t.Fatalf("3-day reminder: %v", mail.sent)
	}
	now = now.Add(30 * time.Hour) // 20h left
	app.sendReminders()
	now = now.Add(21 * time.Hour) // ended
	app.sendReminders()
	app.sendReminders()
	if count("soon@example.com") != 3 || !strings.Contains(mail.last(), "tugadi") {
		t.Fatalf("reminders: %v", mail.sent)
	}
	// Renewal starts a new cycle.
	app.store.SetExpiry(soon.ID, now.Add(60*time.Hour))
	app.sendReminders()
	if count("soon@example.com") != 4 {
		t.Fatalf("after renewal: %v", mail.sent)
	}
}

func TestDevicesAndSettings(t *testing.T) {
	app, _, srv := newTestApp(t)
	c := tclient{t, srv.URL}
	u, tok := signIn(t, app, "dev@example.com", 30)
	app.store.NewSession(u.ID, "Old phone", time.Now().Add(-time.Hour))
	_, out := c.do("GET", "/api/devices", tok, nil, false)
	devs := out["devices"].([]any)
	if len(devs) != 2 || out["limit"].(float64) != 3 {
		t.Fatalf("devices: %v", out)
	}
	var other float64
	for _, d := range devs {
		if d.(map[string]any)["current"] != true {
			other = d.(map[string]any)["id"].(float64)
		}
	}
	if st, _ := c.do("DELETE", fmt.Sprintf("/api/devices/%d", int64(other)), tok, nil, false); st != 200 {
		t.Fatal("remove device")
	}
	_, out = c.do("GET", "/api/devices", tok, nil, false)
	if len(out["devices"].([]any)) != 1 {
		t.Fatalf("after remove: %v", out)
	}
	// Someone else's device cannot be removed.
	_, tok2 := signIn(t, app, "x@example.com", 30)
	_, mine := c.do("GET", "/api/devices", tok, nil, false)
	myID := int64(mine["devices"].([]any)[0].(map[string]any)["id"].(float64))
	if st, _ := c.do("DELETE", fmt.Sprintf("/api/devices/%d", myID), tok2, nil, false); st != 404 {
		t.Fatalf("removed another user's device: %d", st)
	}

	// New settings: currency, support, device limit, referral days.
	_, s := c.do("GET", "/admin/api/settings", "", nil, true)
	s["currency"] = "rubl"
	s["support"] = "https://t.me/tulpor_help"
	s["deviceLimit"] = 2
	s["referralDays"] = 10
	if st, out := c.do("PUT", "/admin/api/settings", "", s, true); st != 200 || out["support"] != "tulpor_help" || out["currency"] != "rubl" {
		t.Fatalf("save settings: %d %v", st, out)
	}
	_, plans := c.do("GET", "/api/plans", "", nil, false)
	if plans["currency"] != "rubl" || plans["support"] != "tulpor_help" || plans["deviceLimit"].(float64) != 2 || plans["referralDays"].(float64) != 10 {
		t.Fatalf("plans: %v", plans)
	}
	s["support"] = "bad name!"
	if st, _ := c.do("PUT", "/admin/api/settings", "", s, true); st != 400 {
		t.Fatal("invalid support accepted")
	}
	// Old apps do not send the new fields: they stay as they were.
	delete(s, "support")
	delete(s, "deviceLimit")
	delete(s, "referralDays")
	if st, out := c.do("PUT", "/admin/api/settings", "", s, true); st != 200 || out["support"] != "tulpor_help" || out["deviceLimit"].(float64) != 2 {
		t.Fatalf("old client save: %d %v", st, out)
	}
}

func TestLandingPage(t *testing.T) {
	app, _, srv := newTestApp(t)
	app.settings().apply(map[string]string{"support": "tulpor_help", "currency": "rubl", "plans": "30:199,365:1490"})
	resp, err := http.Get(srv.URL + "/")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	page := string(body)
	for _, want := range []string{"Tulpor", "t.me/tulpor_help", "199", "124", "rubl"} {
		if !strings.Contains(page, want) {
			t.Errorf("landing page lacks %q", want)
		}
	}
	if strings.Contains(page, "/tulpor.apk") {
		t.Error("download button shown without a release")
	}
	if r, _ := http.Get(srv.URL + "/logo.png"); r.StatusCode != 200 || r.Header.Get("Content-Type") != "image/png" {
		t.Error("logo")
	}
	if r, _ := http.Get(srv.URL + "/nothing"); r.StatusCode != 404 {
		t.Errorf("unknown path: %d", r.StatusCode)
	}
}

func TestOldSessionsGetDeviceKeys(t *testing.T) {
	path := filepath.Join(t.TempDir(), "t.db")
	s, err := openStore(path)
	if err != nil {
		t.Fatal(err)
	}
	u, _, _ := s.UpsertUser("old@example.com", 30, time.Now())
	// Two sessions as an older version stored them (no device key).
	s.db.Exec(`INSERT INTO sessions (token_hash, user_id, created_at) VALUES ('a', ?, 1), ('b', ?, 2)`, u.ID, u.ID)
	s.Close()
	s, err = openStore(path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	sessions, _ := s.Sessions(u.ID)
	if len(sessions) != 2 || sessions[0].UUID != u.UUID || sessions[1].UUID == "" || sessions[1].UUID == u.UUID {
		t.Fatalf("migration: %+v (user uuid %s)", sessions, u.UUID)
	}
}
