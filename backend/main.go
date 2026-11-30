// Command tulpor-backend serves the Tulpor VPN account API and admin panel.
//
// It runs next to Xray on the VPN server: users log in with an emailed code, get a
// personal vless:// link, and their UUID is added to / removed from Xray through its
// API as their access starts and ends. See README.md for setup.
package main

import (
	"context"
	"crypto/tls"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"
)

func main() {
	printPin := flag.Bool("print-pin", false, "print the TLS public key pin for the app and exit")
	flag.Parse()

	cfg, err := loadConfig()
	if err != nil {
		log.Fatal(err)
	}
	server, err := readServerInfo(cfg.ServerEnv)
	if err != nil {
		log.Fatalf("server info: %v", err)
	}
	if err := os.MkdirAll(cfg.DataDir, 0o700); err != nil {
		log.Fatal(err)
	}
	cert, pin, err := loadOrCreateCert(cfg.DataDir, server.IP)
	if err != nil {
		log.Fatalf("tls: %v", err)
	}
	if *printPin {
		fmt.Println(pin)
		return
	}

	store, err := openStore(filepath.Join(cfg.DataDir, "tulpor.db"))
	if err != nil {
		log.Fatalf("database: %v", err)
	}
	defer store.Close()

	flow := ""
	if server.Mode == "tcp" {
		flow = "xtls-rprx-vision"
	}
	xr, err := dialXray(cfg.XrayAPI, cfg.XrayInbound, flow)
	if err != nil {
		log.Fatalf("xray api: %v", err)
	}
	defer xr.Close()

	var mailer Mailer = logMailer{}
	if cfg.SMTP.Host != "" {
		mailer = smtpMailer{cfg.SMTP}
	} else {
		log.Printf("WARNING: TULPOR_SMTP_HOST not set, login codes are printed to this log")
	}

	app := &App{cfg: cfg, store: store, xray: xr, mailer: mailer, server: server, now: time.Now, limit: newIPLimiter(10, time.Hour)}

	if err := app.loadSettings(); err != nil {
		log.Fatalf("settings: %v", err)
	}

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	go app.SyncLoop(ctx, time.Minute)
	go app.ReminderLoop(ctx, 30*time.Minute)
	app.servePublic(ctx)

	srv := &http.Server{
		Addr:              cfg.Listen,
		Handler:           app.routes(),
		TLSConfig:         &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       30 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       2 * time.Minute,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdown)
	}()
	log.Printf("Tulpor backend on https://%s%s  pin=%s  trial=%dd", server.IP, cfg.Listen, pin, cfg.TrialDays)
	if err := srv.ListenAndServeTLS("", ""); err != nil && err != http.ErrServerClosed {
		log.Fatal(err)
	}
}
