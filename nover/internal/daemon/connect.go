package daemon

import (
	"context"
	"errors"
	"net/netip"
	"time"
)

// Connect starts connecting to a server ("" = recommended). Progress is
// reported through state events.
func (d *Daemon) Connect(serverID string) error {
	d.mu.Lock()
	if d.token == "" {
		d.mu.Unlock()
		return errf("not_logged_in", "Please sign in.")
	}
	if d.state.State == StConnecting || d.state.State == StDisconnecting {
		d.mu.Unlock()
		return errf("busy", "A connection change is already in progress.")
	}
	needList := len(d.st.Servers) == 0
	d.mu.Unlock()
	if needList {
		if _, err := d.Servers(d.ctx, true); err != nil {
			return err
		}
	}

	d.mu.Lock()
	defer d.mu.Unlock()
	if d.state.State == StConnecting || d.state.State == StDisconnecting {
		return errf("busy", "A connection change is already in progress.")
	}
	srv, err := d.pickServerLocked(serverID)
	if err != nil {
		return err
	}
	if srv.Status != "online" {
		return errf("server_unavailable", "%s is not available right now. Choose another server.", srv.City)
	}
	if d.opCancel != nil {
		d.opCancel()
	}
	d.op++
	op := d.op
	ctx, cancel := context.WithCancel(d.ctx)
	d.opCancel = cancel
	id := srv.ID
	d.st.Settings.LastServerID = &id
	d.saveLocked()
	d.broadcastLocked("settings", d.st.Settings)
	d.setStateLocked(func(s *State) {
		*s = State{State: StConnecting, Server: srv}
	})
	d.wg.Add(1)
	go func() {
		defer d.wg.Done()
		d.runConnect(ctx, op, *srv)
	}()
	return nil
}

// Disconnect tears the tunnel down and releases the kill switch.
func (d *Daemon) Disconnect() {
	d.mu.Lock()
	if d.opCancel != nil {
		d.opCancel()
		d.opCancel = nil
	}
	d.op++
	op := d.op
	sess := d.sess
	d.sess = nil
	d.st.KillSwitchHeld = false
	d.saveLocked()
	if sess == nil {
		d.setStateLocked(func(s *State) { *s = State{State: StDisconnected} })
		d.mu.Unlock()
		return
	}
	d.setStateLocked(func(s *State) { s.State, s.Protected, s.Error = StDisconnecting, false, nil })
	d.mu.Unlock()
	d.wg.Add(1)
	go func() {
		defer d.wg.Done()
		if err := sess.Close(); err != nil {
			d.log.Warn("disconnect: network teardown incomplete", "err", err)
		}
		d.mu.Lock()
		defer d.mu.Unlock()
		if d.op == op {
			d.setStateLocked(func(s *State) { *s = State{State: StDisconnected} })
		}
	}()
}

// waitIdle waits until no connect/disconnect is in progress.
func (d *Daemon) waitIdle(max time.Duration) {
	deadline := time.Now().Add(max)
	for time.Now().Before(deadline) {
		d.mu.Lock()
		s := d.state.State
		d.mu.Unlock()
		if s == StDisconnected || s == StError {
			return
		}
		time.Sleep(50 * time.Millisecond)
	}
}

// current reports whether op is still the active operation (call locked).
func (d *Daemon) currentLocked(op uint64) bool { return d.op == op }

// fail ends a connect attempt with an error. With a held kill switch the
// session (and so the block) stays; otherwise it is torn down.
func (d *Daemon) fail(op uint64, e *Error) {
	d.mu.Lock()
	if !d.currentLocked(op) {
		d.mu.Unlock()
		return
	}
	var closeSess Session
	if d.sess != nil && !(d.st.KillSwitchHeld && d.st.Settings.KillSwitch) {
		closeSess, d.sess = d.sess, nil
	}
	d.setStateLocked(func(s *State) {
		s.State, s.Error, s.Since, s.ExitIP = StError, e, nil, nil
	})
	d.mu.Unlock()
	if closeSess != nil {
		_ = closeSess.Close()
		d.mu.Lock()
		if d.currentLocked(op) {
			d.setStateLocked(func(*State) {})
		}
		d.mu.Unlock()
	}
	d.log.Info("connect failed", "code", e.Code, "msg", e.Message)
}

