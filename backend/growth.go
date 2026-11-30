package main

import (
	"context"
	"crypto/rand"
	"database/sql"
	"errors"
	"fmt"
	"log"
	"math/big"
	"net/http"
	"regexp"
	"strings"
	"time"
)

func (s *Store) migrateGrowth() error {
	for _, c := range [][3]string{
		{"users", "ref_code", "TEXT NOT NULL DEFAULT ''"},
		{"users", "referred_by", "INTEGER NOT NULL DEFAULT 0"},
		{"users", "ref_rewarded", "INTEGER NOT NULL DEFAULT 0"},
		{"users", "remind_exp", "INTEGER NOT NULL DEFAULT 0"},
		{"users", "remind_stage", "INTEGER NOT NULL DEFAULT 0"},
		{"payments", "promo", "TEXT NOT NULL DEFAULT ''"},
		{"payments", "bonus_days", "INTEGER NOT NULL DEFAULT 0"},
	} {
		if err := s.addColumn(c[0], c[1], c[2]); err != nil {
			return err
		}
	}
	_, err := s.db.Exec(`
CREATE TABLE IF NOT EXISTS promos (
  code TEXT PRIMARY KEY,
  percent INTEGER NOT NULL DEFAULT 0,
  bonus_days INTEGER NOT NULL DEFAULT 0,
  max_uses INTEGER NOT NULL DEFAULT 0,
  used INTEGER NOT NULL DEFAULT 0,
  expires_at INTEGER NOT NULL DEFAULT 0,
  active INTEGER NOT NULL DEFAULT 1,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS users_ref_code ON users(ref_code);`)
	return err
}

// --- referrals -------------------------------------------------------------------------

const codeAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O, 1/I

func randomToken(n int) string {
	b := make([]byte, n)
	for i := range b {
		k, _ := rand.Int(rand.Reader, big.NewInt(int64(len(codeAlphabet))))
		b[i] = codeAlphabet[k.Int64()]
	}
	return string(b)
}

// RefCode returns the user's invite code, creating it on first use.
func (s *Store) RefCode(userID int64) (string, error) {
	var code string
	if err := s.db.QueryRow(`SELECT ref_code FROM users WHERE id = ?`, userID).Scan(&code); err != nil {
		return "", err
	}
	if code != "" {
		return code, nil
	}
	for i := 0; i < 10; i++ {
		code = randomToken(6)
		var n int
		_ = s.db.QueryRow(`SELECT COUNT(*) FROM users WHERE ref_code = ?`, code).Scan(&n)
		if n > 0 {
			continue
		}
		if _, err := s.db.Exec(`UPDATE users SET ref_code = ? WHERE id = ? AND ref_code = ''`, code, userID); err != nil {
			return "", err
		}
		return code, s.db.QueryRow(`SELECT ref_code FROM users WHERE id = ?`, userID).Scan(&code)
	}
	return "", errors.New("could not create code")
}

type referralInfo struct {
	Code      string `json:"code"`
	Invited   int    `json:"invited"`
	Rewarded  int    `json:"rewarded"`
	BonusDays int    `json:"bonusDays"`
	CanEnter  bool   `json:"canEnter"`
	Entered   bool   `json:"entered"`
}

