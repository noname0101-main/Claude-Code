package daemon

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// Error is an error with a machine-readable code, as sent over IPC.
type Error struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

func (e *Error) Error() string { return e.Message }

func errf(code, format string, a ...any) *Error {
	return &Error{Code: code, Message: fmt.Sprintf(format, a...)}
}

// asError converts any error into an *Error.
func asError(err error) *Error {
	var e *Error
	if errors.As(err, &e) {
		return e
	}
	return &Error{Code: "internal", Message: err.Error()}
}

// apiClient talks to the NOVER API. TLS certificates are verified by the
// standard library; plain HTTP is only accepted for loopback/private
// development hosts (see validAPIBase).
type apiClient struct {
	base  string
	hc    *http.Client
	agent string
}

// validAPIBase accepts https:// URLs, and http:// only for loopback or
// private development addresses.
func validAPIBase(s string) error {
	u, err := url.Parse(s)
	if err != nil || u.Host == "" || u.Path != "" && u.Path != "/" || u.RawQuery != "" || u.User != nil {
		return errors.New("api_base must be a URL like https://api.example.com")
	}
	switch u.Scheme {
	case "https":
		return nil
	case "http":
		h := u.Hostname()
		if h == "localhost" || strings.HasPrefix(h, "127.") || h == "::1" || strings.HasPrefix(h, "10.") ||
			strings.HasPrefix(h, "192.168.") {
			return nil
		}
	}
	return errors.New("api_base must use https (plain http only for local development hosts)")
}

func (c *apiClient) do(ctx context.Context, method, path, token string, in, out any) error {
	var body io.Reader
	if in != nil {
		b, err := json.Marshal(in)
		if err != nil {
			return err
		}
		body = bytes.NewReader(b)
	}
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, method, c.base+path, body)
	if err != nil {
		return err
	}
	if in != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	req.Header.Set("User-Agent", c.agent)
	res, err := c.hc.Do(req)
	if err != nil {
		if ctx.Err() != nil && errors.Is(ctx.Err(), context.Canceled) {
			return err
		}
		return &Error{Code: "unavailable", Message: "The NOVER service cannot be reached. Check your internet connection."}
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, 8<<20))
	if err != nil {
		return &Error{Code: "unavailable", Message: "The connection to the NOVER service was interrupted."}
	}
	if res.StatusCode >= 400 {
		var e struct {
			Error Error `json:"error"`
		}
		if json.Unmarshal(data, &e) == nil && e.Error.Code != "" {
			return &e.Error
		}
		if res.StatusCode >= 500 {
			return &Error{Code: "unavailable", Message: "The NOVER service is having problems. Try again in a moment."}
		}
		return &Error{Code: "internal", Message: fmt.Sprintf("Unexpected answer from the NOVER service (%s).", res.Status)}
	}
	if out != nil && len(data) > 0 {
		if err := json.Unmarshal(data, out); err != nil {
			return &Error{Code: "internal", Message: "Unexpected answer from the NOVER service."}
		}
	}
	return nil
}

// ------------------------------------------------------------------ API types

// APIUser is the API's User object.
type APIUser struct {
	ID            string    `json:"id"`
	Email         string    `json:"email"`
	EmailVerified bool      `json:"email_verified"`
	Role          string    `json:"role"`
	CreatedAt     time.Time `json:"created_at"`
}

// APISubscription is the API's Subscription object.
type APISubscription struct {
	Status string `json:"status"`
	Plan   *struct {
		ID   string `json:"id"`
		Name string `json:"name"`
	} `json:"plan"`
	CurrentPeriodEnd *time.Time `json:"current_period_end"`
}

// Device is the API's Device object.
type Device struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	Platform  string    `json:"platform"`
	PublicKey string    `json:"public_key"`
	IPv4      string    `json:"ipv4"`
	IPv6      string    `json:"ipv6"`
	CreatedAt time.Time `json:"created_at"`
}

// Account is the API's Account object plus this computer's device.
type Account struct {
	User         APIUser         `json:"user"`
	Subscription APISubscription `json:"subscription"`
	Limits       struct {
		MaxDevices int `json:"max_devices"`
	} `json:"limits"`
	Devices     int     `json:"devices"`
	Device      *Device `json:"device"`
	DeviceError *Error  `json:"device_error"`
}

// Server is the API's Server object plus the measured latency.
type Server struct {
	ID          string   `json:"id"`
	CountryCode string   `json:"country_code"`
	Country     string   `json:"country"`
	City        string   `json:"city"`
	Status      string   `json:"status"`
	Load        *int     `json:"load"`
	Recommended bool     `json:"recommended"`
	Favorite    bool     `json:"favorite"`
	Endpoint    string   `json:"endpoint"`
	PublicKey   string   `json:"public_key"`
	Latitude    *float64 `json:"latitude"`
	Longitude   *float64 `json:"longitude"`
	LatencyMS   *int     `json:"latency_ms"`
}

// TunnelConfig is the API's TunnelConfig object.
type TunnelConfig struct {
	Server struct {
		ID        string `json:"id"`
		Endpoint  string `json:"endpoint"`
		PublicKey string `json:"public_key"`
	} `json:"server"`
	Addresses  []string `json:"addresses"`
	DNS        []string `json:"dns"`
	AllowedIPs []string `json:"allowed_ips"`
	MTU        int      `json:"mtu"`
	Keepalive  int      `json:"keepalive"`
	CheckURL   string   `json:"check_url"`
}

type sessionResp struct {
	User    APIUser `json:"user"`
	Session struct {
		Token     string    `json:"token"`
		ExpiresAt time.Time `json:"expires_at"`
	} `json:"session"`
}

// CheckResult is the answer of the connection check.
type CheckResult struct {
	IP       string `json:"ip"`
	Nover    bool   `json:"nover"`
	ServerID string `json:"server_id"`
}
