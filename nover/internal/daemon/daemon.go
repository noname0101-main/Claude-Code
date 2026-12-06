// Package daemon implements noverd, the privileged NOVER client service:
// account and device management against the NOVER API, the connection
// state machine with verification through the tunnel, the kill switch and
// the local IPC used by the desktop app (docs/IPC.md).
package daemon

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"net/netip"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
)

// Options configure the daemon.
type Options struct {
	StatePath      string
	Version        string
	DefaultAPIBase string // build-time API URL; "" = development build
	Environment    string // "production" or "development"
	Interface      string
	Platform       string // device platform sent to the API: windows, linux, ...
	DeviceName     string
	Logger         *slog.Logger
	HTTPClient     *http.Client

	// Hooks, replaced in tests.
	OpenSession func(SessionConfig) (Session, error)
	Check       func(ctx context.Context, url string) (CheckResult, error)
	Probe       func(ctx context.Context, priv core.PrivateKey, server core.PublicKey, ep netip.AddrPort) (time.Duration, error)

	// Timing (defaults suit production).
	HandshakeTimeout time.Duration // wait for the first handshake (20s)
	CheckAttempts    int           // connection check attempts (3)
	CheckInterval    time.Duration // between attempts (5s)
	ReconnectGiveUp  time.Duration // reconnecting -> error (2m)
	Tick             time.Duration // monitor interval (1s)
}

// State is the connection state sent to the app.
type State struct {
	State            string  `json:"state"`
	Protected        bool    `json:"protected"`
	Server           *Server `json:"server"`
	Since            *string `json:"since"`
	ExitIP           *string `json:"exit_ip"`
	TunnelIPv4       *string `json:"tunnel_ipv4"`
	RxBytes          uint64  `json:"rx_bytes"`
	TxBytes          uint64  `json:"tx_bytes"`
	LastHandshake    *string `json:"last_handshake"`
	KillSwitchActive bool    `json:"kill_switch_active"`
	SplitApps        int     `json:"split_apps"` // programs and folders bypassing the tunnel now
	Error            *Error  `json:"error"`
	LoggedIn         bool    `json:"logged_in"`
	Environment      string  `json:"environment"`
}

// Connection states.
const (
	StDisconnected  = "disconnected"
	StConnecting    = "connecting"
	StConnected     = "connected"
	StReconnecting  = "reconnecting"
	StDisconnecting = "disconnecting"
	StError         = "error"
)

// Daemon is the NOVER client service.
type Daemon struct {
	o    Options
	file stateFile
	log  *slog.Logger

	mu       sync.Mutex
	st       *persisted
	api      *apiClient
	token    string
	priv     core.PrivateKey
	hasKey   bool
	state    State
	sess     Session
	op       uint64             // current connect/disconnect operation
	opCancel context.CancelFunc // cancels the current operation and its monitor
	account  *Account
	since    time.Time
	subs     map[*subscriber]struct{}
	latency  map[string]int
	ctx      context.Context
	stop     context.CancelFunc
	wg       sync.WaitGroup
}