// tunnelConfig fetches the configuration, falling back to the last one
// for this server when the API cannot be reached (e.g. while a held kill
// switch blocks everything outside the tunnel).
func (d *Daemon) tunnelConfig(ctx context.Context, srv Server) (TunnelConfig, error) {
	d.mu.Lock()
	token, id := d.token, d.st.DeviceID
	cached, hasCache := d.st.Configs[srv.ID]
	d.mu.Unlock()
	var tc TunnelConfig
	err := d.api.do(ctx, "GET", "/v1/devices/"+id+"/config?server_id="+srv.ID, token, nil, &tc)
	if err == nil {
		d.mu.Lock()
		if d.st.Configs == nil {
			d.st.Configs = map[string]TunnelConfig{}
		}
		d.st.Configs[srv.ID] = tc
		d.saveLocked()
		d.mu.Unlock()
		return tc, nil
	}
	var e *Error
	if errors.As(err, &e) && e.Code == "unavailable" && hasCache {
		d.log.Info("API unreachable; using the saved configuration for this server")
		return cached, nil
	}
	d.handleAuthError(err)
	return tc, err
}

func (d *Daemon) runConnect(ctx context.Context, op uint64, srv Server) {
	d.mu.Lock()
	haveDevice := d.st.DeviceID != "" && d.hasKey
	d.mu.Unlock()
	if !haveDevice {
		if err := d.ensureDevice(ctx); err != nil {
			d.fail(op, asError(err))
			return
		}
	}
	tc, err := d.tunnelConfig(ctx, srv)
	if err != nil {
		if errors.Is(ctx.Err(), context.Canceled) {
			return
		}
		e := asError(err)
		if e.Code == "not_found" {
			// The device was removed elsewhere; register again next time.
			d.mu.Lock()
			d.forgetDeviceLocked()
			d.saveLocked()
			d.mu.Unlock()
			e = errf("device_missing", "This computer was removed from your account. Connect again to add it back.")
		}
		d.fail(op, e)
		return
	}
	ep, err := resolveEndpoint(ctx, tc.Server.Endpoint)
	if err != nil {
		d.fail(op, errf("tunnel_failed", "The server address could not be resolved."))
		return
	}

	d.mu.Lock()
	if !d.currentLocked(op) {
		d.mu.Unlock()
		return
	}
	sc, err := sessionConfigFrom(tc, ep, d.priv, d.st.Settings, d.o.Interface, d.log)
	old := d.sess
	d.sess = nil
	d.mu.Unlock()
	if old != nil {
		_ = old.Close()
	}
	if err != nil {
		d.fail(op, errf("tunnel_failed", "%s", err.Error()))
		return
	}
	sess, err := d.o.OpenSession(sc)
	sc.Private.Zero()
	if err != nil {
		d.log.Warn("open tunnel", "err", err)
		d.fail(op, errf("tunnel_failed", "The tunnel could not be set up: %s", err.Error()))
		return
	}
	d.mu.Lock()
	if !d.currentLocked(op) {
		d.mu.Unlock()
		_ = sess.Close()
		return
	}
	d.sess = sess
	d.setStateLocked(func(*State) {})
	d.mu.Unlock()

	// 1. The handshake must complete.
	deadline := time.Now().Add(d.o.HandshakeTimeout)
	for sess.Snapshot().LastHandshake.IsZero() {
		if time.Now().After(deadline) {
			d.fail(op, errf("tunnel_failed", "The server did not answer. It may be unreachable from this network."))
			return
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(100 * time.Millisecond):
		}
	}
	// 2. Traffic through the tunnel must reach the NOVER service and come
	//    out at this server.
	res, ok := d.verify(ctx, tc.CheckURL, srv.ID)
	if ctx.Err() != nil {
		return
	}
	if !ok {
		d.fail(op, errf("verification_failed", "Tunnel established but traffic could not be verified."))
		return
	}
	d.mu.Lock()
	if !d.currentLocked(op) {
		d.mu.Unlock()
		return
	}
	d.since = time.Now()
	d.st.KillSwitchHeld = false
	d.saveLocked()
	var v4 *string
	for _, a := range sc.Addresses {
		if a.Addr().Is4() {
			s := a.Addr().String()
			v4 = &s
		}
	}
	exit := res.IP
	d.setStateLocked(func(s *State) {
		s.State, s.Error, s.Since, s.ExitIP, s.TunnelIPv4 = StConnected, nil, timePtr(d.since), &exit, v4
	})
	d.mu.Unlock()
	d.log.Info("connected", "server", srv.ID)
	d.monitor(ctx, op, srv, tc)
}

