package main

import (
	"database/sql"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Plan is a subscription option the user pays for by card transfer.
type Plan struct {
	ID    string `json:"id"`
	Days  int    `json:"days"`
	Price int    `json:"price"`
}

// PaymentConfig describes how users pay (shown in the app).
type PaymentConfig struct {
	Card     string // card number users transfer to
	Holder   string // card holder name
	Currency string
	Plans    []Plan
}

// parsePlans reads "30:25000,365:180000" (days:price, comma separated).
func parsePlans(s string) ([]Plan, error) {
	var out []Plan
	for _, part := range strings.Split(s, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		d, p, ok := strings.Cut(part, ":")
		days, err1 := strconv.Atoi(strings.TrimSpace(d))
		price, err2 := strconv.Atoi(strings.TrimSpace(p))
		if !ok || err1 != nil || err2 != nil || days <= 0 || days > 3650 || price <= 0 {
			return nil, fmt.Errorf("bad plan %q (want days:price)", part)
		}
		out = append(out, Plan{ID: fmt.Sprintf("d%d", days), Days: days, Price: price})
	}
	if len(out) == 0 {
		return nil, errors.New("no plans")
	}
	return out, nil
}

func (c PaymentConfig) plan(id string) (Plan, bool) {
	for _, p := range c.Plans {
		if p.ID == id {
			return p, true
		}
	}
	return Plan{}, false
}

type Payment struct {
	ID        int64     `json:"id"`
	UserID    int64     `json:"userId"`
	Email     string    `json:"email,omitempty"`
	PlanID    string    `json:"planId"`
	Days      int       `json:"days"`
	Amount    int       `json:"amount"`
	Status    string    `json:"status"` // pending | approved | rejected
	Note      string    `json:"note"`
	Promo     string    `json:"promo,omitempty"`
	BonusDays int       `json:"bonusDays,omitempty"`
	CreatedAt time.Time `json:"createdAt"`
	DecidedAt time.Time `json:"decidedAt,omitempty"`
}

const (
	statusPending  = "pending"
	statusApproved = "approved"
	statusRejected = "rejected"

	maxReceiptBytes   = 8 << 20
	maxPendingPerUser = 3
)

func (s *Store) migratePayments() error {
	_, err := s.db.Exec(`
CREATE TABLE IF NOT EXISTS payments (
  id INTEGER PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  plan_id TEXT NOT NULL,
  days INTEGER NOT NULL,
  amount INTEGER NOT NULL,
  status TEXT NOT NULL,
  note TEXT NOT NULL DEFAULT '',
  receipt TEXT NOT NULL,
  receipt_type TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  decided_at INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS payments_status ON payments(status, created_at);`)
	return err
}

const paymentCols = `p.id, p.user_id, u.email, p.plan_id, p.days, p.amount, p.status, p.note, p.promo, p.bonus_days, p.created_at, p.decided_at`

func scanPayment(r interface{ Scan(...any) error }) (Payment, error) {
	var p Payment
	var created, decided int64
	err := r.Scan(&p.ID, &p.UserID, &p.Email, &p.PlanID, &p.Days, &p.Amount, &p.Status, &p.Note, &p.Promo, &p.BonusDays, &created, &decided)
	if errors.Is(err, sql.ErrNoRows) {
		return p, ErrNotFound
	}
	p.CreatedAt = time.Unix(created, 0)
	if decided > 0 {
		p.DecidedAt = time.Unix(decided, 0)
	}
	return p, err
}

func (s *Store) CountPending(userID int64) (int, error) {
	var n int
	err := s.db.QueryRow(`SELECT COUNT(*) FROM payments WHERE user_id = ? AND status = ?`, userID, statusPending).Scan(&n)
	return n, err
}

// CreatePayment records a receipt for plan at amount (the plan price after any promo).
func (s *Store) CreatePayment(userID int64, plan Plan, amount int, promo string, bonusDays int, receipt, receiptType string, now time.Time) (Payment, error) {
	res, err := s.db.Exec(`INSERT INTO payments (user_id, plan_id, days, amount, status, receipt, receipt_type, created_at, promo, bonus_days) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		userID, plan.ID, plan.Days, amount, statusPending, receipt, receiptType, now.Unix(), promo, bonusDays)
	if err != nil {
		return Payment{}, err
	}
	id, _ := res.LastInsertId()
	return s.Payment(id)
}

func (s *Store) Payment(id int64) (Payment, error) {
	return scanPayment(s.db.QueryRow(`SELECT `+paymentCols+` FROM payments p JOIN users u ON u.id = p.user_id WHERE p.id = ?`, id))
}

func (s *Store) Payments(userID int64, status string, limit int) ([]Payment, error) {
	q := `SELECT ` + paymentCols + ` FROM payments p JOIN users u ON u.id = p.user_id WHERE 1=1`
	var args []any
	if userID > 0 {
		q += ` AND p.user_id = ?`
		args = append(args, userID)
	}
	if status != "" {
		q += ` AND p.status = ?`
		args = append(args, status)
	}
	q += ` ORDER BY p.created_at DESC LIMIT ?`
	args = append(args, limit)
	rows, err := s.db.Query(q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := []Payment{}
	for rows.Next() {
		p, err := scanPayment(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

func (s *Store) Receipt(id int64) (path, contentType string, err error) {
	err = s.db.QueryRow(`SELECT receipt, receipt_type FROM payments WHERE id = ?`, id).Scan(&path, &contentType)
	if errors.Is(err, sql.ErrNoRows) {
		err = ErrNotFound
	}
	return
}

var errNotPending = errors.New("payment already decided")

// DecidePayment approves (extending the user's access) or rejects a pending payment.
func (s *Store) DecidePayment(id int64, approve bool, note string, now time.Time) (Payment, User, error) {
	p, err := s.Payment(id)
	if err != nil {
		return p, User{}, err
	}
	if p.Status != statusPending {
		return p, User{}, errNotPending
	}
	status := statusRejected
	if approve {
		status = statusApproved
	}
	res, err := s.db.Exec(`UPDATE payments SET status = ?, note = ?, decided_at = ? WHERE id = ? AND status = ?`,
		status, note, now.Unix(), id, statusPending)
	if err != nil {
		return p, User{}, err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return p, User{}, errNotPending // decided concurrently
	}
	var u User
	if approve {
		u, err = s.ExtendUser(p.UserID, p.Days+p.BonusDays, now)
		if err == nil && p.Promo != "" {
			_, _ = s.db.Exec(`UPDATE promos SET used = used + 1 WHERE code = ?`, p.Promo)
		}
	} else {
		u, err = s.UserByID(p.UserID)
	}
	if err != nil {
		return p, u, err
	}
	p, err = s.Payment(id)
	return p, u, err
}

// --- HTTP --------------------------------------------------------------------------

func (a *App) paymentRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/plans", a.handlePlans)
	mux.HandleFunc("POST /api/payments", a.auth(a.handleCreatePayment))
	mux.HandleFunc("GET /api/payments", a.auth(func(w http.ResponseWriter, _ *http.Request, u User) {
		ps, err := a.store.Payments(u.ID, "", 10)
		if err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, map[string]any{"payments": ps})
	}))

	mux.HandleFunc("GET /admin/api/payments", a.admin(func(w http.ResponseWriter, r *http.Request) {
		ps, err := a.store.Payments(0, r.URL.Query().Get("status"), 200)
		if err != nil {
			internal(w, err)
			return
		}
		pending, _ := a.store.Payments(0, statusPending, 1000)
		writeJSON(w, 200, map[string]any{"payments": ps, "pending": len(pending)})
	}))
	mux.HandleFunc("GET /admin/api/payments/{id}/receipt", a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
		path, ctype, err := a.store.Receipt(id)
		if errors.Is(err, ErrNotFound) {
			writeErr(w, 404, "not_found")
			return
		}
		if err != nil {
			internal(w, err)
			return
		}
		w.Header().Set("Content-Type", ctype)
		w.Header().Set("Cache-Control", "private, max-age=3600")
		w.Header().Set("Content-Security-Policy", "default-src 'none'; img-src 'self'")
		http.ServeFile(w, r, filepath.Join(a.receiptDir(), filepath.Base(path)))
	}))
	decide := func(approve bool) http.HandlerFunc {
		return a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
			var in struct{ Note string }
			if !readJSON(w, r, &in) {
				return
			}
			if len(in.Note) > 300 {
				writeErr(w, 400, "note_too_long")
				return
			}
			p, u, err := a.store.DecidePayment(id, approve, strings.TrimSpace(in.Note), a.now())
			switch {
			case errors.Is(err, ErrNotFound):
				writeErr(w, 404, "not_found")
				return
			case errors.Is(err, errNotPending):
				writeErr(w, 409, "already_decided")
				return
			case err != nil:
				internal(w, err)
				return
			}
			if approve {
				if err := a.applyUser(r.Context(), u); err != nil {
					logf("xray apply for user %d (will retry in sync): %v", u.ID, err)
				}
				a.rewardReferral(r.Context(), u.ID)
				if fresh, err := a.store.UserByID(u.ID); err == nil {
					u = fresh // the referral bonus may have extended it
				}
			}
			go a.notifyDecision(u, p)
			writeJSON(w, 200, map[string]any{"payment": p, "user": u})
		})
	}
	mux.HandleFunc("POST /admin/api/payments/{id}/approve", decide(true))
	mux.HandleFunc("POST /admin/api/payments/{id}/reject", decide(false))
}

func (a *App) handlePlans(w http.ResponseWriter, _ *http.Request) {
	pc := a.settings().payment()
	writeJSON(w, 200, map[string]any{
		"card": pc.Card, "holder": pc.Holder, "currency": pc.Currency, "plans": pc.Plans,
		"enabled": pc.Card != "", "support": a.settings().supportName(), "deviceLimit": a.settings().devices(),
		"referralDays": a.settings().referral(),
	})
}

func (a *App) receiptDir() string { return filepath.Join(a.cfg.DataDir, "receipts") }

var receiptTypes = map[string]string{"image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp"}

// handleCreatePayment stores a receipt photo (raw image body) for ?plan=<id>.
func (a *App) handleCreatePayment(w http.ResponseWriter, r *http.Request, u User) {
	pc := a.settings().payment()
	if pc.Card == "" {
		writeErr(w, 503, "payments_disabled")
		return
	}
	plan, ok := pc.plan(r.URL.Query().Get("plan"))
	if !ok {
		writeErr(w, 400, "unknown_plan")
		return
	}
	amount, promoCode, bonus := plan.Price, "", 0
	if code := r.URL.Query().Get("promo"); code != "" {
		pr, err := a.checkPromo(u.ID, code)
		if err != nil {
			writeErr(w, 400, err.Error())
			return
		}
		amount, promoCode, bonus = pr.price(plan.Price), pr.Code, pr.BonusDays
	}
	if n, err := a.store.CountPending(u.ID); err != nil {
		internal(w, err)
		return
	} else if n >= maxPendingPerUser {
		writeErr(w, 429, "too_many_pending")
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxReceiptBytes))
	if err != nil {
		writeErr(w, 413, "receipt_too_large")
		return
	}
	// Trust the bytes, not the client's Content-Type.
	ctype := http.DetectContentType(body)
	ext, ok := receiptTypes[ctype]
	if !ok || len(body) < 100 {
		writeErr(w, 415, "not_an_image")
		return
	}
	if err := os.MkdirAll(a.receiptDir(), 0o700); err != nil {
		internal(w, err)
		return
	}
	name := fmt.Sprintf("u%d-%d-%s%s", u.ID, a.now().UnixNano(), randomCode(), ext)
	if err := os.WriteFile(filepath.Join(a.receiptDir(), name), body, 0o600); err != nil {
		internal(w, err)
		return
	}
	p, err := a.store.CreatePayment(u.ID, plan, amount, promoCode, bonus, name, ctype, a.now())
	if err != nil {
		internal(w, err)
		return
	}
	go a.notifyAdmin(p)
	writeJSON(w, 200, map[string]any{"payment": p})
}

func (a *App) notifyDecision(u User, p Payment) {
	var body string
	if p.Status == statusApproved {
		body = fmt.Sprintf("To'lovingiz tasdiqlandi. Obuna %s gacha faol.\r\nВаш платёж подтверждён. Подписка активна до %s.\r\n",
			u.ExpiresAt.Format("02.01.2006"), u.ExpiresAt.Format("02.01.2006"))
	} else {
		body = "To'lovingiz tasdiqlanmadi. / Платёж не подтверждён.\r\n"
		if p.Note != "" {
			body += "\r\nSabab / Причина: " + p.Note + "\r\n"
		}
	}
	if err := a.mailer.Send(u.Email, "Tulpor VPN: to'lov / платёж", body); err != nil {
		logf("notify %s: %v", u.Email, err)
	}
}

func (a *App) notifyAdmin(p Payment) {
	to := a.settings().notifyEmail()
	if to == "" {
		return
	}
	body := fmt.Sprintf("Yangi to'lov cheki: %s, %d kun, %d %s.\r\nAdmin panelda tekshiring.\r\n", p.Email, p.Days, p.Amount, a.settings().payment().Currency)
	if err := a.mailer.Send(to, "Tulpor VPN: yangi to'lov", body); err != nil {
		logf("notify admin: %v", err)
	}
}
