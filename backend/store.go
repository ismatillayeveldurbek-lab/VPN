package main

import (
	"crypto/rand"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

type User struct {
	ID        int64     `json:"id"`
	Email     string    `json:"email"`
	UUID      string    `json:"uuid"`
	CreatedAt time.Time `json:"createdAt"`
	ExpiresAt time.Time `json:"expiresAt"`
	Blocked   bool      `json:"blocked"`
	LastSeen  time.Time `json:"lastSeen"`
	Note      string    `json:"note"`
}

// Active reports whether the user may use the VPN right now.
func (u User) Active(now time.Time) bool { return !u.Blocked && now.Before(u.ExpiresAt) }

type Store struct{ db *sql.DB }

var ErrNotFound = errors.New("not found")

func openStore(path string) (*Store, error) {
	db, err := sql.Open("sqlite", "file:"+path+"?_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)&_pragma=foreign_keys(1)")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1) // SQLite: one writer; keeps things simple and safe
	_, err = db.Exec(`
CREATE TABLE IF NOT EXISTS users (
  id INTEGER PRIMARY KEY,
  email TEXT NOT NULL UNIQUE,
  uuid TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  blocked INTEGER NOT NULL DEFAULT 0,
  last_seen INTEGER NOT NULL DEFAULT 0,
  note TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS login_codes (
  email TEXT PRIMARY KEY,
  code_hash TEXT NOT NULL,
  expires_at INTEGER NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0,
  sent_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS sessions (
  token_hash TEXT PRIMARY KEY,
  user_id INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  created_at INTEGER NOT NULL
);`)
	if err != nil {
		return nil, err
	}
	s := &Store{db: db}
	if err := s.migratePayments(); err != nil {
		return nil, err
	}
	if err := s.migrateSettings(); err != nil {
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error { return s.db.Close() }

func normEmail(e string) string { return strings.ToLower(strings.TrimSpace(e)) }

func hashHex(v string) string {
	h := sha256.Sum256([]byte(v))
	return hex.EncodeToString(h[:])
}

func newUUID() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	h := hex.EncodeToString(b[:])
	return h[0:8] + "-" + h[8:12] + "-" + h[12:16] + "-" + h[16:20] + "-" + h[20:32]
}

const userCols = `id, email, uuid, created_at, expires_at, blocked, last_seen, note`

func scanUser(r interface{ Scan(...any) error }) (User, error) {
	var u User
	var created, expires, seen int64
	var blocked int
	if err := r.Scan(&u.ID, &u.Email, &u.UUID, &created, &expires, &blocked, &seen, &u.Note); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return u, ErrNotFound
		}
		return u, err
	}
	u.CreatedAt, u.ExpiresAt, u.Blocked = time.Unix(created, 0), time.Unix(expires, 0), blocked != 0
	if seen > 0 {
		u.LastSeen = time.Unix(seen, 0)
	}
	return u, nil
}

// UpsertUser returns the user for email, creating it with trialDays of access if new.
func (s *Store) UpsertUser(email string, trialDays int, now time.Time) (User, bool, error) {
	email = normEmail(email)
	u, err := scanUser(s.db.QueryRow(`SELECT `+userCols+` FROM users WHERE email = ?`, email))
	if err == nil {
		return u, false, nil
	}
	if !errors.Is(err, ErrNotFound) {
		return u, false, err
	}
	expires := now.Add(time.Duration(trialDays) * 24 * time.Hour)
	res, err := s.db.Exec(`INSERT INTO users (email, uuid, created_at, expires_at) VALUES (?, ?, ?, ?)`,
		email, newUUID(), now.Unix(), expires.Unix())
	if err != nil {
		return u, false, err
	}
	id, _ := res.LastInsertId()
	u, err = s.UserByID(id)
	return u, true, err
}

func (s *Store) UserByID(id int64) (User, error) {
	return scanUser(s.db.QueryRow(`SELECT `+userCols+` FROM users WHERE id = ?`, id))
}

func (s *Store) Users(query string) ([]User, error) {
	rows, err := s.db.Query(`SELECT `+userCols+` FROM users WHERE email LIKE ? ORDER BY created_at DESC`, "%"+normEmail(query)+"%")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []User
	for rows.Next() {
		u, err := scanUser(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, u)
	}
	return out, rows.Err()
}

