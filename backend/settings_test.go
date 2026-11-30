package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"testing"
	"time"
)

func TestAdminSettings(t *testing.T) {
	app, _, srv := newTestApp(t)
	put := func(v any) (int, map[string]any) {
		b, _ := json.Marshal(v)
		req, _ := http.NewRequest("PUT", srv.URL+"/admin/api/settings", bytes.NewReader(b))
		req.SetBasicAuth("admin", "admin-secret-123")
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out := map[string]any{}
		json.NewDecoder(resp.Body).Decode(&out)
		return resp.StatusCode, out
	}
	good := map[string]any{
		"card": "9860  0100 2222 3333", "holder": "ALI V.",
		"plans":     []map[string]int{{"days": 30, "price": 30000}, {"days": 90, "price": 80000}, {"days": 365, "price": 250000}},
		"trialDays": 7, "adminEmail": "Boss@Example.com",
	}

	// Requires the admin password.
	b, _ := json.Marshal(good)
	req, _ := http.NewRequest("PUT", srv.URL+"/admin/api/settings", bytes.NewReader(b))
	if resp, _ := http.DefaultClient.Do(req); resp.StatusCode != 401 {
		t.Fatalf("settings writable without password: %d", resp.StatusCode)
	}

	// Invalid values are refused and change nothing.
	bad := []map[string]any{
		{"card": "1234", "plans": good["plans"]},
		{"card": "8600 1234 5678 9012 <b>", "plans": good["plans"]},
		{"card": "", "plans": []map[string]int{}},
		{"card": "", "plans": []map[string]int{{"days": 30, "price": 1}, {"days": 30, "price": 2}}},
		{"card": "", "plans": good["plans"], "trialDays": -1},
		{"card": "", "plans": good["plans"], "adminEmail": "nope"},
		{"card": "", "holder": "A\nB", "plans": good["plans"]},
	}
	for i, v := range bad {
		if code, _ := put(v); code != 400 {
			t.Errorf("bad settings %d accepted: %d", i, code)
		}
	}
	if app.settings().payment().Card != "8600 1234 5678 9012" {
		t.Fatal("rejected update changed settings")
	}

	// A valid update applies immediately (card spacing normalised).
	code, out := put(good)
	if code != 200 || out["card"] != "9860 0100 2222 3333" || out["adminEmail"] != "boss@example.com" {
		t.Fatalf("update: %d %v", code, out)
	}
	resp, _ := http.Get(srv.URL + "/api/plans")
	plans := map[string]any{}
	json.NewDecoder(resp.Body).Decode(&plans)
	resp.Body.Close()
	if plans["card"] != "9860 0100 2222 3333" || len(plans["plans"].([]any)) != 3 {
		t.Fatalf("app does not see new settings: %v", plans)
	}
	if app.settings().trial() != 7 {
		t.Fatal("trial days not applied")
	}
	u, _, _ := app.store.UpsertUser("new@example.com", app.settings().trial(), time.Now())
	if d := time.Until(u.ExpiresAt); d < 6*24*time.Hour || d > 8*24*time.Hour {
		t.Fatalf("new user trial: %v", d)
	}

	// Survives a restart: a fresh App on the same database loads the saved values.
	restarted := &App{cfg: app.cfg, store: app.store}
	if err := restarted.loadSettings(); err != nil {
		t.Fatal(err)
	}
	p := restarted.settings().payment()
	if p.Card != "9860 0100 2222 3333" || p.Holder != "ALI V." || len(p.Plans) != 3 || restarted.settings().trial() != 7 {
		t.Fatalf("settings lost after restart: %+v", p)
	}
}

func TestAdminFromApp(t *testing.T) {
	app, _, srv := newTestApp(t) // admin email: boss@example.com
	get := func(path, token string) int {
		req, _ := http.NewRequest("GET", srv.URL+path, nil)
		req.Header.Set("Authorization", "Bearer "+token)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		return resp.StatusCode
	}
	me := func(token string) map[string]any {
		req, _ := http.NewRequest("GET", srv.URL+"/api/me", nil)
		req.Header.Set("Authorization", "Bearer "+token)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out := map[string]any{}
		json.NewDecoder(resp.Body).Decode(&out)
		return out
	}
	boss, _, _ := app.store.UpsertUser("Boss@Example.com", 30, time.Now())
	bossTok, _, _ := app.store.NewSession(boss.ID, "test", time.Now())
	user, _, _ := app.store.UpsertUser("user@example.com", 30, time.Now())
	userTok, _, _ := app.store.NewSession(user.ID, "test", time.Now())

	if me(bossTok)["admin"] != true || me(userTok)["admin"] != false {
		t.Fatal("admin flag wrong in /api/me")
	}
	for _, p := range []string{"/admin/api/users", "/admin/api/payments", "/admin/api/settings"} {
		if c := get(p, bossTok); c != 200 {
			t.Errorf("admin session refused on %s: %d", p, c)
		}
		if c := get(p, userTok); c != 403 {
			t.Errorf("regular user reached %s: %d", p, c)
		}
		if c := get(p, "made-up-token"); c != 403 {
			t.Errorf("bogus token reached %s: %d", p, c)
		}
	}

	// Changing the admin email moves the rights immediately.
	app.settings().apply(map[string]string{"admin_email": "user@example.com"})
	if get("/admin/api/users", bossTok) != 403 || get("/admin/api/users", userTok) != 200 {
		t.Fatal("admin rights did not follow the admin email")
	}

	// A blocked admin loses access (sessions are also revoked on block).
	app.store.SetBlocked(user.ID, true)
	if get("/admin/api/users", userTok) == 200 {
		t.Fatal("blocked admin still has access")
	}
}
