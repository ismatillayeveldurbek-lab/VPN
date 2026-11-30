package main

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"errors"
	"fmt"
	"log"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// Session is one signed-in device. Every device gets its own VLESS UUID, so the
// number of devices per account can be limited and a removed device loses access.
type Session struct {
	ID        int64     `json:"id"`
	UserID    int64     `json:"-"`
	UUID      string    `json:"-"`
	Device    string    `json:"name"`
	CreatedAt time.Time `json:"createdAt"`
	LastSeen  time.Time `json:"lastSeen"`
}

// xrayEmail is how a device is named in Xray, so it can be removed without the UUID.
func (s Session) xrayEmail() string { return "s" + s.UUID + "@tulpor" }

// addColumn adds a column if the table does not have it yet (simple forward migrations).
func (s *Store) addColumn(table, column, def string) error {
	rows, err := s.db.Query(`SELECT name FROM pragma_table_info(?)`, table)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var name string
		if err := rows.Scan(&name); err != nil {
			return err
		}
		if name == column {
			return nil
		}
	}
	rows.Close()
	_, err = s.db.Exec(fmt.Sprintf(`ALTER TABLE %s ADD COLUMN %s %s`, table, column, def))
	return err
}

func (s *Store) migrateSessions() error {
	for _, c := range [][2]string{
		{"uuid", "TEXT NOT NULL DEFAULT ''"},
		{"device", "TEXT NOT NULL DEFAULT ''"},
		{"last_seen", "INTEGER NOT NULL DEFAULT 0"},
	} {
		if err := s.addColumn("sessions", c[0], c[1]); err != nil {
			return err
		}
	}
	// Sessions from before per-device keys: the oldest one keeps the account's old UUID
	// (that phone keeps working without an update), others get a new one.
	rows, err := s.db.Query(`SELECT s.rowid, s.user_id, u.uuid FROM sessions s JOIN users u ON u.id = s.user_id
		WHERE s.uuid = '' ORDER BY s.created_at`)
	if err != nil {
		return err
	}
	type pending struct {
		id, user int64
		uuid     string
	}
	var todo []pending
	for rows.Next() {
		var p pending
		if err := rows.Scan(&p.id, &p.user, &p.uuid); err != nil {
			rows.Close()
			return err
		}
		todo = append(todo, p)
	}
	rows.Close()
	used := map[int64]bool{}
	for _, p := range todo {
		id := newUUID()
		if !used[p.user] {
			var n int
			_ = s.db.QueryRow(`SELECT COUNT(*) FROM sessions WHERE uuid = ?`, p.uuid).Scan(&n)
			if n == 0 {
				id = p.uuid
			}
			used[p.user] = true
		}
		if _, err := s.db.Exec(`UPDATE sessions SET uuid = ? WHERE rowid = ?`, id, p.id); err != nil {
			return err
		}
	}
	return nil
}

const sessionCols = `s.rowid, s.user_id, s.uuid, s.device, s.created_at, s.last_seen`

func scanSession(r interface{ Scan(...any) error }) (Session, error) {
	var x Session
	var created, seen int64
	if err := r.Scan(&x.ID, &x.UserID, &x.UUID, &x.Device, &created, &seen); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return x, ErrNotFound
		}
		return x, err
	}
	x.CreatedAt = time.Unix(created, 0)
	if seen == 0 {
		seen = created
	}
	x.LastSeen = time.Unix(seen, 0)
	return x, nil
}

func cleanDevice(name string) string {
	name = strings.Join(strings.Fields(name), " ")
	if len(name) > 60 {
		name = name[:60]
	}
	return name
}

// NewSession signs a device in and returns its token and session.
func (s *Store) NewSession(userID int64, device string, now time.Time) (string, Session, error) {
	var b [32]byte
	if _, err := rand.Read(b[:]); err != nil {
		return "", Session{}, err
	}
	token := hex.EncodeToString(b[:])
	res, err := s.db.Exec(`INSERT INTO sessions (token_hash, user_id, created_at, uuid, device, last_seen) VALUES (?, ?, ?, ?, ?, ?)`,
		hashHex(token), userID, now.Unix(), newUUID(), cleanDevice(device), now.Unix())
	if err != nil {
		return "", Session{}, err
	}
	id, _ := res.LastInsertId()
	sess, err := scanSession(s.db.QueryRow(`SELECT `+sessionCols+` FROM sessions s WHERE s.rowid = ?`, id))
	return token, sess, err
}

// SessionUser returns the user and device for a token.
func (s *Store) SessionUser(token string) (User, Session, error) {
	row := s.db.QueryRow(`SELECT `+sessionCols+` FROM sessions s WHERE s.token_hash = ?`, hashHex(token))
	sess, err := scanSession(row)
	if err != nil {
		return User{}, sess, err
	}
	u, err := s.UserByID(sess.UserID)
	return u, sess, err
}

func (s *Store) TouchSession(id int64, now time.Time) {
	_, _ = s.db.Exec(`UPDATE sessions SET last_seen = ? WHERE rowid = ?`, now.Unix(), id)
}

