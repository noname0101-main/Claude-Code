package daemon

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"net"
	"sync"
	"time"
)

// subscriber receives events. Only the latest event of each kind is kept
// when the client reads slowly.
type subscriber struct {
	mu      sync.Mutex
	pending map[string]any
	order   []string
	wake    chan struct{}
}

func (s *subscriber) push(kind string, data any) {
	s.mu.Lock()
	if _, ok := s.pending[kind]; !ok {
		s.order = append(s.order, kind)
	}
	s.pending[kind] = data
	s.mu.Unlock()
	select {
	case s.wake <- struct{}{}:
	default:
	}
}

func (s *subscriber) drain() []event {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]event, 0, len(s.order))
	for _, k := range s.order {
		out = append(out, event{Event: k, Data: s.pending[k]})
	}
	s.order = s.order[:0]
	clear(s.pending)
	return out
}

type event struct {
	Event string `json:"event"`
	Data  any    `json:"data"`
}

// broadcastLocked sends an event to all subscribers (d.mu held).
func (d *Daemon) broadcastLocked(kind string, data any) {
	for s := range d.subs {
		s.push(kind, data)
	}
}

type request struct {
	ID     json.RawMessage `json:"id"`
	Method string          `json:"method"`
	Params json.RawMessage `json:"params"`
}

type response struct {
	ID     json.RawMessage `json:"id"`
	Result any             `json:"result,omitempty"`
	Error  *Error          `json:"error,omitempty"`
}

// MaxMessage is the largest IPC message (one JSON line).
const MaxMessage = 1 << 20

// Serve accepts IPC connections until ln is closed.
func (d *Daemon) Serve(ln net.Listener) error {
	for {
		c, err := ln.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return nil
			}
			var ne net.Error
			if errors.As(err, &ne) && ne.Timeout() {
				time.Sleep(100 * time.Millisecond)
				continue
			}
			return err
		}
		go d.serveConn(c)
	}
}

func (d *Daemon) serveConn(c net.Conn) {
	defer c.Close()
	ctx, cancel := context.WithCancel(d.ctx)
	defer cancel()
	var wmu sync.Mutex
	enc := json.NewEncoder(c)
	write := func(v any) {
		wmu.Lock()
		defer wmu.Unlock()
		_ = c.SetWriteDeadline(time.Now().Add(10 * time.Second))
		if err := enc.Encode(v); err != nil {
			cancel()
			c.Close()
		}
	}
	var sub *subscriber
	defer func() {
		if sub != nil {
			d.mu.Lock()
			delete(d.subs, sub)
			d.mu.Unlock()
		}
	}()
	sc := bufio.NewScanner(c)
	sc.Buffer(make([]byte, 64<<10), MaxMessage)
	var inflight sync.WaitGroup
	defer inflight.Wait()
	for sc.Scan() {
		var req request
		if err := json.Unmarshal(sc.Bytes(), &req); err != nil || req.Method == "" {
			write(response{ID: req.ID, Error: errf("bad_request", "Invalid request.")})
			continue
		}
		if req.Method == "subscribe" {
			if sub == nil {
				sub = &subscriber{pending: map[string]any{}, wake: make(chan struct{}, 1)}
				d.mu.Lock()
				d.subs[sub] = struct{}{}
				sub.push("state", d.state)
				sub.push("settings", d.st.Settings)
				if d.token != "" {
					sub.push("servers", d.serverViewsLocked())
					if d.account != nil {
						sub.push("account", *d.account)
					}
				}
				d.mu.Unlock()
				go func() {
					for {
						select {
						case <-ctx.Done():
							return
						case <-sub.wake:
							for _, ev := range sub.drain() {
								write(ev)
							}
						}
					}
				}()
			}
			write(response{ID: req.ID, Result: struct{}{}})
			continue
		}
		inflight.Add(1)
		go func() {
			defer inflight.Done()
			res, err := d.handle(ctx, req.Method, req.Params)
			if err != nil {
				write(response{ID: req.ID, Error: asError(err)})
				return
			}
			if res == nil {
				res = struct{}{}
			}
			write(response{ID: req.ID, Result: res})
		}()
	}
}

func decode[T any](raw json.RawMessage) (T, error) {
	var v T
	if len(raw) == 0 || string(raw) == "null" {
		return v, nil
	}
	if err := json.Unmarshal(raw, &v); err != nil {
		return v, errf("bad_request", "Invalid parameters.")
	}
	return v, nil
}

func (d *Daemon) handle(ctx context.Context, method string, raw json.RawMessage) (any, error) {
	type creds struct {
		Email       string `json:"email"`
		Password    string `json:"password"`
		Code        string `json:"code"`
		NewPassword string `json:"new_password"`
	}
	switch method {
	case "hello":
		return d.Hello(), nil
	case "status":
		return d.Status(), nil
	case "register", "login":
		p, err := decode[creds](raw)
		if err != nil {
			return nil, err
		}
		if method == "register" {
			return d.Register(ctx, p.Email, p.Password)
		}
		return d.Login(ctx, p.Email, p.Password)
	case "logout":
		return nil, d.Logout(ctx)
	case "password_reset_request":
		p, err := decode[creds](raw)
		if err != nil {
			return nil, err
		}
		return nil, d.PasswordResetRequest(ctx, p.Email)
	case "password_reset_confirm":
		p, err := decode[creds](raw)
		if err != nil {
			return nil, err
		}
		return nil, d.PasswordResetConfirm(ctx, p.Email, p.Code, p.NewPassword)
	case "account":
		if err := d.ensureDeviceQuiet(ctx); err != nil {
			d.log.Debug("device", "err", err)
		}
		return d.Account(ctx)
	case "servers":
		p, err := decode[struct {
			Refresh bool `json:"refresh"`
		}](raw)
		if err != nil {
			return nil, err
		}
		return d.Servers(ctx, p.Refresh)
	case "favorite":
		p, err := decode[struct {
			ServerID string `json:"server_id"`
			Favorite bool   `json:"favorite"`
		}](raw)
		if err != nil {
			return nil, err
		}
		return nil, d.SetFavorite(ctx, p.ServerID, p.Favorite)
	case "connect":
		p, err := decode[struct {
			ServerID string `json:"server_id"`
		}](raw)
		if err != nil {
			return nil, err
		}
		return nil, d.Connect(p.ServerID)
	case "disconnect":
		d.Disconnect()
		return nil, nil
	case "settings_get":
		return d.Settings(), nil
	case "settings_set":
		p, err := decode[SettingsPatch](raw)
		if err != nil {
			return nil, err
		}
		return d.SetSettings(p)
	case "devices":
		list, err := d.Devices(ctx)
		if err != nil {
			return nil, err
		}
		if list == nil {
			list = []Device{} // [], not null
		}
		return map[string]any{"devices": list}, nil
	case "device_remove":
		p, err := decode[struct {
			ID string `json:"id"`
		}](raw)
		if err != nil {
			return nil, err
		}
		return nil, d.RemoveDevice(ctx, p.ID)
	}
	return nil, errf("bad_request", "Unknown method %q.", method)
}

// ensureDeviceQuiet registers this computer when it is signed in but has
// no device (e.g. after removing another device to make room).
func (d *Daemon) ensureDeviceQuiet(ctx context.Context) error {
	d.mu.Lock()
	need := d.token != "" && (d.st.DeviceID == "" || !d.hasKey)
	d.mu.Unlock()
	if !need {
		return nil
	}
	return d.ensureDevice(ctx)
}