// New loads the saved state.
func New(o Options) (*Daemon, error) {
	if o.Logger == nil {
		o.Logger = slog.New(slog.DiscardHandler)
	}
	if o.OpenSession == nil {
		o.OpenSession = OpenSession
	}
	if o.Check == nil {
		o.Check = CheckThroughTunnel
	}
	if o.Probe == nil {
		o.Probe = core.ProbeRTT
	}
	if o.HTTPClient == nil {
		o.HTTPClient = &http.Client{Transport: &http.Transport{Proxy: nil, ForceAttemptHTTP2: true,
			TLSHandshakeTimeout: 10 * time.Second, IdleConnTimeout: 30 * time.Second}}
	}
	if o.HandshakeTimeout == 0 {
		o.HandshakeTimeout = 20 * time.Second
	}
	if o.CheckAttempts == 0 {
		o.CheckAttempts = 3
	}
	if o.CheckInterval == 0 {
		o.CheckInterval = 5 * time.Second
	}
	if o.ReconnectGiveUp == 0 {
		o.ReconnectGiveUp = 2 * time.Minute
	}
	if o.Tick == 0 {
		o.Tick = time.Second
	}
	if o.Environment == "" {
		o.Environment = "production"
		if o.DefaultAPIBase == "" {
			o.Environment = "development"
		}
	}
	d := &Daemon{o: o, file: stateFile{o.StatePath}, log: o.Logger, subs: map[*subscriber]struct{}{},
		latency: map[string]int{}}
	st, err := d.file.load()
	if err != nil {
		return nil, err
	}
	d.st = st
	if st.Settings.DNS == "" {
		st.Settings.DNS = "nover"
		st.Settings.AllowLAN = true
		st.Settings.KillSwitch = true
	}
	if o.Environment == "production" || st.Settings.APIBase == "" {
		st.Settings.APIBase = o.DefaultAPIBase
	}
	d.api = &apiClient{base: strings.TrimRight(st.Settings.APIBase, "/"), hc: o.HTTPClient, agent: "noverd/" + o.Version}
	if tok, err := unsealString(st.SessionSeal); err == nil && len(tok) > 0 {
		d.token = string(tok)
	} else if err != nil {
		d.log.Warn("saved session cannot be read; sign in again", "err", err)
	}
	if k, err := unsealString(st.KeySeal); err == nil && len(k) == core.KeySize {
		copy(d.priv[:], k)
		clear(k)
		d.hasKey = true
	}
	d.state = State{State: StDisconnected, LoggedIn: d.token != "", Environment: o.Environment}
	d.ctx, d.stop = context.WithCancel(context.Background())
	return d, nil
}

// Start runs background work: auto-connect, re-engaging a held kill switch
// and latency measurements.
func (d *Daemon) Start() {
	d.mu.Lock()
	held, auto, loggedIn := d.st.KillSwitchHeld, d.st.Settings.AutoConnect, d.token != ""
	last := ""
	if d.st.Settings.LastServerID != nil {
		last = *d.st.Settings.LastServerID
	}
	d.mu.Unlock()
	if loggedIn && (held || auto) {
		if held {
			d.log.Info("kill switch was engaged when the service stopped; reconnecting")
		}
		if err := d.Connect(last); err != nil {
			d.log.Warn("automatic connect failed", "err", err)
		}
	}
	d.wg.Add(1)
	go d.latencyLoop()
}

// Close disconnects. With a held kill switch the tunnel is torn down too:
// the service is stopping (shutdown or uninstall) and must not leave the
// computer offline; the hold is remembered and re-engaged at next start.
func (d *Daemon) Close() {
	d.stop()
	d.mu.Lock()
	if d.opCancel != nil {
		d.opCancel()
	}
	sess := d.sess
	d.sess = nil
	d.mu.Unlock()
	if sess != nil {
		_ = sess.Close()
	}
	d.wg.Wait()
	d.priv.Zero()
}

// ------------------------------------------------------------------ helpers

func (d *Daemon) saveLocked() {
	if err := d.file.save(d.st); err != nil {
		d.log.Error("save state", "err", err)
	}
}

func (d *Daemon) requireAPI() error {
	if d.api.base == "" {
		return errf("unavailable", "This development build has no NOVER service configured. Set the service address in Settings.")
	}
	return nil
}

func timePtr(t time.Time) *string {
	if t.IsZero() {
		return nil
	}
	s := t.UTC().Format(time.RFC3339)
	return &s
}

// setStateLocked changes the state and notifies subscribers.
func (d *Daemon) setStateLocked(f func(s *State)) {
	f(&d.state)
	d.state.LoggedIn = d.token != ""
	d.state.Environment = d.o.Environment
	d.state.Protected = d.state.State == StConnected
	d.state.KillSwitchActive = d.sess != nil && d.sess.KillSwitch()
	d.state.SplitApps = 0
	if d.sess != nil {
		d.state.SplitApps = d.sess.SplitApps()
	}
	d.broadcastLocked("state", d.state)
}

// Status returns the current state.
func (d *Daemon) Status() State {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.state
}

// ------------------------------------------------------------------ account

// Hello returns daemon information.
func (d *Daemon) Hello() map[string]any {
	d.mu.Lock()
	defer d.mu.Unlock()
	return map[string]any{"daemon_version": d.o.Version, "api_base": d.api.base, "environment": d.o.Environment}
}