func (s *Store) Sessions(userID int64) ([]Session, error) {
	q := `SELECT ` + sessionCols + ` FROM sessions s`
	var args []any
	if userID > 0 {
		q += ` WHERE s.user_id = ?`
		args = append(args, userID)
	}
	rows, err := s.db.Query(q+` ORDER BY s.created_at`, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Session
	for rows.Next() {
		x, err := scanSession(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, x)
	}
	return out, rows.Err()
}

func (s *Store) DeleteSessionByID(id int64) error {
	_, err := s.db.Exec(`DELETE FROM sessions WHERE rowid = ?`, id)
	return err
}

// DeleteSession signs out the token's device and returns it (to revoke its key).
func (s *Store) DeleteSession(token string) (Session, error) {
	sess, err := scanSession(s.db.QueryRow(`SELECT `+sessionCols+` FROM sessions s WHERE s.token_hash = ?`, hashHex(token)))
	if err != nil {
		return sess, err
	}
	return sess, s.DeleteSessionByID(sess.ID)
}

// --- Xray sync ------------------------------------------------------------------------

// applyUser makes Xray match the user's state: every device key present while the
// subscription is active, absent otherwise.
func (a *App) applyUser(ctx context.Context, u User) error {
	sessions, err := a.store.Sessions(u.ID)
	if err != nil {
		return err
	}
	var firstErr error
	active := u.Active(a.now())
	for _, s := range sessions {
		var err error
		if active {
			err = a.xray.AddKey(ctx, s.xrayEmail(), s.UUID)
		} else {
			err = a.xray.RemoveKey(ctx, s.xrayEmail())
		}
		if err != nil && firstErr == nil {
			firstErr = err
		}
	}
	return firstErr
}

// revoke removes devices' keys from Xray (sign-out, device removed, account deleted).
func (a *App) revoke(ctx context.Context, sessions ...Session) {
	for _, s := range sessions {
		if err := a.xray.RemoveKey(ctx, s.xrayEmail()); err != nil {
			logf("xray remove device %d (sync will retry): %v", s.ID, err)
		}
	}
}

// enforceDeviceLimit signs out the least recently used devices beyond the limit.
func (a *App) enforceDeviceLimit(ctx context.Context, userID int64) {
	limit := a.settings().devices()
	sessions, err := a.store.Sessions(userID)
	if err != nil || len(sessions) <= limit {
		return
	}
	// Oldest activity first.
	for i := 0; i < len(sessions); i++ {
		for j := i + 1; j < len(sessions); j++ {
			if sessions[j].LastSeen.Before(sessions[i].LastSeen) {
				sessions[i], sessions[j] = sessions[j], sessions[i]
			}
		}
	}
	for _, s := range sessions[:len(sessions)-limit] {
		if err := a.store.DeleteSessionByID(s.ID); err == nil {
			a.revoke(ctx, s)
			log.Printf("device limit: signed out %q of user %d", s.Device, userID)
		}
	}
}

// Sync makes Xray hold exactly the keys of active users' devices. Runs at start-up
// (Xray forgets API-added users when it restarts) and every minute, which is also what
// revokes access when a plan expires.
func (a *App) Sync(ctx context.Context) error {
	users, err := a.store.Users("")
	if err != nil {
		return err
	}
	now := a.now()
	activeUser := map[int64]bool{}
	for _, u := range users {
		activeUser[u.ID] = u.Active(now)
	}
	sessions, err := a.store.Sessions(0)
	if err != nil {
		return err
	}
	want := map[string]string{}
	for _, s := range sessions {
		if activeUser[s.UserID] {
			want[s.xrayEmail()] = s.UUID
		}
	}
	var firstErr error
	note := func(err error) {
		if err != nil && firstErr == nil {
			firstErr = err
		}
	}
	have, err := a.xray.Emails(ctx)
	if err == nil {
		for email := range have {
			if _, ok := want[email]; !ok && strings.HasSuffix(email, "@tulpor") {
				note(a.xray.RemoveKey(ctx, email))
			}
		}
	}
	for email, id := range want {
		if err == nil && have[email] {
			continue
		}
		note(a.xray.AddKey(ctx, email, id))
	}
	return firstErr
}

func (a *App) SyncLoop(ctx context.Context, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		if err := a.Sync(ctx); err != nil {
			log.Printf("xray sync: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}

// --- HTTP ----------------------------------------------------------------------------

func (a *App) deviceRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /api/devices", a.authS(func(w http.ResponseWriter, _ *http.Request, u User, cur Session) {
		sessions, err := a.store.Sessions(u.ID)
		if err != nil {
			internal(w, err)
			return
		}
		out := make([]map[string]any, 0, len(sessions))
		for i := len(sessions) - 1; i >= 0; i-- {
			s := sessions[i]
			out = append(out, map[string]any{"id": s.ID, "name": s.Device, "createdAt": s.CreatedAt.UTC().Format(time.RFC3339),
				"lastSeen": s.LastSeen.UTC().Format(time.RFC3339), "current": s.ID == cur.ID})
		}
		writeJSON(w, 200, map[string]any{"devices": out, "limit": a.settings().devices()})
	}))
	mux.HandleFunc("DELETE /api/devices/{id}", a.authS(func(w http.ResponseWriter, r *http.Request, u User, _ Session) {
		id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
		if err != nil {
			writeErr(w, 400, "bad_id")
			return
		}
		sessions, err := a.store.Sessions(u.ID)
		if err != nil {
			internal(w, err)
			return
		}
		for _, s := range sessions {
			if s.ID == id {
				if err := a.store.DeleteSessionByID(id); err != nil {
					internal(w, err)
					return
				}
				a.revoke(r.Context(), s)
				writeJSON(w, 200, map[string]any{"ok": true})
				return
			}
		}
		writeErr(w, 404, "not_found")
	}))
}