// ExtendUser adds days of access, counting from now if access already ended.
func (s *Store) ExtendUser(id int64, days int, now time.Time) (User, error) {
	u, err := s.UserByID(id)
	if err != nil {
		return u, err
	}
	base := u.ExpiresAt
	if base.Before(now) {
		base = now
	}
	_, err = s.db.Exec(`UPDATE users SET expires_at = ? WHERE id = ?`, base.Add(time.Duration(days)*24*time.Hour).Unix(), id)
	if err != nil {
		return u, err
	}
	return s.UserByID(id)
}

func (s *Store) SetExpiry(id int64, t time.Time) (User, error) {
	if _, err := s.db.Exec(`UPDATE users SET expires_at = ? WHERE id = ?`, t.Unix(), id); err != nil {
		return User{}, err
	}
	return s.UserByID(id)
}

func (s *Store) SetBlocked(id int64, blocked bool) (User, error) {
	b := 0
	if blocked {
		b = 1
	}
	if _, err := s.db.Exec(`UPDATE users SET blocked = ? WHERE id = ?`, b, id); err != nil {
		return User{}, err
	}
	if blocked {
		_, _ = s.db.Exec(`DELETE FROM sessions WHERE user_id = ?`, id)
	}
	return s.UserByID(id)
}

func (s *Store) SetNote(id int64, note string) (User, error) {
	if _, err := s.db.Exec(`UPDATE users SET note = ? WHERE id = ?`, note, id); err != nil {
		return User{}, err
	}
	return s.UserByID(id)
}

func (s *Store) DeleteUser(id int64) error {
	_, err := s.db.Exec(`DELETE FROM users WHERE id = ?`, id)
	return err
}

func (s *Store) Touch(id int64, now time.Time) {
	_, _ = s.db.Exec(`UPDATE users SET last_seen = ? WHERE id = ?`, now.Unix(), id)
}

// --- login codes ------------------------------------------------------------------

// SaveCode stores a new code for email unless one was sent less than minGap ago.
func (s *Store) SaveCode(email, code string, ttl, minGap time.Duration, now time.Time) error {
	email = normEmail(email)
	var sent int64
	err := s.db.QueryRow(`SELECT sent_at FROM login_codes WHERE email = ?`, email).Scan(&sent)
	if err == nil && now.Sub(time.Unix(sent, 0)) < minGap {
		return errTooSoon
	}
	_, err = s.db.Exec(`INSERT INTO login_codes (email, code_hash, expires_at, attempts, sent_at) VALUES (?, ?, ?, 0, ?)
		ON CONFLICT(email) DO UPDATE SET code_hash = excluded.code_hash, expires_at = excluded.expires_at, attempts = 0, sent_at = excluded.sent_at`,
		email, hashHex(email+":"+code), now.Add(ttl).Unix(), now.Unix())
	return err
}

var (
	errTooSoon      = errors.New("code requested too recently")
	errBadCode      = errors.New("invalid or expired code")
	errTooManyTries = errors.New("too many attempts")
)

const maxCodeAttempts = 5

// CheckCode verifies and consumes a login code.
func (s *Store) CheckCode(email, code string, now time.Time) error {
	email = normEmail(email)
	var hash string
	var expires int64
	var attempts int
	err := s.db.QueryRow(`SELECT code_hash, expires_at, attempts FROM login_codes WHERE email = ?`, email).Scan(&hash, &expires, &attempts)
	if errors.Is(err, sql.ErrNoRows) {
		return errBadCode
	}
	if err != nil {
		return err
	}
	if attempts >= maxCodeAttempts {
		return errTooManyTries
	}
	if now.Unix() > expires || hashHex(email+":"+strings.TrimSpace(code)) != hash {
		_, _ = s.db.Exec(`UPDATE login_codes SET attempts = attempts + 1 WHERE email = ?`, email)
		return errBadCode
	}
	_, err = s.db.Exec(`DELETE FROM login_codes WHERE email = ?`, email)
	return err
}

// --- sessions ---------------------------------------------------------------------

func (s *Store) NewSession(userID int64, now time.Time) (string, error) {
	var b [32]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", err
	}
	token := hex.EncodeToString(b[:])
	_, err := s.db.Exec(`INSERT INTO sessions (token_hash, user_id, created_at) VALUES (?, ?, ?)`, hashHex(token), userID, now.Unix())
	return token, err
}

func (s *Store) SessionUser(token string) (User, error) {
	return scanUser(s.db.QueryRow(`SELECT u.id, u.email, u.uuid, u.created_at, u.expires_at, u.blocked, u.last_seen, u.note
		FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?`, hashHex(token)))
}

func (s *Store) DeleteSession(token string) error {
	_, err := s.db.Exec(`DELETE FROM sessions WHERE token_hash = ?`, hashHex(token))
	return err
}