func (d *Daemon) startSession(ctx context.Context, resp sessionResp, email string) (*Account, error) {
	d.mu.Lock()
	d.token = resp.Session.Token
	d.st.Email = email
	seal, err := sealString([]byte(d.token))
	if err != nil {
		d.mu.Unlock()
		return nil, err
	}
	d.st.SessionSeal = seal
	d.saveLocked()
	d.setStateLocked(func(*State) {})
	d.mu.Unlock()
	if err := d.ensureDevice(ctx); err != nil {
		d.log.Warn("device registration", "err", err)
	}
	acct, err := d.Account(ctx)
	if err != nil {
		return nil, err
	}
	// Fetch the server list in the background; Close waits for it, as it
	// saves the state file.
	d.wg.Add(1)
	go func() {
		defer d.wg.Done()
		if _, err := d.Servers(d.ctx, true); err != nil {
			d.log.Debug("server list", "err", err)
		}
	}()
	return acct, nil
}

// Register creates an account and signs in.
func (d *Daemon) Register(ctx context.Context, email, password string) (*Account, error) {
	if err := d.requireAPI(); err != nil {
		return nil, err
	}
	var resp sessionResp
	if err := d.api.do(ctx, "POST", "/v1/auth/register", "", map[string]string{"email": email, "password": password,
		"client_name": d.clientName()}, &resp); err != nil {
		return nil, err
	}
	return d.startSession(ctx, resp, resp.User.Email)
}

// Login signs in and registers this computer as a device if needed.
func (d *Daemon) Login(ctx context.Context, email, password string) (*Account, error) {
	if err := d.requireAPI(); err != nil {
		return nil, err
	}
	var resp sessionResp
	if err := d.api.do(ctx, "POST", "/v1/auth/login", "", map[string]string{"email": email, "password": password,
		"client_name": d.clientName()}, &resp); err != nil {
		return nil, err
	}
	d.mu.Lock()
	if d.st.Email != "" && !strings.EqualFold(d.st.Email, resp.User.Email) {
		// Another account: this computer's old device belongs to the
		// previous account.
		d.forgetDeviceLocked()
	}
	d.mu.Unlock()
	return d.startSession(ctx, resp, resp.User.Email)
}

func (d *Daemon) clientName() string {
	name := "NOVER app"
	if d.o.DeviceName != "" {
		name += " (" + d.o.DeviceName + ")"
	}
	return name
}

func (d *Daemon) forgetDeviceLocked() {
	d.st.DeviceID, d.st.KeySeal = "", ""
	d.st.Configs = nil
	d.priv.Zero()
	d.hasKey = false
}

