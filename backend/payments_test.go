package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// noXray is an Xray stand-in for tests that only exercise the account side.
func newTestApp(t *testing.T) (*App, *captureMailer, *httptest.Server) {
	t.Helper()
	store, err := openStore(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { store.Close() })
	xr, err := dialXray("127.0.0.1:1", "vless-in", "") // unreachable: Apply errors are logged only on login
	if err != nil {
		t.Fatal(err)
	}
	plans, _ := parsePlans("30:25000,365:180000")
	mail := &captureMailer{codes: map[string]string{}}
	app := &App{
		cfg: Config{AdminPassword: "admin-secret-123", TrialDays: 0, CodeTTL: 10 * time.Minute, DataDir: t.TempDir(),
			AdminEmail: "boss@example.com", ReferralDays: 7, DeviceLimit: 3,
			Payment: PaymentConfig{Card: "8600 1234 5678 9012", Holder: "ELDURBEK I.", Currency: "so'm", Plans: plans}},
		store: store, xray: xr, mailer: mail, now: time.Now, limit: newIPLimiter(100, time.Hour),
		server: ServerInfo{Name: "DE", IP: "127.0.0.1", Port: "443", PublicKey: "k", SNI: "s", ShortID: "1", Mode: "xhttp", XPath: "/p"},
	}
	srv := httptest.NewServer(app.routes())
	t.Cleanup(srv.Close)
	return app, mail, srv
}

func pngBytes(t *testing.T) []byte {
	img := image.NewRGBA(image.Rect(0, 0, 40, 40))
	for i := 0; i < 40; i++ {
		img.Set(i, i, color.RGBA{255, 0, 0, 255})
	}
	var b bytes.Buffer
	if err := png.Encode(&b, img); err != nil {
		t.Fatal(err)
	}
	return b.Bytes()
}

func TestPlansParsing(t *testing.T) {
	p, err := parsePlans(" 30:25000 , 365:180000")
	if err != nil || len(p) != 2 || p[1].ID != "d365" || p[1].Price != 180000 {
		t.Fatalf("got %v %v", p, err)
	}
	for _, bad := range []string{"", "30", "x:1", "30:-5", "0:100"} {
		if _, err := parsePlans(bad); err == nil {
			t.Errorf("accepted %q", bad)
		}
	}
}

