// Package control implements the local control socket used by
// `vortex status` and `vortex down`: one JSON request and one JSON response
// per connection over a Unix domain socket that only the owner (root /
// Administrators) can open.
package control

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
)

// Request is sent by the CLI.
type Request struct {
	Cmd string `json:"cmd"` // "status" | "down"
}

// Response is the reply.
type Response struct {
	OK        bool         `json:"ok"`
	Error     string       `json:"error,omitempty"`
	Interface string       `json:"interface,omitempty"`
	Status    *core.Status `json:"status,omitempty"`
	Started   time.Time    `json:"started,omitzero"`
	Extra     any          `json:"extra,omitempty"`
}

// Handler serves requests.
type Handler struct {
	Interface string
	Started   time.Time
	Status    func() core.Status
	// Down is called (once) for "down". Nil disables the command.
	Down func()
	// Extra returns additional status fields (optional).
	Extra func() any
}

// Server is a listening control socket.
type Server struct {
	ln   net.Listener
	h    Handler
	log  *slog.Logger
	once sync.Once
	path string
	wg   sync.WaitGroup
}

const maxRequest = 4096

// Listen creates the socket at path (replacing a stale one) with owner-only
// permissions.
func Listen(path string) (net.Listener, error) {
	if err := secureDir(filepath.Dir(path)); err != nil {
		return nil, err
	}
	if c, err := net.DialTimeout("unix", path, 200*time.Millisecond); err == nil {
		c.Close()
		return nil, fmt.Errorf("control socket %s is in use: is another vortex instance running?", path)
	}
	_ = os.Remove(path)
	ln, err := listenRestricted(path)
	if err != nil {
		return nil, err
	}
	if ul, ok := ln.(*net.UnixListener); ok {
		ul.SetUnlinkOnClose(true)
	}
	return ln, nil
}

// Serve handles connections on ln until Close.
func Serve(ln net.Listener, h Handler, log *slog.Logger) *Server {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	s := &Server{ln: ln, h: h, log: log, path: ln.Addr().String()}
	s.wg.Add(1)
	go s.loop()
	return s
}

func (s *Server) loop() {
	defer s.wg.Done()
	for {
		c, err := s.ln.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return
			}
			s.log.Warn("control accept", "err", err)
			time.Sleep(100 * time.Millisecond)
			continue
		}
		go s.handle(c)
	}
}

func (s *Server) handle(c net.Conn) {
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(5 * time.Second))
	var req Request
	if err := json.NewDecoder(io.LimitReader(c, maxRequest)).Decode(&req); err != nil {
		_ = json.NewEncoder(c).Encode(Response{Error: "bad request"})
		return
	}
	resp := Response{OK: true, Interface: s.h.Interface, Started: s.h.Started}
	switch req.Cmd {
	case "status":
		st := s.h.Status()
		resp.Status = &st
		if s.h.Extra != nil {
			resp.Extra = s.h.Extra()
		}
	case "down":
		if s.h.Down == nil {
			resp = Response{Error: "down is not supported here (stop the service instead)"}
			break
		}
		s.log.Info("shutdown requested via control socket")
		defer s.once.Do(s.h.Down)
	default:
		resp = Response{Error: "unknown command"}
	}
	_ = json.NewEncoder(c).Encode(resp)
}

// Close stops serving.
func (s *Server) Close() error {
	err := s.ln.Close()
	s.wg.Wait()
	return err
}

// Call sends one request.
func Call(path string, cmd string) (*Response, error) {
	c, err := net.DialTimeout("unix", path, 2*time.Second)
	if err != nil {
		return nil, err
	}
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(10 * time.Second))
	if err := json.NewEncoder(c).Encode(Request{Cmd: cmd}); err != nil {
		return nil, err
	}
	var resp Response
	if err := json.NewDecoder(io.LimitReader(c, 1<<22)).Decode(&resp); err != nil {
		return nil, err
	}
	if !resp.OK {
		return &resp, errors.New(resp.Error)
	}
	return &resp, nil
}
