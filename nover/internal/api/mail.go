package api

import (
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	"net/mail"
	"net/smtp"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Mailer sends plain-text e-mail.
type Mailer interface {
	Send(ctx context.Context, to, subject, body string) error
	// Kind describes the mailer for the health overview: smtp, dev-dir, none.
	Kind() string
}

// NoMailer is used when no mail transport is configured: sending fails, so
// password reset and e-mail verification are unavailable (the admin
// dashboard shows this).
type NoMailer struct{}

func (NoMailer) Send(context.Context, string, string, string) error {
	return errors.New("no mail transport configured")
}
func (NoMailer) Kind() string { return "none" }

// DirMailer writes messages as files into a directory. Development only:
// the files contain the one-time codes.
type DirMailer struct{ Dir string }

func (m DirMailer) Send(_ context.Context, to, subject, body string) error {
	if err := os.MkdirAll(m.Dir, 0o700); err != nil {
		return err
	}
	msg, err := buildMessage("dev@nover.invalid", to, subject, body)
	if err != nil {
		return err
	}
	var b [6]byte
	_, _ = rand.Read(b[:])
	name := fmt.Sprintf("%s-%s.eml", time.Now().UTC().Format("20060102T150405"), hex.EncodeToString(b[:]))
	return os.WriteFile(filepath.Join(m.Dir, name), msg, 0o600)
}
func (DirMailer) Kind() string { return "dev-dir" }

// SMTPMailer sends through an SMTP server. Port 465 uses implicit TLS;
// other ports require STARTTLS. Certificates are verified.
type SMTPMailer struct {
	Host     string
	Port     int
	Username string
	Password string
	From     string
}

func (SMTPMailer) Kind() string { return "smtp" }

func (m SMTPMailer) Send(ctx context.Context, to, subject, body string) error {
	msg, err := buildMessage(m.From, to, subject, body)
	if err != nil {
		return err
	}
	addr := net.JoinHostPort(m.Host, fmt.Sprint(m.Port))
	d := net.Dialer{Timeout: 15 * time.Second}
	tlsCfg := &tls.Config{ServerName: m.Host, MinVersion: tls.VersionTLS12}
	var conn net.Conn
	if m.Port == 465 {
		conn, err = tls.DialWithDialer(&d, "tcp", addr, tlsCfg)
	} else {
		conn, err = d.DialContext(ctx, "tcp", addr)
	}
	if err != nil {
		return err
	}
	if dl, ok := ctx.Deadline(); ok {
		conn.SetDeadline(dl)
	}
	c, err := smtp.NewClient(conn, m.Host)
	if err != nil {
		conn.Close()
		return err
	}
	defer c.Close()
	if m.Port != 465 {
		if ok, _ := c.Extension("STARTTLS"); !ok {
			return errors.New("smtp server does not offer STARTTLS")
		}
		if err := c.StartTLS(tlsCfg); err != nil {
			return err
		}
	}
	if m.Username != "" {
		if err := c.Auth(smtp.PlainAuth("", m.Username, m.Password, m.Host)); err != nil {
			return err
		}
	}
	if err := c.Mail(addrOnly(m.From)); err != nil {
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

func addrOnly(s string) string {
	if a, err := mail.ParseAddress(s); err == nil {
		return a.Address
	}
	return s
}

func buildMessage(from, to, subject, body string) ([]byte, error) {
	for _, v := range []string{from, to, subject} {
		if strings.ContainsAny(v, "\r\n") {
			return nil, errors.New("invalid header value")
		}
	}
	var b [12]byte
	_, _ = rand.Read(b[:])
	domain := "nover.invalid"
	if i := strings.LastIndexByte(addrOnly(from), '@'); i >= 0 {
		domain = addrOnly(from)[i+1:]
	}
	var sb strings.Builder
	fmt.Fprintf(&sb, "From: %s\r\nTo: %s\r\nSubject: %s\r\nDate: %s\r\nMessage-ID: <%s@%s>\r\n",
		from, to, mimeHeader(subject), time.Now().UTC().Format(time.RFC1123Z), hex.EncodeToString(b[:]), domain)
	sb.WriteString("MIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n")
	sb.WriteString(strings.ReplaceAll(body, "\n", "\r\n"))
	return []byte(sb.String()), nil
}

func mimeHeader(s string) string {
	for _, r := range s {
		if r > 127 {
			return "=?utf-8?q?" + strings.NewReplacer(" ", "_", "=", "=3D", "?", "=3F").Replace(s) + "?="
		}
	}
	return s
}

func codeMail(purpose, code string) (subject, body string) {
	pretty := code[:5] + "-" + code[5:]
	switch purpose {
	case "reset_password":
		return "Your NOVER password reset code", fmt.Sprintf(`Someone asked to reset the password of your NOVER account.

Your code: %s

Enter it in the NOVER app or on your NOVER account page within 30
minutes. If you did not ask for this, ignore this e-mail; your password
stays unchanged.
`, pretty)
	default:
		return "Confirm your NOVER e-mail address", fmt.Sprintf(`Welcome to NOVER.

Your confirmation code: %s

Enter it in the NOVER app or on your NOVER account page within 30
minutes.
`, pretty)
	}
}
