package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
)

// Live holds settings the admin can change at runtime from the panel. Values saved in
// the database override the environment defaults and take effect immediately.
type Live struct {
	mu           sync.RWMutex
	pay          PaymentConfig
	trialDays    int
	adminEmail   string
	support      string
	deviceLimit  int
	referralDays int
}

func newLive(c Config) *Live {
	l := &Live{pay: c.Payment, trialDays: c.TrialDays, adminEmail: c.AdminEmail, support: c.Support,
		deviceLimit: c.DeviceLimit, referralDays: c.ReferralDays}
	if l.deviceLimit < 1 {
		l.deviceLimit = 3
	}
	return l
}

func (l *Live) supportName() string {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.support
}

func (l *Live) devices() int {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.deviceLimit
}

func (l *Live) referral() int {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.referralDays
}

var supportRe = regexp.MustCompile(`^[A-Za-z0-9_]{4,32}$`)

// normSupport accepts "@name", "name", "t.me/name" or "https://t.me/name" and returns "name".
func normSupport(s string) string {
	s = strings.TrimSpace(s)
	for _, p := range []string{"https://", "http://", "t.me/", "telegram.me/", "@"} {
		s = strings.TrimPrefix(s, p)
	}
	return strings.Trim(s, "/")
}

func (l *Live) payment() PaymentConfig {
	l.mu.RLock()
	defer l.mu.RUnlock()
	p := l.pay
	p.Plans = append([]Plan(nil), l.pay.Plans...)
	return p
}

func (l *Live) trial() int {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.trialDays
}

func (l *Live) notifyEmail() string {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.adminEmail
}

// settings returns the live settings, created from the environment on first use.
func (a *App) settings() *Live {
	a.liveOnce.Do(func() {
		if a.live == nil {
			a.live = newLive(a.cfg)
		}
	})
	return a.live
}

// --- persistence -------------------------------------------------------------------

func (s *Store) migrateSettings() error {
	_, err := s.db.Exec(`CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)`)
	return err
}

func (s *Store) Settings() (map[string]string, error) {
	rows, err := s.db.Query(`SELECT key, value FROM settings`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]string{}
	for rows.Next() {
		var k, v string
		if err := rows.Scan(&k, &v); err != nil {
			return nil, err
		}
		out[k] = v
	}
	return out, rows.Err()
}

func (s *Store) SaveSettings(kv map[string]string) error {
	tx, err := s.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	for k, v := range kv {
		if _, err := tx.Exec(`INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`, k, v); err != nil {
			return err
		}
	}
	return tx.Commit()
}

// loadSettings applies values saved from the admin panel over the environment.
func (a *App) loadSettings() error {
	kv, err := a.store.Settings()
	if err != nil {
		return err
	}
	return a.settings().apply(kv)
}

func (l *Live) apply(kv map[string]string) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if v, ok := kv["pay_card"]; ok {
		l.pay.Card = v
	}
	if v, ok := kv["pay_holder"]; ok {
		l.pay.Holder = v
	}
	if v, ok := kv["plans"]; ok {
		plans, err := parsePlans(v)
		if err != nil {
			return err
		}
		l.pay.Plans = plans
	}
	if v, ok := kv["trial_days"]; ok {
		n, err := strconv.Atoi(v)
		if err != nil {
			return err
		}
		l.trialDays = n
	}
	if v, ok := kv["admin_email"]; ok {
		l.adminEmail = v
	}
	if v, ok := kv["currency"]; ok && v != "" {
		l.pay.Currency = v
	}
	if v, ok := kv["support"]; ok {
		l.support = v
	}
	if v, ok := kv["device_limit"]; ok {
		if n, err := strconv.Atoi(v); err == nil && n > 0 {
			l.deviceLimit = n
		}
	}
	if v, ok := kv["referral_days"]; ok {
		if n, err := strconv.Atoi(v); err == nil && n >= 0 {
			l.referralDays = n
		}
	}
	return nil
}

// --- admin API ---------------------------------------------------------------------

type settingsDTO struct {
	Card       string `json:"card"`
	Holder     string `json:"holder"`
	Currency   string `json:"currency"`
	Plans      []Plan `json:"plans"`
	TrialDays  int    `json:"trialDays"`
	AdminEmail string `json:"adminEmail"`
	// Pointers: older apps do not send these fields, which must then stay unchanged.
	Support      *string `json:"support,omitempty"`
	DeviceLimit  *int    `json:"deviceLimit,omitempty"`
	ReferralDays *int    `json:"referralDays,omitempty"`
}

