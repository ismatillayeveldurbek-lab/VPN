package main

import (
	"bytes"
	"context"
	"crypto/ecdh"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	xcore "github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/main/distro/all"
)

type captureMailer struct {
	mu    sync.Mutex
	codes map[string]string
	sent  []string // "to|subject|body"
}

func (m *captureMailer) Send(to, subject, body string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.sent = append(m.sent, to+"|"+subject+"|"+body)
	return nil
}

func (m *captureMailer) last() string {
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.sent) == 0 {
		return ""
	}
	return m.sent[len(m.sent)-1]
}

func (m *captureMailer) SendCode(to, code string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.codes[to] = code
	return nil
}

func freePort(t *testing.T) int {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

func startXray(t *testing.T, cfg string) *xcore.Instance {
	t.Helper()
	c, err := serial.LoadJSONConfig(strings.NewReader(cfg))
	if err != nil {
		t.Fatalf("xray config: %v", err)
	}
	inst, err := xcore.New(c)
	if err != nil {
		t.Fatal(err)
	}
	if err := inst.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { inst.Close() })
	return inst
}

// fetchThrough opens url via a VLESS client built from link (same mapping as the app).
func fetchThrough(t *testing.T, link, target string) error {
	t.Helper()
	u, err := url.Parse(link)
	if err != nil {
		t.Fatal(err)
	}
	q := u.Query()
	port := u.Port()
	stream := fmt.Sprintf(`"network":"xhttp","xhttpSettings":{"path":%q,"mode":%q},`, q.Get("path"), q.Get("mode"))
	cfg := fmt.Sprintf(`{"log":{"loglevel":"none"},"outbounds":[{"protocol":"vless",
	  "settings":{"vnext":[{"address":%q,"port":%s,"users":[{"id":%q,"encryption":"none"}]}]},
	  "streamSettings":{%s"security":"reality","realitySettings":{"serverName":%q,"fingerprint":"chrome","publicKey":%q,"shortId":%q}}}]}`,
		u.Hostname(), port, u.User.Username(), stream, q.Get("sni"), q.Get("pbk"), q.Get("sid"))
	inst := startXray(t, cfg)
	client := &http.Client{Timeout: 6 * time.Second, Transport: &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			host, p, _ := net.SplitHostPort(addr)
			pn, _ := xnet.PortFromString(p)
			return xcore.Dial(ctx, inst, xnet.TCPDestination(xnet.ParseAddress(host), pn))
		},
	}}
	resp, err := client.Get(target)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if string(body) != "through-tunnel" {
		return fmt.Errorf("unexpected body %q", body)
	}
	return nil
}

