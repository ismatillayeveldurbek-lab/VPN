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