func TestPaymentFlow(t *testing.T) {
	app, mail, srv := newTestApp(t)
	do := func(method, path, token string, body io.Reader, ctype string, admin bool) (int, map[string]any) {
		req, _ := http.NewRequest(method, srv.URL+path, body)
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		if ctype != "" {
			req.Header.Set("Content-Type", ctype)
		}
		if admin {
			req.SetBasicAuth("admin", "admin-secret-123")
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		out := map[string]any{}
		json.NewDecoder(resp.Body).Decode(&out)
		return resp.StatusCode, out
	}
	jsonBody := func(v any) io.Reader { b, _ := json.Marshal(v); return bytes.NewReader(b) }

	// Plans are public and include the card to pay to.
	code, plans := do("GET", "/api/plans", "", nil, "", false)
	if code != 200 || plans["card"] != "8600 1234 5678 9012" || len(plans["plans"].([]any)) != 2 {
		t.Fatalf("plans: %d %v", code, plans)
	}

	// Sign in (trial 0 days -> no access yet).
	u, _, _ := app.store.UpsertUser("pay@example.com", 0, time.Now())
	token, _, _ := app.store.NewSession(u.ID, "test", time.Now())

	// Uploading requires a session, a known plan and a real image.
	if code, _ := do("POST", "/api/payments?plan=d30", "", bytes.NewReader(pngBytes(t)), "image/png", false); code != 401 {
		t.Fatalf("anonymous upload: %d", code)
	}
	if code, _ := do("POST", "/api/payments?plan=d7", token, bytes.NewReader(pngBytes(t)), "image/png", false); code != 400 {
		t.Fatalf("unknown plan: %d", code)
	}
	html := []byte("<html><script>alert(1)</script>" + strings.Repeat(" ", 200) + "</html>")
	if code, _ := do("POST", "/api/payments?plan=d30", token, bytes.NewReader(html), "image/png", false); code != 415 {
		t.Fatalf("non-image accepted (content-type is not trusted): %d", code)
	}
	big := append(pngBytes(t), make([]byte, maxReceiptBytes)...)
	if code, _ := do("POST", "/api/payments?plan=d30", token, bytes.NewReader(big), "image/png", false); code != 413 {
		t.Fatalf("oversized receipt: %d", code)
	}

	code, out := do("POST", "/api/payments?plan=d30", token, bytes.NewReader(pngBytes(t)), "image/png", false)
	if code != 200 {
		t.Fatalf("upload: %d %v", code, out)
	}
	pay := out["payment"].(map[string]any)
	if pay["status"] != "pending" || pay["amount"].(float64) != 25000 || pay["days"].(float64) != 30 {
		t.Fatalf("payment: %v", pay)
	}
	id := int64(pay["id"].(float64))
	time.Sleep(50 * time.Millisecond)
	if !strings.HasPrefix(mail.last(), "boss@example.com|") {
		t.Fatalf("admin not notified: %q", mail.last())
	}

	// The user sees it as pending.
	_, mine := do("GET", "/api/payments", token, nil, "", false)
	if len(mine["payments"].([]any)) != 1 {
		t.Fatalf("my payments: %v", mine)
	}

	// Admin: list pending and view the receipt image.
	if code, _ := do("GET", "/admin/api/payments", "", nil, "", false); code != 401 {
		t.Fatal("payments visible without admin password")
	}
	_, list := do("GET", "/admin/api/payments?status=pending", "", nil, "", true)
	if list["pending"].(float64) != 1 {
		t.Fatalf("pending count: %v", list)
	}
	req, _ := http.NewRequest("GET", fmt.Sprintf("%s/admin/api/payments/%d/receipt", srv.URL, id), nil)
	req.SetBasicAuth("admin", "admin-secret-123")
	resp, _ := http.DefaultClient.Do(req)
	img, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || resp.Header.Get("Content-Type") != "image/png" || !bytes.Equal(img, pngBytes(t)) {
		t.Fatalf("receipt: %d %s", resp.StatusCode, resp.Header.Get("Content-Type"))
	}

	// Approve: +30 days. (Xray is unreachable in this test, so Apply fails with 500 —
	// approval itself is committed; the e2e test covers the live Xray path.)
	before := time.Now()
	do("POST", fmt.Sprintf("/admin/api/payments/%d/approve", id), "", jsonBody(map[string]string{}), "application/json", true)
	got, _ := app.store.UserByID(u.ID)
	if got.ExpiresAt.Before(before.Add(29 * 24 * time.Hour)) {
		t.Fatalf("access not extended: %v", got.ExpiresAt)
	}
	if code, _ := do("POST", fmt.Sprintf("/admin/api/payments/%d/approve", id), "", jsonBody(map[string]string{}), "application/json", true); code != 409 {
		t.Fatalf("double approval not refused: %d", code)
	}

	// Reject a second payment with a reason; the user is emailed the reason.
	_, out = do("POST", "/api/payments?plan=d365", token, bytes.NewReader(pngBytes(t)), "image/png", false)
	id2 := int64(out["payment"].(map[string]any)["id"].(float64))
	if code, _ := do("POST", fmt.Sprintf("/admin/api/payments/%d/reject", id2), "", jsonBody(map[string]string{"note": "Summa mos emas"}), "application/json", true); code != 200 {
		t.Fatalf("reject: %d", code)
	}
	time.Sleep(50 * time.Millisecond)
	if l := mail.last(); !strings.HasPrefix(l, "pay@example.com|") || !strings.Contains(l, "Summa mos emas") {
		t.Fatalf("rejection email: %q", l)
	}
	after, _ := app.store.UserByID(u.ID)
	if !after.ExpiresAt.Equal(got.ExpiresAt) {
		t.Fatal("rejected payment changed access")
	}

	// At most 3 pending receipts per user.
	for i := 0; i < maxPendingPerUser; i++ {
		do("POST", "/api/payments?plan=d30", token, bytes.NewReader(pngBytes(t)), "image/png", false)
	}
	if code, _ := do("POST", "/api/payments?plan=d30", token, bytes.NewReader(pngBytes(t)), "image/png", false); code != 429 {
		t.Fatalf("pending limit not enforced: %d", code)
	}
}
