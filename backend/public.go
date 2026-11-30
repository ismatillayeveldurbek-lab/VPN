package main

import (
	"bytes"
	"context"
	_ "embed"
	"html/template"
	"log"
	"net/http"
	"strconv"
	"time"
)

//go:embed landing.html
var landingHTML string

//go:embed logo.png
var logoPNG []byte

var landingTmpl = template.Must(template.New("landing").Funcs(template.FuncMap{
	"money": func(n int) string {
		s := []byte{}
		str := []byte(strconv.Itoa(n))
		for i, c := range str {
			if i > 0 && (len(str)-i)%3 == 0 {
				s = append(s, ' ')
			}
			s = append(s, c)
		}
		return string(s)
	},
	"mb": func(n int64) string { return trimFloat(float64(n) / 1048576) },
}).Parse(landingHTML))

func trimFloat(f float64) string {
	n := int(f*10 + 0.5)
	return strconv.Itoa(n/10) + "." + strconv.Itoa(n%10)
}

// publicRoutes: the download page (also served over plain HTTP on port 80, see servePublic).
func (a *App) publicRoutes(mux *http.ServeMux) {
	mux.HandleFunc("GET /{$}", a.handleLanding)
	mux.HandleFunc("GET /tulpor.apk", a.serveAPK)
	mux.HandleFunc("GET /logo.png", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "image/png")
		w.Header().Set("Cache-Control", "public, max-age=86400")
		_, _ = w.Write(logoPNG)
	})
}

func (a *App) handleLanding(w http.ResponseWriter, _ *http.Request) {
	pc := a.settings().payment()
	rel, _ := a.currentRelease()
	type planView struct {
		Days, Price, Months, PerMonth int
	}
	var plans []planView
	for _, p := range pc.Plans {
		m := (p.Days + 15) / 30
		if m < 1 {
			m = 1
		}
		plans = append(plans, planView{Days: p.Days, Price: p.Price, Months: m, PerMonth: p.Price / m})
	}
	var buf bytes.Buffer
	err := landingTmpl.Execute(&buf, map[string]any{
		"Release": rel, "Plans": plans, "Currency": pc.Currency,
		"Support": a.settings().supportName(), "Devices": a.settings().devices(), "Year": a.now().Year(),
	})
	if err != nil {
		internal(w, err)
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Content-Security-Policy", "default-src 'self'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src 'self'")
	w.Header().Set("Cache-Control", "no-cache")
	_, _ = w.Write(buf.Bytes())
}

// servePublic serves only the download page and APK over plain HTTP (e.g. :80), so the
// link works in any browser without the self-signed certificate warning.
func (a *App) servePublic(ctx context.Context) {
	if a.cfg.PublicListen == "" {
		return
	}
	mux := http.NewServeMux()
	a.publicRoutes(mux)
	srv := &http.Server{Addr: a.cfg.PublicListen, Handler: securityHeaders(mux), ReadHeaderTimeout: 10 * time.Second, IdleTimeout: time.Minute}
	go func() {
		<-ctx.Done()
		_ = srv.Close()
	}()
	go func() {
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Printf("download page on %s not started: %v", a.cfg.PublicListen, err)
		}
	}()
}
