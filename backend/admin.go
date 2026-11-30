package main

import (
	"crypto/subtle"
	_ "embed"
	"errors"
	"net/http"
	"strconv"
	"time"
)

//go:embed admin.html
var adminHTML []byte

func (a *App) adminRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /admin", a.admin(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'")
		_, _ = w.Write(adminHTML)
	}))
	mux.HandleFunc("GET /admin/api/users", a.admin(func(w http.ResponseWriter, r *http.Request) {
		users, err := a.store.Users(r.URL.Query().Get("q"))
		if err != nil {
			internal(w, err)
			return
		}
		now := a.now()
		devices := map[int64]int{}
		if sessions, err := a.store.Sessions(0); err == nil {
			for _, s := range sessions {
				devices[s.UserID]++
			}
		}
		out := make([]map[string]any, 0, len(users))
		for _, u := range users {
			out = append(out, map[string]any{"user": u, "active": u.Active(now), "devices": devices[u.ID]})
		}
		writeJSON(w, 200, map[string]any{"users": out, "now": now.UTC().Format(time.RFC3339)})
	}))
	mux.HandleFunc("POST /admin/api/users", a.admin(func(w http.ResponseWriter, r *http.Request) {
		var in struct {
			Email string
			Days  int
		}
		if !readJSON(w, r, &in) {
			return
		}
		if !emailRe.MatchString(normEmail(in.Email)) || in.Days < 0 || in.Days > 3650 {
			writeErr(w, 400, "invalid_input")
			return
		}
		u, _, err := a.store.UpsertUser(in.Email, in.Days, a.now())
		a.respondUser(w, r, u, err)
	}))
	mux.HandleFunc("POST /admin/api/users/{id}/extend", a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
		var in struct{ Days int }
		if !readJSON(w, r, &in) {
			return
		}
		if in.Days < -3650 || in.Days > 3650 || in.Days == 0 {
			writeErr(w, 400, "invalid_days")
			return
		}
		u, err := a.store.ExtendUser(id, in.Days, a.now())
		a.respondUser(w, r, u, err)
	}))
	mux.HandleFunc("POST /admin/api/users/{id}/expire", a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
		u, err := a.store.SetExpiry(id, a.now())
		a.respondUser(w, r, u, err)
	}))
	mux.HandleFunc("POST /admin/api/users/{id}/block", a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
		var in struct{ Blocked bool }
		if !readJSON(w, r, &in) {
			return
		}
		if in.Blocked {
			// Blocking signs every device out; take their keys out of Xray too.
			if sessions, err := a.store.Sessions(id); err == nil {
				a.revoke(r.Context(), sessions...)
			}
		}
		u, err := a.store.SetBlocked(id, in.Blocked)
		a.respondUser(w, r, u, err)
	}))
	mux.HandleFunc("POST /admin/api/users/{id}/note", a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
		var in struct{ Note string }
		if !readJSON(w, r, &in) {
			return
		}
		if len(in.Note) > 500 {
			writeErr(w, 400, "note_too_long")
			return
		}
		u, err := a.store.SetNote(id, in.Note)
		a.respondUser(w, r, u, err)
	}))
	mux.HandleFunc("DELETE /admin/api/users/{id}", a.adminUser(func(w http.ResponseWriter, r *http.Request, id int64) {
		if sessions, err := a.store.Sessions(id); err == nil {
			a.revoke(r.Context(), sessions...)
		}
		if err := a.store.DeleteUser(id); err != nil {
			internal(w, err)
			return
		}
		writeJSON(w, 200, map[string]any{"ok": true})
	}))
}

// respondUser pushes the user's new state to Xray and returns it.
func (a *App) respondUser(w http.ResponseWriter, r *http.Request, u User, err error) {
	if errors.Is(err, ErrNotFound) {
		writeErr(w, 404, "not_found")
		return
	}
	if err != nil {
		internal(w, err)
		return
	}
	// The change is saved; if Xray is briefly unreachable, the periodic sync applies it
	// within a minute, so report success instead of an error the admin can't act on.
	synced := true
	if err := a.applyUser(r.Context(), u); err != nil {
		logf("xray apply for user %d (will retry in sync): %v", u.ID, err)
		synced = false
	}
	writeJSON(w, 200, map[string]any{"user": u, "active": u.Active(a.now()), "xraySynced": synced})
}

// admin allows the web panel (HTTP Basic with the admin password) or the app, when the
// signed-in user's email is the configured admin email.
func (a *App) admin(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if _, pass, ok := r.BasicAuth(); ok && subtle.ConstantTimeCompare([]byte(pass), []byte(a.cfg.AdminPassword)) == 1 {
			next(w, r)
			return
		}
		if t := bearer(r); t != "" {
			if u, _, err := a.store.SessionUser(t); err == nil && a.isAdmin(u) {
				next(w, r)
				return
			}
			writeErr(w, 403, "forbidden")
			return
		}
		w.Header().Set("WWW-Authenticate", `Basic realm="Tulpor admin", charset="UTF-8"`)
		writeErr(w, 401, "unauthorized")
	}
}

func (a *App) isAdmin(u User) bool {
	admin := a.settings().notifyEmail()
	return admin != "" && !u.Blocked && normEmail(u.Email) == admin
}

func (a *App) adminUser(next func(http.ResponseWriter, *http.Request, int64)) http.HandlerFunc {
	return a.admin(func(w http.ResponseWriter, r *http.Request) {
		id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
		if err != nil {
			writeErr(w, 400, "bad_id")
			return
		}
		next(w, r, id)
	})
}
