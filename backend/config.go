package main

import (
	"bufio"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

// Config is read from environment variables (see backend/README.md).
type Config struct {
	Listen        string        // HTTPS listen address, e.g. ":8443"
	DataDir       string        // database, TLS certificate
	AdminPassword string        // HTTP basic auth for /admin
	TrialDays     int           // access granted to new users
	XrayAPI       string        // Xray gRPC API, e.g. "127.0.0.1:10085"
	XrayInbound   string        // tag of the VLESS inbound
	ServerEnv     string        // tulpor.env written by server/install.sh
	SMTP          SMTPConfig    // email for login codes; empty Host = print codes to the log
	CodeTTL       time.Duration // login code lifetime
	AdminEmail    string        // optional: notified about new payment receipts
	Payment       PaymentConfig
	AppPackage    string // expected package of uploaded APKs (default uz.tulpor.vpn)
	PublicListen  string // plain-HTTP download page, e.g. ":80"; empty disables it
	Support       string // Telegram username for support
	DeviceLimit   int    // devices per account
	ReferralDays  int    // bonus for inviter and friend when the friend first pays
}

type SMTPConfig struct {
	Host, Port, User, Pass, From string
}

func loadConfig() (Config, error) {
	c := Config{
		Listen:        env("TULPOR_LISTEN", ":8443"),
		DataDir:       env("TULPOR_DATA", "/var/lib/tulpor"),
		AdminPassword: os.Getenv("TULPOR_ADMIN_PASSWORD"),
		XrayAPI:       env("TULPOR_XRAY_API", "127.0.0.1:10085"),
		XrayInbound:   env("TULPOR_XRAY_INBOUND", "vless-in"),
		ServerEnv:     env("TULPOR_SERVER_ENV", "/usr/local/etc/xray/tulpor.env"),
		CodeTTL:       10 * time.Minute,
		SMTP: SMTPConfig{
			Host: os.Getenv("TULPOR_SMTP_HOST"),
			Port: env("TULPOR_SMTP_PORT", "587"),
			User: os.Getenv("TULPOR_SMTP_USER"),
			Pass: os.Getenv("TULPOR_SMTP_PASS"),
			From: os.Getenv("TULPOR_SMTP_FROM"),
		},
	}
	c.AdminEmail = os.Getenv("TULPOR_ADMIN_EMAIL")
	c.Payment = PaymentConfig{
		Card:     strings.TrimSpace(os.Getenv("TULPOR_PAY_CARD")),
		Holder:   strings.TrimSpace(os.Getenv("TULPOR_PAY_HOLDER")),
		Currency: env("TULPOR_PAY_CURRENCY", "so'm"),
	}
	plans, err := parsePlans(env("TULPOR_PLANS", "30:25000,365:180000"))
	if err != nil {
		return c, fmt.Errorf("TULPOR_PLANS: %w", err)
	}
	c.Payment.Plans = plans
	days, err := strconv.Atoi(env("TULPOR_TRIAL_DAYS", "0"))
	if err != nil || days < 0 {
		return c, fmt.Errorf("TULPOR_TRIAL_DAYS must be a non-negative number")
	}
	c.TrialDays = days
	c.PublicListen = env("TULPOR_PUBLIC_LISTEN", ":80")
	if c.PublicListen == "off" {
		c.PublicListen = ""
	}
	c.Support = normSupport(os.Getenv("TULPOR_SUPPORT"))
	c.DeviceLimit, _ = strconv.Atoi(env("TULPOR_DEVICE_LIMIT", "3"))
	if c.DeviceLimit < 1 || c.DeviceLimit > 20 {
		c.DeviceLimit = 3
	}
	c.ReferralDays, _ = strconv.Atoi(env("TULPOR_REFERRAL_DAYS", "7"))
	if c.ReferralDays < 0 || c.ReferralDays > 365 {
		c.ReferralDays = 7
	}
	if len(c.AdminPassword) < 10 {
		return c, fmt.Errorf("TULPOR_ADMIN_PASSWORD must be at least 10 characters")
	}
	return c, nil
}

func env(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

// ServerInfo is the public part of the VPN server written by install.sh (tulpor.env).
type ServerInfo struct {
	Name, IP, Port, SNI, PublicKey, ShortID, Mode, XPath string
}

func readServerInfo(path string) (ServerInfo, error) {
	f, err := os.Open(path)
	if err != nil {
		return ServerInfo{}, err
	}
	defer f.Close()
	kv := map[string]string{}
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		k, v, ok := strings.Cut(line, "=")
		if !ok || strings.HasPrefix(line, "#") {
			continue
		}
		kv[k] = strings.Trim(v, `"`)
	}
	s := ServerInfo{
		Name: kv["NAME"], IP: kv["SERVER_IP"], Port: kv["PORT"], SNI: kv["SNI"],
		PublicKey: kv["PUBLIC_KEY"], ShortID: kv["SHORT_ID"], Mode: kv["MODE"], XPath: kv["XPATH"],
	}
	if s.Mode == "" {
		s.Mode = "tcp"
	}
	if s.IP == "" || s.Port == "" || s.PublicKey == "" {
		return s, fmt.Errorf("%s is missing SERVER_IP/PORT/PUBLIC_KEY", path)
	}
	return s, sc.Err()
}