// ensureDevice makes sure this computer has a registered device and key.
func (d *Daemon) ensureDevice(ctx context.Context) error {
	d.mu.Lock()
	token, id, hasKey := d.token, d.st.DeviceID, d.hasKey
	d.mu.Unlock()
	if token == "" {
		return errf("not_logged_in", "Please sign in.")
	}
	if id != "" && hasKey {
		var list struct {
			Devices []Device `json:"devices"`
		}
		if err := d.api.do(ctx, "GET", "/v1/devices", token, nil, &list); err != nil {
			return err
		}
		d.mu.Lock()
		pub := d.priv.PublicKey().String()
		d.mu.Unlock()
		for _, dev := range list.Devices {
			if dev.ID == id && dev.PublicKey == pub {
				return nil
			}
		}
		d.log.Info("this computer's device was removed from the account; registering it again")
	}
	priv, err := core.GeneratePrivateKey()
	if err != nil {
		return err
	}
	var dev Device
	err = d.api.do(ctx, "POST", "/v1/devices", token, map[string]string{"name": d.deviceName(),
		"platform": d.o.Platform, "public_key": priv.PublicKey().String()}, &dev)
	if err != nil {
		priv.Zero()
		return err
	}
	seal, err := sealString(priv[:])
	if err != nil {
		priv.Zero()
		return err
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	d.forgetDeviceLocked()
	d.priv, d.hasKey = priv, true
	d.st.DeviceID, d.st.KeySeal = dev.ID, seal
	d.saveLocked()
	return nil
}

func (d *Daemon) deviceName() string {
	if d.o.DeviceName != "" {
		return d.o.DeviceName
	}
	return "My computer"
}

// Account fetches the account (with this computer's device).
func (d *Daemon) Account(ctx context.Context) (*Account, error) {
	d.mu.Lock()
	token, id := d.token, d.st.DeviceID
	d.mu.Unlock()
	if token == "" {
		return nil, errf("not_logged_in", "Please sign in.")
	}
	var a Account
	if err := d.api.do(ctx, "GET", "/v1/account", token, nil, &a); err != nil {
		d.handleAuthError(err)
		return nil, err
	}
	var list struct {
		Devices []Device `json:"devices"`
	}
	if err := d.api.do(ctx, "GET", "/v1/devices", token, nil, &list); err == nil {
		for i := range list.Devices {
			if list.Devices[i].ID == id {
				a.Device = &list.Devices[i]
			}
		}
	}
	if a.Device == nil {
		a.DeviceError = errf("device_missing", "This computer is not registered as a device yet.")
		if a.Devices >= a.Limits.MaxDevices && a.Limits.MaxDevices > 0 {
			a.DeviceError = errf("device_limit", "Your plan's device limit is reached. Remove a device to use this computer.")
		}
	}
	d.mu.Lock()
	d.account = &a
	d.broadcastLocked("account", a)
	d.mu.Unlock()
	return &a, nil
}

// handleAuthError signs out locally when the API no longer accepts the
// session (revoked, password changed elsewhere).
func (d *Daemon) handleAuthError(err error) {
	var e *Error
	if !errors.As(err, &e) || e.Code != "unauthorized" {
		return
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.token == "" {
		return
	}
	d.log.Info("the session is no longer valid; signed out")
	d.token, d.st.SessionSeal = "", ""
	d.account = nil
	d.saveLocked()
	d.setStateLocked(func(*State) {})
}

// Logout disconnects, removes this computer's device and signs out.
func (d *Daemon) Logout(ctx context.Context) error {
	d.Disconnect()
	d.waitIdle(30 * time.Second)
	d.mu.Lock()
	token, id := d.token, d.st.DeviceID
	d.mu.Unlock()
	if token != "" {
		if id != "" {
			_ = d.api.do(ctx, "DELETE", "/v1/devices/"+id, token, nil, nil)
		}
		_ = d.api.do(ctx, "POST", "/v1/auth/logout", token, nil, nil)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	d.token, d.st.SessionSeal, d.st.Email = "", "", ""
	d.forgetDeviceLocked()
	d.st.Servers, d.st.KillSwitchHeld = nil, false
	d.account = nil
	d.saveLocked()
	d.setStateLocked(func(s *State) { *s = State{State: StDisconnected} })
	return nil
}

// PasswordResetRequest asks the API to send a reset code.
func (d *Daemon) PasswordResetRequest(ctx context.Context, email string) error {
	if err := d.requireAPI(); err != nil {
		return err
	}
	return d.api.do(ctx, "POST", "/v1/auth/password-reset/request", "", map[string]string{"email": email}, nil)
}

// PasswordResetConfirm sets a new password with a code.
func (d *Daemon) PasswordResetConfirm(ctx context.Context, email, code, password string) error {
	if err := d.requireAPI(); err != nil {
		return err
	}
	return d.api.do(ctx, "POST", "/v1/auth/password-reset/confirm", "",
		map[string]string{"email": email, "code": code, "new_password": password}, nil)
}

// Devices lists the account's devices.
func (d *Daemon) Devices(ctx context.Context) ([]Device, error) {
	d.mu.Lock()
	token := d.token
	d.mu.Unlock()
	if token == "" {
		return nil, errf("not_logged_in", "Please sign in.")
	}
	var list struct {
		Devices []Device `json:"devices"`
	}
	if err := d.api.do(ctx, "GET", "/v1/devices", token, nil, &list); err != nil {
		d.handleAuthError(err)
		return nil, err
	}
	if list.Devices == nil {
		list.Devices = []Device{}
	}
	return list.Devices, nil
}

// RemoveDevice removes a device of the account.
func (d *Daemon) RemoveDevice(ctx context.Context, id string) error {
	d.mu.Lock()
	token, own := d.token, d.st.DeviceID == id
	state := d.state.State
	d.mu.Unlock()
	if token == "" {
		return errf("not_logged_in", "Please sign in.")
	}
	if own && state != StDisconnected && state != StError {
		return errf("busy", "Disconnect before removing this computer.")
	}
	if err := d.api.do(ctx, "DELETE", "/v1/devices/"+id, token, nil, nil); err != nil {
		return err
	}
	if own {
		d.mu.Lock()
		d.forgetDeviceLocked()
		d.saveLocked()
		d.mu.Unlock()
	}
	_, _ = d.Account(ctx)
	return nil
}

// ------------------------------------------------------------------ servers

// Servers returns the server list (refreshed when asked or stale).
func (d *Daemon) Servers(ctx context.Context, refresh bool) (map[string]any, error) {
	d.mu.Lock()
	token, cached, at := d.token, d.st.Servers, d.st.ServersAt
	d.mu.Unlock()
	if token == "" {
		return nil, errf("not_logged_in", "Please sign in.")
	}
	if refresh || cached == nil || time.Since(at) > time.Minute {
		var resp struct {
			Servers []Server `json:"servers"`
		}
		err := d.api.do(ctx, "GET", "/v1/servers", token, nil, &resp)
		if err != nil {
			d.handleAuthError(err)
			if cached == nil {
				return nil, err
			}
		} else {
			d.mu.Lock()
			d.st.Servers, d.st.ServersAt = resp.Servers, time.Now()
			d.saveLocked()
			d.mu.Unlock()
		}
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	out := d.serverViewsLocked()
	d.broadcastLocked("servers", out)
	return out, nil
}

func (d *Daemon) serverViewsLocked() map[string]any {
	list := make([]Server, len(d.st.Servers))
	copy(list, d.st.Servers)
	for i := range list {
		if ms, ok := d.latency[list[i].ID]; ok && list[i].Status == "online" {
			v := ms
			list[i].LatencyMS = &v
		}
	}
	return map[string]any{"servers": list, "updated_at": timePtr(d.st.ServersAt)}
}

// SetFavorite marks or unmarks a favourite server.
func (d *Daemon) SetFavorite(ctx context.Context, id string, on bool) error {
	d.mu.Lock()
	token := d.token
	d.mu.Unlock()
	if token == "" {
		return errf("not_logged_in", "Please sign in.")
	}
	method := "DELETE"
	if on {
		method = "PUT"
	}
	if err := d.api.do(ctx, method, "/v1/servers/"+id+"/favorite", token, nil, nil); err != nil {
		return err
	}
	_, err := d.Servers(ctx, true)
	return err
}

// pickServerLocked chooses the server to connect to: the given one, else
// the recommended online server with the lowest measured latency.
func (d *Daemon) pickServerLocked(id string) (*Server, error) {
	var online []Server
	for _, s := range d.st.Servers {
		if s.ID == id {
			s := s
			return &s, nil
		}
		if s.Status == "online" {
			online = append(online, s)
		}
	}
	if id != "" {
		return nil, errf("not_found", "This server is not in the server list.")
	}
	if len(online) == 0 {
		return nil, errf("server_unavailable", "No server is available right now.")
	}
	sort.SliceStable(online, func(i, j int) bool {
		li, lok := d.latency[online[i].ID]
		lj, jok := d.latency[online[j].ID]
		if online[i].Recommended != online[j].Recommended {
			return online[i].Recommended
		}
		if lok != jok {
			return lok
		}
		return li < lj
	})
	return &online[0], nil
}

// latencyLoop measures each online server's handshake round trip while
// disconnected (a NOVER handshake, so the server must know this device).
func (d *Daemon) latencyLoop() {
	defer d.wg.Done()
	t := time.NewTimer(5 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-d.ctx.Done():
			return
		case <-t.C:
		}
		d.measureLatency()
		t.Reset(5 * time.Minute)
	}
}

func (d *Daemon) measureLatency() {
	d.mu.Lock()
	if d.state.State != StDisconnected || !d.hasKey || d.token == "" {
		d.mu.Unlock()
		return
	}
	priv := d.priv
	servers := append([]Server(nil), d.st.Servers...)
	d.mu.Unlock()
	defer priv.Zero()
	type res struct {
		id string
		ms int
	}
	results := make(chan res, len(servers))
	sem := make(chan struct{}, 4)
	var wg sync.WaitGroup
	for i, s := range servers {
		if s.Status != "online" || i >= 64 {
			continue
		}
		key, err := core.ParsePublicKey(s.PublicKey)
		if err != nil {
			continue
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			ctx, cancel := context.WithTimeout(d.ctx, 3*time.Second)
			defer cancel()
			ep, err := resolveEndpoint(ctx, s.Endpoint)
			if err != nil {
				return
			}
			rtt, err := d.o.Probe(ctx, priv, key, ep)
			if err == nil {
				results <- res{s.ID, max(1, int(rtt.Milliseconds()))}
			}
		}()
	}
	wg.Wait()
	close(results)
	d.mu.Lock()
	defer d.mu.Unlock()
	clear(d.latency)
	for r := range results {
		d.latency[r.id] = r.ms
	}
	d.broadcastLocked("servers", d.serverViewsLocked())
}

// ------------------------------------------------------------------ settings

// Settings returns the settings.
func (d *Daemon) Settings() Settings {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.st.Settings
}

// SettingsPatch is a partial settings update.
type SettingsPatch struct {
	AutoConnect *bool     `json:"auto_connect"`
	KillSwitch  *bool     `json:"kill_switch"`
	AllowLAN    *bool     `json:"allow_lan"`
	DNS         *string   `json:"dns"`
	CustomDNS   *[]string `json:"custom_dns"`
	APIBase     *string   `json:"api_base"`
	SplitApps   *[]string `json:"split_apps"`
}

// SetSettings applies a partial update. Network settings take effect at
// the next connect (the app says so).
func (d *Daemon) SetSettings(p SettingsPatch) (Settings, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	s := d.st.Settings
	if p.AutoConnect != nil {
		s.AutoConnect = *p.AutoConnect
	}
	if p.KillSwitch != nil {
		s.KillSwitch = *p.KillSwitch
	}
	if p.AllowLAN != nil {
		s.AllowLAN = *p.AllowLAN
	}
	if p.DNS != nil {
		if *p.DNS != "nover" && *p.DNS != "custom" {
			return s, errf("bad_request", `dns must be "nover" or "custom".`)
		}
		s.DNS = *p.DNS
	}
	if p.CustomDNS != nil {
		if len(*p.CustomDNS) > 4 {
			return s, errf("bad_request", "At most 4 DNS servers.")
		}
		var list []string
		for _, a := range *p.CustomDNS {
			ip, err := netip.ParseAddr(strings.TrimSpace(a))
			if err != nil {
				return s, errf("bad_request", "%q is not an IP address.", a)
			}
			list = append(list, ip.String())
		}
		s.CustomDNS = list
	}
	if p.SplitApps != nil {
		list, err := validSplitApps(*p.SplitApps)
		if err != nil {
			return d.st.Settings, err
		}
		s.SplitApps = list
	}
	if s.DNS == "custom" && len(s.CustomDNS) == 0 {
		return d.st.Settings, errf("bad_request", "Enter at least one DNS server, or use NOVER DNS.")
	}
	if p.APIBase != nil && *p.APIBase != s.APIBase {
		if d.o.Environment != "development" {
			return d.st.Settings, errf("forbidden", "The service address can only be changed in development builds.")
		}
		if d.token != "" {
			return d.st.Settings, errf("busy", "Sign out before changing the service address.")
		}
		if err := validAPIBase(*p.APIBase); err != nil {
			return d.st.Settings, errf("bad_request", "%s", err.Error())
		}
		s.APIBase = strings.TrimRight(*p.APIBase, "/")
		d.api.base = s.APIBase
		d.st.Servers = nil
	}
	if !s.KillSwitch && d.st.KillSwitchHeld && d.state.State == StError {
		// Turning the kill switch off releases a held block.
		d.st.KillSwitchHeld = false
		if d.sess != nil {
			sess := d.sess
			d.sess = nil
			go sess.Close()
		}
	}
	d.st.Settings = s
	d.saveLocked()
	d.broadcastLocked("settings", s)
	d.setStateLocked(func(*State) {})
	return s, nil
}