// verify runs the connection check up to CheckAttempts times.
func (d *Daemon) verify(ctx context.Context, url, serverID string) (CheckResult, bool) {
	for i := 0; i < d.o.CheckAttempts; i++ {
		if i > 0 {
			select {
			case <-ctx.Done():
				return CheckResult{}, false
			case <-time.After(d.o.CheckInterval):
			}
		}
		cctx, cancel := context.WithTimeout(ctx, 10*time.Second)
		res, err := d.o.Check(cctx, url)
		cancel()
		if err == nil && res.Nover && res.ServerID == serverID {
			if _, perr := netip.ParseAddr(res.IP); perr == nil {
				return res, true
			}
		}
		d.log.Info("connection check did not pass", "attempt", i+1, "err", err, "nover", res.Nover)
	}
	return CheckResult{}, false
}

// monitor watches a connected session: counters, network changes, tunnel
// loss (reconnecting), recovery (re-verified) and giving up.
func (d *Daemon) monitor(ctx context.Context, op uint64, srv Server, tc TunnelConfig) {
	t := time.NewTicker(d.o.Tick)
	defer t.Stop()
	var lostAt time.Time
	ticks := 0
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		ticks++
		d.mu.Lock()
		if !d.currentLocked(op) || d.sess == nil {
			d.mu.Unlock()
			return
		}
		sess, state := d.sess, d.state.State
		d.mu.Unlock()
		if ticks%5 == 0 {
			sess.Maintain()
		}
		snap := sess.Snapshot()
		switch {
		case state == StConnected && !snap.Connected:
			lostAt = time.Now()
			d.mu.Lock()
			if d.currentLocked(op) {
				d.st.KillSwitchHeld = d.st.Settings.KillSwitch
				d.saveLocked()
				d.setStateLocked(func(s *State) { s.State = StReconnecting })
			}
			d.mu.Unlock()
			d.log.Info("tunnel lost; reconnecting")
			continue
		case state == StReconnecting && snap.Connected:
			if _, ok := d.verify(ctx, tc.CheckURL, srv.ID); ok {
				d.mu.Lock()
				if d.currentLocked(op) {
					d.st.KillSwitchHeld = false
					d.saveLocked()
					d.setStateLocked(func(s *State) { s.State = StConnected })
				}
				d.mu.Unlock()
				d.log.Info("reconnected")
				continue
			}
		case state == StReconnecting && time.Since(lostAt) > d.o.ReconnectGiveUp:
			d.fail(op, errf("tunnel_failed", "The connection to the server was lost."))
			return
		}
		d.mu.Lock()
		if d.currentLocked(op) {
			d.state.RxBytes, d.state.TxBytes = snap.RxBytes, snap.TxBytes
			d.state.LastHandshake = timePtr(snap.LastHandshake)
			if ticks%2 == 0 {
				d.broadcastLocked("state", d.state)
			}
		}
		d.mu.Unlock()
	}
}