func TestBackendEndToEnd(t *testing.T) {
	// Reality camouflage target and the "website" users want to reach.
	dest := httptest.NewUnstartedServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {}))
	dest.EnableHTTP2 = true
	dest.StartTLS()
	defer dest.Close()
	site := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { io.WriteString(w, "through-tunnel") }))
	defer site.Close()

	priv, _ := ecdh.X25519().GenerateKey(rand.Reader)
	enc := base64.RawURLEncoding
	vlessPort, apiPort := freePort(t), freePort(t)

	// Server config in the shape server/install.sh writes (MODE=xhttp, api enabled).
	startXray(t, fmt.Sprintf(`{"log":{"loglevel":"none"},
	  "api":{"tag":"api","listen":"127.0.0.1:%d","services":["HandlerService"]},
	  "inbounds":[{"tag":"vless-in","listen":"127.0.0.1","port":%d,"protocol":"vless",
	    "settings":{"clients":[],"decryption":"none"},
	    "streamSettings":{"network":"xhttp","xhttpSettings":{"path":"/p4th","mode":"auto"},"security":"reality",
	      "realitySettings":{"dest":%q,"serverNames":["example.com"],"privateKey":%q,"shortIds":["0fa6074343e0376b"]}}}],
	  "outbounds":[{"protocol":"freedom"}]}`, apiPort, vlessPort, dest.Listener.Addr().String(), enc.EncodeToString(priv.Bytes())))

	envFile := filepath.Join(t.TempDir(), "tulpor.env")
	os.WriteFile(envFile, []byte(fmt.Sprintf("MODE=\"xhttp\"\nXPATH=\"/p4th\"\nPORT=\"%d\"\nSNI=\"example.com\"\nNAME=\"DE-Test\"\nSERVER_IP=\"127.0.0.1\"\nPUBLIC_KEY=\"%s\"\nSHORT_ID=\"0fa6074343e0376b\"\n",
		vlessPort, enc.EncodeToString(priv.PublicKey().Bytes()))), 0o600)
	info, err := readServerInfo(envFile)
	if err != nil {
		t.Fatal(err)
	}

	store, err := openStore(filepath.Join(t.TempDir(), "t.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer store.Close()
	xr, err := dialXray(fmt.Sprintf("127.0.0.1:%d", apiPort), "vless-in", "")
	if err != nil {
		t.Fatal(err)
	}
	defer xr.Close()
	mail := &captureMailer{codes: map[string]string{}}
	app := &App{cfg: Config{AdminPassword: "admin-secret-123", TrialDays: 3, CodeTTL: 10 * time.Minute},
		store: store, xray: xr, mailer: mail, server: info, now: time.Now, limit: newIPLimiter(10, time.Hour)}
	srv := httptest.NewServer(app.routes())
	defer srv.Close()

	call := func(method, path, token string, body any, admin bool) (int, map[string]any) {
		var buf bytes.Buffer
		if body != nil {
			json.NewEncoder(&buf).Encode(body)
		}
		req, _ := http.NewRequest(method, srv.URL+path, &buf)
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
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

	// --- login with emailed code
	if code, _ := call("POST", "/api/auth/request", "", map[string]string{"email": "not-an-email"}, false); code != 400 {
		t.Fatalf("invalid email accepted: %d", code)
	}
	if code, _ := call("POST", "/api/auth/request", "", map[string]string{"email": "Ali@Example.com"}, false); code != 200 {
		t.Fatalf("request code: %d", code)
	}
	if code, _ := call("POST", "/api/auth/request", "", map[string]string{"email": "ali@example.com"}, false); code != 429 {
		t.Fatalf("resend within a minute should be refused, got %d", code)
	}
	if code, _ := call("POST", "/api/auth/verify", "", map[string]string{"email": "ali@example.com", "code": "000000x"}, false); code != 401 {
		t.Fatalf("wrong code accepted: %d", code)
	}
	code, out := call("POST", "/api/auth/verify", "", map[string]string{"email": "ali@example.com", "code": mail.codes["ali@example.com"]}, false)
	if code != 200 {
		t.Fatalf("verify: %d %v", code, out)
	}
	token := out["token"].(string)
	if code, _ := call("POST", "/api/auth/verify", "", map[string]string{"email": "ali@example.com", "code": mail.codes["ali@example.com"]}, false); code != 401 {
		t.Fatal("a login code must work only once")
	}

	// --- account: active trial with a personal link that really tunnels traffic
	code, me := call("GET", "/api/me", token, nil, false)
	if code != 200 || me["active"] != true {
		t.Fatalf("me: %d %v", code, me)
	}
	link := me["servers"].([]any)[0].(map[string]any)["link"].(string)
	if !strings.Contains(link, "type=xhttp") || !strings.HasSuffix(link, "#DE-Test") {
		t.Fatalf("unexpected link %s", link)
	}
	if err := fetchThrough(t, link, site.URL); err != nil {
		t.Fatalf("active user cannot use the tunnel: %v", err)
	}
	if code, _ := call("GET", "/api/me", "bogus", nil, false); code != 401 {
		t.Fatal("bogus token accepted")
	}

	// --- admin: listing requires the password
	if code, _ := call("GET", "/admin/api/users", "", nil, false); code != 401 {
		t.Fatal("admin API reachable without password")
	}
	_, list := call("GET", "/admin/api/users", "", nil, true)
	id := int64(list["users"].([]any)[0].(map[string]any)["user"].(map[string]any)["id"].(float64))

	// --- admin stops the subscription: the same link must stop working immediately
	if code, _ := call("POST", fmt.Sprintf("/admin/api/users/%d/expire", id), "", map[string]any{}, true); code != 200 {
		t.Fatal("expire failed")
	}
	if err := fetchThrough(t, link, site.URL); err == nil {
		t.Fatal("expired user can still use the tunnel")
	}
	if _, me := call("GET", "/api/me", token, nil, false); me["active"] != false || len(me["servers"].([]any)) != 0 {
		t.Fatalf("expired account still shows servers: %v", me)
	}

	// --- admin extends by 30 days: access comes back without restarting anything
	if code, _ := call("POST", fmt.Sprintf("/admin/api/users/%d/extend", id), "", map[string]int{"days": 30}, true); code != 200 {
		t.Fatal("extend failed")
	}
	if err := fetchThrough(t, link, site.URL); err != nil {
		t.Fatalf("extended user cannot use the tunnel: %v", err)
	}

	// --- blocking revokes the session and the tunnel
	call("POST", fmt.Sprintf("/admin/api/users/%d/block", id), "", map[string]bool{"blocked": true}, true)
	if code, _ := call("GET", "/api/me", token, nil, false); code != 401 {
		t.Fatalf("blocked user's session still valid: %d", code)
	}
	if err := fetchThrough(t, link, site.URL); err == nil {
		t.Fatal("blocked user can still use the tunnel")
	}

	// --- unblocked: sign in again (blocking signed every device out)
	call("POST", fmt.Sprintf("/admin/api/users/%d/block", id), "", map[string]bool{"blocked": false}, true)
	login := func(device string) (string, string) {
		t.Helper()
		store.db.Exec(`DELETE FROM login_codes`) // skip the one-minute resend gap
		call("POST", "/api/auth/request", "", map[string]string{"email": "ali@example.com"}, false)
		code, out := call("POST", "/api/auth/verify", "", map[string]string{"email": "ali@example.com", "code": mail.codes["ali@example.com"], "device": device}, false)
		if code != 200 {
			t.Fatalf("login %s: %d %v", device, code, out)
		}
		acc := out["account"].(map[string]any)
		return out["token"].(string), acc["servers"].([]any)[0].(map[string]any)["link"].(string)
	}
	tokA, linkA := login("Phone A")
	if linkA == link {
		t.Fatal("a new device must get its own key")
	}
	if err := fetchThrough(t, linkA, site.URL); err != nil {
		t.Fatalf("re-signed-in device cannot connect: %v", err)
	}

	// --- Sync restores keys after an Xray restart (simulated by removing them).
	sessions, _ := store.Sessions(id)
	for _, s := range sessions {
		xr.RemoveKey(context.Background(), s.xrayEmail())
	}
	if err := fetchThrough(t, linkA, site.URL); err == nil {
		t.Fatal("key removal did not take effect")
	}
	if err := app.Sync(context.Background()); err != nil {
		t.Fatal(err)
	}
	if err := fetchThrough(t, linkA, site.URL); err != nil {
		t.Fatalf("sync did not restore the device: %v", err)
	}

	// --- device limit (3): a 4th sign-in signs out the least recently used device.
	login("Phone B")
	login("Phone C")
	_, linkD := login("Phone D")
	if code, _ := call("GET", "/api/me", tokA, nil, false); code != 401 {
		t.Fatalf("oldest device still signed in past the limit: %d", code)
	}
	if err := fetchThrough(t, linkA, site.URL); err == nil {
		t.Fatal("signed-out device can still use the tunnel")
	}
	if err := fetchThrough(t, linkD, site.URL); err != nil {
		t.Fatalf("newest device cannot connect: %v", err)
	}

	// --- Sync removes stale keys (e.g. a device deleted while Xray was unreachable).
	xr.AddKey(context.Background(), "sstale@tulpor", newUUID())
	app.Sync(context.Background())
	if have, _ := xr.Emails(context.Background()); have["sstale@tulpor"] || len(have) != 3 {
		t.Fatalf("sync left wrong keys: %v", have)
	}
}

func TestCodeAttemptsAreLimited(t *testing.T) {
	store, _ := openStore(filepath.Join(t.TempDir(), "t.db"))
	defer store.Close()
	now := time.Now()
	store.SaveCode("a@b.cd", "123456", time.Minute, 0, now)
	for i := 0; i < maxCodeAttempts; i++ {
		store.CheckCode("a@b.cd", "999999", now)
	}
	if err := store.CheckCode("a@b.cd", "123456", now); err != errTooManyTries {
		t.Fatalf("expected lockout after %d wrong tries, got %v", maxCodeAttempts, err)
	}
}

func TestCodeExpires(t *testing.T) {
	store, _ := openStore(filepath.Join(t.TempDir(), "t.db"))
	defer store.Close()
	now := time.Now()
	store.SaveCode("a@b.cd", "123456", time.Minute, 0, now)
	if err := store.CheckCode("a@b.cd", "123456", now.Add(2*time.Minute)); err != errBadCode {
		t.Fatalf("expired code accepted: %v", err)
	}
}