var cardRe = regexp.MustCompile(`^[0-9 ]+$`)

func (in settingsDTO) validate() (map[string]string, error) {
	card := strings.Join(strings.Fields(in.Card), " ")
	if card != "" {
		digits := strings.ReplaceAll(card, " ", "")
		if !cardRe.MatchString(card) || len(digits) < 12 || len(digits) > 19 {
			return nil, errors.New("invalid_card")
		}
	}
	holder := strings.TrimSpace(in.Holder)
	if len(holder) > 60 || strings.ContainsAny(holder, "\r\n") {
		return nil, errors.New("invalid_holder")
	}
	if len(in.Plans) == 0 || len(in.Plans) > 6 {
		return nil, errors.New("invalid_plans")
	}
	sort.Slice(in.Plans, func(i, j int) bool { return in.Plans[i].Days < in.Plans[j].Days })
	seen := map[int]bool{}
	parts := make([]string, 0, len(in.Plans))
	for _, p := range in.Plans {
		if p.Days < 1 || p.Days > 3650 || p.Price < 1 || p.Price > 100_000_000 || seen[p.Days] {
			return nil, errors.New("invalid_plans")
		}
		seen[p.Days] = true
		parts = append(parts, fmt.Sprintf("%d:%d", p.Days, p.Price))
	}
	if in.TrialDays < 0 || in.TrialDays > 365 {
		return nil, errors.New("invalid_trial")
	}
	email := normEmail(in.AdminEmail)
	if email != "" && !emailRe.MatchString(email) {
		return nil, errors.New("invalid_email")
	}
	kv := map[string]string{
		"pay_card": card, "pay_holder": holder, "plans": strings.Join(parts, ","),
		"trial_days": strconv.Itoa(in.TrialDays), "admin_email": email,
	}
	if cur := strings.TrimSpace(in.Currency); cur != "" {
		if len([]rune(cur)) > 12 || strings.ContainsAny(cur, "\r\n<>") {
			return nil, errors.New("invalid_currency")
		}
		kv["currency"] = cur
	}
	if in.Support != nil {
		sup := normSupport(*in.Support)
		if sup != "" && !supportRe.MatchString(sup) {
			return nil, errors.New("invalid_support")
		}
		kv["support"] = sup
	}
	if in.DeviceLimit != nil {
		if *in.DeviceLimit < 1 || *in.DeviceLimit > 20 {
			return nil, errors.New("invalid_devices")
		}
		kv["device_limit"] = strconv.Itoa(*in.DeviceLimit)
	}
	if in.ReferralDays != nil {
		if *in.ReferralDays < 0 || *in.ReferralDays > 365 {
			return nil, errors.New("invalid_referral")
		}
		kv["referral_days"] = strconv.Itoa(*in.ReferralDays)
	}
	return kv, nil
}

func (a *App) settingsRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /admin/api/settings", a.admin(func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, 200, a.settingsView())
	}))
	mux.HandleFunc("PUT /admin/api/settings", a.admin(func(w http.ResponseWriter, r *http.Request) {
		var in settingsDTO
		r.Body = http.MaxBytesReader(w, r.Body, 16<<10)
		if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
			writeErr(w, 400, "bad_request")
			return
		}
		kv, err := in.validate()
		if err != nil {
			writeErr(w, 400, err.Error())
			return
		}
		if err := a.store.SaveSettings(kv); err != nil {
			internal(w, err)
			return
		}
		if err := a.settings().apply(kv); err != nil {
			internal(w, err)
			return
		}
		logf("settings updated from admin panel")
		writeJSON(w, 200, a.settingsView())
	}))
}

func (a *App) settingsView() settingsDTO {
	l := a.settings()
	p := l.payment()
	sup, dev, ref := l.supportName(), l.devices(), l.referral()
	return settingsDTO{Card: p.Card, Holder: p.Holder, Currency: p.Currency, Plans: p.Plans, TrialDays: l.trial(), AdminEmail: l.notifyEmail(),
		Support: &sup, DeviceLimit: &dev, ReferralDays: &ref}
}