func (s *Store) approvedPayments(userID int64) int {
	var n int
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM payments WHERE user_id = ? AND status = ?`, userID, statusApproved).Scan(&n)
	return n
}

func (a *App) referralInfo(u User) (referralInfo, error) {
	code, err := a.store.RefCode(u.ID)
	if err != nil {
		return referralInfo{}, err
	}
	in := referralInfo{Code: code, BonusDays: a.settings().referral()}
	var by int64
	_ = a.store.db.QueryRow(`SELECT referred_by FROM users WHERE id = ?`, u.ID).Scan(&by)
	_ = a.store.db.QueryRow(`SELECT COUNT(*), COALESCE(SUM(ref_rewarded), 0) FROM users WHERE referred_by = ?`, u.ID).Scan(&in.Invited, &in.Rewarded)
	in.Entered = by != 0
	in.CanEnter = by == 0 && a.store.approvedPayments(u.ID) == 0 && in.BonusDays > 0
	return in, nil
}

// enterReferral links a new customer to the friend who invited them.
func (a *App) enterReferral(u User, code string) error {
	code = strings.ToUpper(strings.TrimSpace(code))
	info, err := a.referralInfo(u)
	if err != nil {
		return err
	}
	switch {
	case info.Entered:
		return errors.New("already_entered")
	case !info.CanEnter:
		return errors.New("not_allowed")
	case code == info.Code:
		return errors.New("own_code")
	}
	var inviter int64
	err = a.store.db.QueryRow(`SELECT id FROM users WHERE ref_code = ? AND ref_code != ''`, code).Scan(&inviter)
	if errors.Is(err, sql.ErrNoRows) {
		return errors.New("invalid_code")
	}
	if err != nil {
		return err
	}
	_, err = a.store.db.Exec(`UPDATE users SET referred_by = ? WHERE id = ? AND referred_by = 0`, inviter, u.ID)
	return err
}

// rewardReferral gives both sides the bonus once, when the invited friend's first
// payment is approved.
func (a *App) rewardReferral(ctx context.Context, userID int64) {
	days := a.settings().referral()
	if days <= 0 {
		return
	}
	var inviter int64
	err := a.store.db.QueryRow(`SELECT referred_by FROM users WHERE id = ? AND ref_rewarded = 0`, userID).Scan(&inviter)
	if err != nil || inviter == 0 {
		return
	}
	res, err := a.store.db.Exec(`UPDATE users SET ref_rewarded = 1 WHERE id = ? AND ref_rewarded = 0`, userID)
	if err != nil {
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return
	}
	now := a.now()
	for _, id := range []int64{userID, inviter} {
		u, err := a.store.ExtendUser(id, days, now)
		if err != nil {
			continue
		}
		if err := a.applyUser(ctx, u); err != nil {
			logf("xray apply referral bonus %d: %v", id, err)
		}
	}
	if inv, err := a.store.UserByID(inviter); err == nil {
		go func() {
			body := fmt.Sprintf("Do'stingiz Tulpor VPN obunasini oldi — sizga +%d kun qo'shildi! Rahmat.\r\n"+
				"Ваш друг оформил подписку Tulpor VPN — вам добавлено +%d дней! Спасибо.\r\n", days, days)
			if err := a.mailer.Send(inv.Email, "Tulpor VPN: +"+fmt.Sprint(days)+" kun / дней", body); err != nil {
				logf("referral mail: %v", err)
			}
		}()
	}
}

// --- promo codes ---------------------------------------------------------------------

type Promo struct {
	Code      string    `json:"code"`
	Percent   int       `json:"percent"`
	BonusDays int       `json:"bonusDays"`
	MaxUses   int       `json:"maxUses"`
	Used      int       `json:"used"`
	ExpiresAt time.Time `json:"expiresAt,omitempty"`
	Active    bool      `json:"active"`
	CreatedAt time.Time `json:"createdAt"`
}

func (p Promo) price(full int) int {
	return full - full*p.Percent/100
}

var promoRe = regexp.MustCompile(`^[A-Z0-9_-]{3,20}$`)

const promoCols = `code, percent, bonus_days, max_uses, used, expires_at, active, created_at`

func scanPromo(r interface{ Scan(...any) error }) (Promo, error) {
	var p Promo
	var exp, created int64
	var active int
	err := r.Scan(&p.Code, &p.Percent, &p.BonusDays, &p.MaxUses, &p.Used, &exp, &active, &created)
	if errors.Is(err, sql.ErrNoRows) {
		return p, ErrNotFound
	}
	if exp > 0 {
		p.ExpiresAt = time.Unix(exp, 0)
	}
	p.Active, p.CreatedAt = active != 0, time.Unix(created, 0)
	return p, err
}

func (s *Store) Promo(code string) (Promo, error) {
	return scanPromo(s.db.QueryRow(`SELECT `+promoCols+` FROM promos WHERE code = ?`, strings.ToUpper(strings.TrimSpace(code))))
}

func (s *Store) Promos() ([]Promo, error) {
	rows, err := s.db.Query(`SELECT ` + promoCols + ` FROM promos ORDER BY created_at DESC`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Promo{}
	for rows.Next() {
		p, err := scanPromo(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// checkPromo returns the promo if this user may use it now.
func (a *App) checkPromo(userID int64, code string) (Promo, error) {
	p, err := a.store.Promo(code)
	if err != nil {
		return p, errors.New("invalid_promo")
	}
	now := a.now()
	switch {
	case !p.Active:
		return p, errors.New("invalid_promo")
	case !p.ExpiresAt.IsZero() && now.After(p.ExpiresAt):
		return p, errors.New("promo_expired")
	case p.MaxUses > 0 && p.Used >= p.MaxUses:
		return p, errors.New("promo_used_up")
	}
	var n int
	_ = a.store.db.QueryRow(`SELECT COUNT(*) FROM payments WHERE user_id = ? AND promo = ? AND status != ?`, userID, p.Code, statusRejected).Scan(&n)
	if n > 0 {
		return p, errors.New("promo_already_used")
	}
	return p, nil
}

// --- statistics ------------------------------------------------------------------------

// statsZone is the day boundary for "today" in the statistics (Moscow time).
var statsZone = time.FixedZone("MSK", 3*3600)

func (a *App) stats() (map[string]any, error) {
	db := a.store.db
	now := a.now()
	day := func(t time.Time) time.Time {
		t = t.In(statsZone)
		return time.Date(t.Year(), t.Month(), t.Day(), 0, 0, 0, 0, statsZone)
	}
	today := day(now)
	count := func(q string, args ...any) int {
		var n int
		_ = db.QueryRow(q, args...).Scan(&n)
		return n
	}
	revenue := func(from time.Time) int {
		return count(`SELECT COALESCE(SUM(amount), 0) FROM payments WHERE status = ? AND decided_at >= ?`, statusApproved, from.Unix())
	}
	out := map[string]any{
		"currency":      a.settings().payment().Currency,
		"users":         count(`SELECT COUNT(*) FROM users`),
		"active":        count(`SELECT COUNT(*) FROM users WHERE blocked = 0 AND expires_at > ?`, now.Unix()),
		"paying":        count(`SELECT COUNT(DISTINCT user_id) FROM payments WHERE status = ?`, statusApproved),
		"newToday":      count(`SELECT COUNT(*) FROM users WHERE created_at >= ?`, today.Unix()),
		"new7d":         count(`SELECT COUNT(*) FROM users WHERE created_at >= ?`, today.AddDate(0, 0, -6).Unix()),
		"new30d":        count(`SELECT COUNT(*) FROM users WHERE created_at >= ?`, today.AddDate(0, 0, -29).Unix()),
		"revenueToday":  revenue(today),
		"revenue7d":     revenue(today.AddDate(0, 0, -6)),
		"revenue30d":    revenue(today.AddDate(0, 0, -29)),
		"revenueAll":    revenue(time.Unix(0, 0)),
		"pending":       count(`SELECT COUNT(*) FROM payments WHERE status = ?`, statusPending),
		"expiring3d":    count(`SELECT COUNT(*) FROM users WHERE blocked = 0 AND expires_at > ? AND expires_at <= ?`, now.Unix(), now.Add(72*time.Hour).Unix()),
		"devices":       count(`SELECT COUNT(*) FROM sessions`),
		"referrals":     count(`SELECT COUNT(*) FROM users WHERE ref_rewarded = 1`),
		"promoPayments": count(`SELECT COUNT(*) FROM payments WHERE status = ? AND promo != ''`, statusApproved),
	}
	daily := make([]map[string]any, 0, 14)
	for i := 13; i >= 0; i-- {
		from := today.AddDate(0, 0, -i)
		to := from.AddDate(0, 0, 1)
		daily = append(daily, map[string]any{
			"date":    from.Format("02.01"),
			"revenue": count(`SELECT COALESCE(SUM(amount), 0) FROM payments WHERE status = ? AND decided_at >= ? AND decided_at < ?`, statusApproved, from.Unix(), to.Unix()),
			"users":   count(`SELECT COUNT(*) FROM users WHERE created_at >= ? AND created_at < ?`, from.Unix(), to.Unix()),
		})
	}
	out["daily"] = daily
	return out, nil
}

// --- expiry reminders ----------------------------------------------------------------------

// Reminder stages, stored per expiry date so an extension starts the cycle again.
const (
	remind3d    = 1
	remind1d    = 2
	remindEnded = 3
)

type reminderUser struct {
	ID              int64
	Email           string
	Created, Expiry int64
	ExpSeen, Stage  int64
}

func (a *App) sendReminders() {
	now := a.now()
	rows, err := a.store.db.Query(`SELECT id, email, created_at, expires_at, remind_exp, remind_stage FROM users
		WHERE blocked = 0 AND expires_at > ? AND expires_at <= ?`, now.Add(-48*time.Hour).Unix(), now.Add(72*time.Hour).Unix())
	if err != nil {
		log.Printf("reminders: %v", err)
		return
	}
	var list []reminderUser
	for rows.Next() {
		var r reminderUser
		if err := rows.Scan(&r.ID, &r.Email, &r.Created, &r.Expiry, &r.ExpSeen, &r.Stage); err == nil {
			list = append(list, r)
		}
	}
	rows.Close()
	for _, r := range list {
		if r.ExpSeen != r.Expiry {
			r.Stage = 0
		}
		left := time.Unix(r.Expiry, 0).Sub(now)
		var stage int64
		switch {
		case left <= 0:
			// Accounts that never had access (no trial, never paid) get no "ended" mail.
			if r.Expiry-r.Created < 3600 {
				continue
			}
			stage = remindEnded
		case left <= 24*time.Hour:
			stage = remind1d
		default:
			stage = remind3d
		}
		if r.Stage >= stage {
			continue
		}
		if err := a.mailer.Send(r.Email, reminderSubject(stage), reminderBody(stage, time.Unix(r.Expiry, 0))); err != nil {
			logf("reminder to %s: %v", r.Email, err)
			continue
		}
		_, _ = a.store.db.Exec(`UPDATE users SET remind_exp = ?, remind_stage = ? WHERE id = ?`, r.Expiry, stage, r.ID)
	}
}

func reminderSubject(stage int64) string {
	if stage == remindEnded {
		return "Tulpor VPN: obuna tugadi / подписка закончилась"
	}
	return "Tulpor VPN: obuna tugayapti / подписка заканчивается"
}

func reminderBody(stage int64, exp time.Time) string {
	date := exp.In(statsZone).Format("02.01.2006 15:04")
	switch stage {
	case remindEnded:
		return "Tulpor VPN obunangiz tugadi. Ilovani oching → Premium → tarif tanlang va to'lovni yuboring.\r\n\r\n" +
			"Ваша подписка Tulpor VPN закончилась. Откройте приложение → Premium → выберите тариф и отправьте оплату.\r\n"
	default:
		return fmt.Sprintf("Tulpor VPN obunangiz %s (MSK) da tugaydi. Uzilib qolmaslik uchun ilovada Premium → uzaytiring.\r\n\r\n"+
			"Ваша подписка Tulpor VPN закончится %s (МСК). Чтобы не остаться без VPN, продлите её в приложении → Premium.\r\n", date, date)
	}
}

func (a *App) ReminderLoop(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		a.sendReminders()
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

// --- HTTP ----------------------------------------------------------------------------------

func (a *App) growthRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/referral", a.auth(func(w http.ResponseWriter, _ *http.Request, u User) {
		info, err := a.referralInfo(u)
		if err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, info)
	}))
	mux.HandleFunc("POST /api/referral", a.auth(func(w http.ResponseWriter, r *http.Request, u User) {
		var in struct{ Code string }
		if !readJSON(w, r, &in) {
			return
		}
		if err := a.enterReferral(u, in.Code); err != nil {
			switch err.Error() {
			case "already_entered", "not_allowed", "own_code", "invalid_code":
				writeErr(w, 400, err.Error())
			default:
				internal(w, err)
			}
			return
		}
		info, _ := a.referralInfo(u)
		writeJSON(w, 200, info)
	}))
	mux.HandleFunc("POST /api/promo/check", a.auth(func(w http.ResponseWriter, r *http.Request, u User) {
		var in struct{ Code, Plan string }
		if !readJSON(w, r, &in) {
			return
		}
		p, err := a.checkPromo(u.ID, in.Code)
		if err != nil {
			writeErr(w, 400, err.Error())
			return
		}
		out := map[string]any{"code": p.Code, "percent": p.Percent, "bonusDays": p.BonusDays}
		if plan, ok := a.settings().payment().plan(in.Plan); ok {
			out["price"] = p.price(plan.Price)
		}
		writeJSON(w, 200, out)
	}))

	mux.HandleFunc("GET /admin/api/stats", a.admin(func(w http.ResponseWriter, _ *http.Request) {
		s, err := a.stats()
		if err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, s)
	}))
	mux.HandleFunc("GET /admin/api/promos", a.admin(func(w http.ResponseWriter, _ *http.Request) {
		ps, err := a.store.Promos()
		if err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, map[string]any{"promos": ps})
	}))
	mux.HandleFunc("POST /admin/api/promos", a.admin(func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Code                        string
			Percent, BonusDays, MaxUses int
			ValidDays                   int // 0 = no end date
		}
		if !readJSON(w, r, &in) {
			return
		}
		code := strings.ToUpper(strings.TrimSpace(in.Code))
		if code == "" {
			code = randomToken(8)
		}
		if !promoRe.MatchString(code) || in.Percent < 0 || in.Percent > 90 || in.BonusDays < 0 || in.BonusDays > 365 ||
			(in.Percent == 0 && in.BonusDays == 0) || in.MaxUses < 0 || in.MaxUses > 100000 || in.ValidDays < 0 || in.ValidDays > 3650 {
			writeErr(w, 400, "invalid_promo")
			return
		}
		var exp int64
		if in.ValidDays > 0 {
			exp = a.now().Add(time.Duration(in.ValidDays) * 24 * time.Hour).Unix()
		}
		_, err := a.store.db.Exec(`INSERT INTO promos (code, percent, bonus_days, max_uses, expires_at, created_at) VALUES (?, ?, ?, ?, ?, ?)`,
			code, in.Percent, in.BonusDays, in.MaxUses, exp, a.now().Unix())
		if err != nil {
			if strings.Contains(err.Error(), "UNIQUE") {
				writeErr(w, 409, "promo_exists")
				return
			}
			internal(w, err)
			return
		}
		p, _ := a.store.Promo(code)
		writeJSON(w, 200, map[string]any{"promo": p})
	}))
	mux.HandleFunc("POST /admin/api/promos/{code}/active", a.admin(func(w http.ResponseWriter, r *http.Request) {
		var in struct{ Active bool }
		if !readJSON(w, r, &in) {
			return
		}
		res, err := a.store.db.Exec(`UPDATE promos SET active = ? WHERE code = ?`, boolInt(in.Active), strings.ToUpper(r.PathValue("code")))
		if err != nil {
			internal(w, err)
			return
		}
		if n, _ := res.RowsAffected(); n == 0 {
			writeErr(w, 404, "not_found")
			return
		}
		p, _ := a.store.Promo(r.PathValue("code"))
		writeJSON(w, 200, map[string]any{"promo": p})
	}))
	mux.HandleFunc("DELETE /admin/api/promos/{code}", a.admin(func(w http.ResponseWriter, r *http.Request) {
		if _, err := a.store.db.Exec(`DELETE FROM promos WHERE code = ?`, strings.ToUpper(r.PathValue("code"))); err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
}

func boolInt(b bool) int {
	if b {
		return 1
	}
	return 0
}
