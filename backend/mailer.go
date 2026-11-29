package main

import (
	"crypto/tls"
	"fmt"
	"log"
	"net"
	"net/smtp"
	"strings"
	"time"
)

type Mailer interface {
	SendCode(to, code string) error
	Send(to, subject, body string) error
}

func logf(format string, args ...any) { log.Printf(format, args...) }

// logMailer prints codes to the log. Used when no SMTP server is configured (testing).
type logMailer struct{}

func (logMailer) SendCode(to, code string) error {
	log.Printf("LOGIN CODE for %s: %s (SMTP not configured)", to, code)
	return nil
}

func (logMailer) Send(to, subject, _ string) error {
	log.Printf("EMAIL to %s: %s (SMTP not configured)", to, subject)
	return nil
}

type smtpMailer struct{ c SMTPConfig }

func (m smtpMailer) SendCode(to, code string) error {
	subject := "Tulpor VPN: kirish kodi / код входа"
	body := fmt.Sprintf("Tulpor VPN\r\n\r\nKirish kodingiz: %s\r\nВаш код входа: %s\r\n\r\nKod 10 daqiqa amal qiladi. / Код действует 10 минут.\r\n", code, code)
	return m.Send(to, subject, body)
}

func (m smtpMailer) Send(to, subject, body string) error {
	msg := strings.Join([]string{
		"From: Tulpor VPN <" + m.c.From + ">",
		"To: " + to,
		"Subject: " + mimeHeader(subject),
		"MIME-Version: 1.0",
		"Content-Type: text/plain; charset=UTF-8",
		"Date: " + time.Now().Format(time.RFC1123Z),
		"", body,
	}, "\r\n")
	addr := net.JoinHostPort(m.c.Host, m.c.Port)
	auth := smtp.PlainAuth("", m.c.User, m.c.Pass, m.c.Host)
	if m.c.Port == "465" {
		return sendImplicitTLS(addr, m.c.Host, auth, m.c.From, to, []byte(msg))
	}
	return smtp.SendMail(addr, auth, m.c.From, []string{to}, []byte(msg))
}

func sendImplicitTLS(addr, host string, auth smtp.Auth, from, to string, msg []byte) error {
	conn, err := tls.Dial("tcp", addr, &tls.Config{ServerName: host})
	if err != nil {
		return err
	}
	c, err := smtp.NewClient(conn, host)
	if err != nil {
		return err
	}
	defer c.Close()
	if err := c.Auth(auth); err != nil {
		return err
	}
	if err := c.Mail(from); err != nil {
		return err
	}
	if err := c.Rcpt(to); err != nil {
		return err
	}
	w, err := c.Data()
	if err != nil {
		return err
	}
	if _, err := w.Write(msg); err != nil {
		return err
	}
	if err := w.Close(); err != nil {
		return err
	}
	return c.Quit()
}

func mimeHeader(s string) string {
	return "=?UTF-8?B?" + b64(s) + "?="
}
