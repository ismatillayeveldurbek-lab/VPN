package main

import (
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"math/big"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"sync"
	"time"
)

type App struct {
	cfg    Config
	store  *Store
	xray   *Xray
	mailer Mailer
	server ServerInfo
	now    func() time.Time
	limit  *ipLimiter

	live     *Live
	liveOnce sync.Once
}

var emailRe = regexp.MustCompile(`^[^@\s]{1,64}@[^@\s]+\.[^@\s]{2,}$`)

func (a *App) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /api/auth/request", a.handleRequestCode)
	mux.HandleFunc("POST /api/auth/verify", a.handleVerify)
	mux.HandleFunc("GET /api/me", a.authS(a.handleMe))
	mux.HandleFunc("POST /api/logout", a.handleLogout)
	a.deviceRoutes(mux)
	a.growthRoutes(mux)
	a.publicRoutes(mux)
	mux.HandleFunc("GET /api/health", func(w http.ResponseWriter, _ *http.Request) { writeJSON(w, 200, map[string]any{"ok": true}) })
	a.adminRoutes(mux)
	a.paymentRoutes(mux)
	a.settingsRoutes(mux)
	a.releaseRoutes(mux)
	return securityHeaders(mux)
}

// --- auth -------------------------------------------------------------------------

func (a *App) handleRequestCode(w http.ResponseWriter, r *http.Request) {
	var in struct{ Email string }
	if !readJSON(w, r, &in) {
		return
	}
	email := normEmail(in.Email)
	if !emailRe.MatchString(email) {
		writeErr(w, 400, "invalid_email")
		return
	}
	if !a.limit.allow(clientIP(r), a.now()) {
		writeErr(w, 429, "too_many_requests")
		return
	}
	code := randomCode()
	switch err := a.store.SaveCode(email, code, a.cfg.CodeTTL, time.Minute, a.now()); {
	case errors.Is(err, errTooSoon):
		writeErr(w, 429, "wait_before_resend")
		return
	case err != nil:
		internal(w, err)
		return
	}
	if err := a.mailer.SendCode(email, code); err != nil {
		log.Printf("send code to %s: %v", email, err)
		writeErr(w, 502, "email_failed")
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (a *App) handleVerify(w http.ResponseWriter, r *http.Request) {
	var in struct{ Email, Code, Device string }
	if !readJSON(w, r, &in) {
		return
	}
	now := a.now()
	switch err := a.store.CheckCode(in.Email, in.Code, now); {
	case errors.Is(err, errBadCode):
		writeErr(w, 401, "invalid_code")
		return
	case errors.Is(err, errTooManyTries):
		writeErr(w, 429, "too_many_attempts")
		return
	case err != nil:
		internal(w, err)
		return
	}
	u, created, err := a.store.UpsertUser(in.Email, a.settings().trial(), now)
	if err != nil {
		internal(w, err)
		return
	}
	if u.Blocked {
		writeErr(w, 403, "blocked")
		return
	}
	if created {
		log.Printf("new user %s (trial until %s)", u.Email, u.ExpiresAt.Format(time.DateOnly))
	}
	token, sess, err := a.store.NewSession(u.ID, in.Device, now)
	if err != nil {
		internal(w, err)
		return
	}
	a.enforceDeviceLimit(r.Context(), u.ID)
	if err := a.applyUser(r.Context(), u); err != nil {
		log.Printf("xray apply %s: %v", u.Email, err)
	}
	writeJSON(w, 200, map[string]any{"token": token, "account": a.account(u, sess)})
}

func (a *App) handleLogout(w http.ResponseWriter, r *http.Request) {
	if t := bearer(r); t != "" {
		if s, err := a.store.DeleteSession(t); err == nil {
			a.revoke(r.Context(), s)
		}
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

func (a *App) auth(next func(http.ResponseWriter, *http.Request, User)) http.HandlerFunc {
	return a.authS(func(w http.ResponseWriter, r *http.Request, u User, _ Session) { next(w, r, u) })
}

// authS is auth that also passes the signed-in device.
func (a *App) authS(next func(http.ResponseWriter, *http.Request, User, Session)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		u, s, err := a.store.SessionUser(bearer(r))
		if err != nil {
			writeErr(w, 401, "unauthorized")
			return
		}
		if u.Blocked {
			writeErr(w, 403, "blocked")
			return
		}
		next(w, r, u, s)
	}
}

func (a *App) handleMe(w http.ResponseWriter, _ *http.Request, u User, s Session) {
	now := a.now()
	a.store.Touch(u.ID, now)
	a.store.TouchSession(s.ID, now)
	writeJSON(w, 200, a.account(u, s))
}

// account is what the app shows: plan state plus this device's personal server link(s).
func (a *App) account(u User, s Session) map[string]any {
	active := u.Active(a.now())
	servers := []map[string]string{}
	if active {
		servers = append(servers, map[string]string{"name": a.server.Name, "link": a.link(s.UUID)})
	}
	return map[string]any{
		"admin":     a.isAdmin(u),
		"email":     u.Email,
		"active":    active,
		"expiresAt": u.ExpiresAt.UTC().Format(time.RFC3339),
		"servers":   servers,
	}
}

// link builds a device's personal vless:// link (same format as server/install.sh).
func (a *App) link(uuid string) string {
	s := a.server
	q := url.Values{}
	q.Set("encryption", "none")
	q.Set("security", "reality")
	q.Set("sni", s.SNI)
	q.Set("fp", "chrome")
	q.Set("pbk", s.PublicKey)
	q.Set("sid", s.ShortID)
	if s.Mode == "xhttp" {
		q.Set("type", "xhttp")
		q.Set("path", s.XPath)
		q.Set("mode", "auto")
	} else {
		q.Set("type", "tcp")
		q.Set("flow", "xtls-rprx-vision")
	}
	name := s.Name
	if name == "" {
		name = "Tulpor"
	}
	return fmt.Sprintf("vless://%s@%s?%s#%s", uuid, net.JoinHostPort(s.IP, s.Port), q.Encode(), url.PathEscape(name))
}

// --- helpers ----------------------------------------------------------------------

func randomCode() string {
	n, _ := rand.Int(rand.Reader, big.NewInt(1_000_000))
	return fmt.Sprintf("%06d", n.Int64())
}

func bearer(r *http.Request) string {
	h := r.Header.Get("Authorization")
	if t, ok := strings.CutPrefix(h, "Bearer "); ok {
		return strings.TrimSpace(t)
	}
	return ""
}

func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 16<<10)
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		writeErr(w, 400, "bad_request")
		return false
	}
	return true
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, status int, code string) {
	writeJSON(w, status, map[string]string{"error": code})
}

func internal(w http.ResponseWriter, err error) {
	log.Printf("internal error: %v", err)
	writeErr(w, 500, "internal")
}

func securityHeaders(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "no-referrer")
		h.ServeHTTP(w, r)
	})
}

// ipLimiter allows at most max code requests per IP per window.
type ipLimiter struct {
	mu     sync.Mutex
	max    int
	window time.Duration
	hits   map[string][]time.Time
}

func newIPLimiter(max int, window time.Duration) *ipLimiter {
	return &ipLimiter{max: max, window: window, hits: map[string][]time.Time{}}
}

func (l *ipLimiter) allow(ip string, now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	recent := l.hits[ip][:0]
	for _, t := range l.hits[ip] {
		if now.Sub(t) < l.window {
			recent = append(recent, t)
		}
	}
	if len(recent) >= l.max {
		l.hits[ip] = recent
		return false
	}
	l.hits[ip] = append(recent, now)
	return true
}
