// Package udp provides the UDP transport (core.Bind) for Vortex.
//
// On Linux it uses recvmmsg/sendmmsg directly with preallocated message
// vectors, so receiving and sending a batch costs one syscall and no heap
// allocation. Other platforms use a portable one-datagram-per-call
// implementation built on net.UDPConn's allocation-free AddrPort methods.
package udp

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"syscall"

	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
)

// Options configures the sockets.
type Options struct {
	// Port to listen on (0 = random, for clients).
	Port uint16
	// ListenAddrs restricts listening to specific local addresses. Empty
	// means the wildcard address of each family.
	ListenAddrs []netip.Addr
	// Mark sets SO_MARK on Linux (used by the client's policy routing).
	Mark uint32
	// Control is called for every socket before bind, to apply platform
	// specific socket options (e.g. binding to a physical interface).
	Control func(network string, c syscall.RawConn) error
	// DisablePMTUD makes the kernel never set DF by default (client). DF
	// is then only set while probing via SetDontFragment.
	DisablePMTUD bool
	// SocketBuffer is the requested SO_RCVBUF/SO_SNDBUF size in bytes.
	SocketBuffer int
}

// Bind is a set of UDP sockets (one per address family).
type Bind struct {
	socks []*sock
	v4    *sock
	v6    *sock
	opts  Options
}

var (
	_ core.Bind               = (*Bind)(nil)
	_ core.DontFragmentSetter = (*Bind)(nil)
)

// ErrNoSocket is returned when no socket could be opened.
var ErrNoSocket = errors.New("udp: could not open any socket")

// Open creates the sockets. IPv6 failures are tolerated when IPv4 works
// (and vice versa), since many hosts lack one family.
func Open(opts Options) (*Bind, error) {
	if opts.SocketBuffer == 0 {
		opts.SocketBuffer = 7 << 20
	}
	b := &Bind{opts: opts}
	var errs []error
	type target struct {
		network string
		addr    netip.Addr
	}
	var targets []target
	if len(opts.ListenAddrs) == 0 {
		targets = []target{{"udp4", netip.IPv4Unspecified()}, {"udp6", netip.IPv6Unspecified()}}
	} else {
		for _, a := range opts.ListenAddrs {
			if a.Is4() || a.Is4In6() {
				targets = append(targets, target{"udp4", a.Unmap()})
			} else {
				targets = append(targets, target{"udp6", a})
			}
		}
	}
	for _, t := range targets {
		if (t.network == "udp4" && b.v4 != nil) || (t.network == "udp6" && b.v6 != nil) {
			continue // one socket per family
		}
		s, err := openSock(t.network, netip.AddrPortFrom(t.addr, opts.Port), &opts)
		if err != nil {
			errs = append(errs, fmt.Errorf("%s: %w", t.network, err))
			continue
		}
		b.socks = append(b.socks, s)
		if t.network == "udp4" {
			b.v4 = s
		} else {
			b.v6 = s
		}
	}
	if len(b.socks) == 0 {
		return nil, fmt.Errorf("%w: %v", ErrNoSocket, errors.Join(errs...))
	}
	return b, nil
}

// Files returns duplicates of the socket file descriptors, for handing the
// bound sockets to an unprivileged child process.
func (b *Bind) Files() ([]*os.File, error) {
	var files []*os.File
	for _, s := range b.socks {
		f, err := s.conn.File()
		if err != nil {
			for _, f := range files {
				f.Close()
			}
			return nil, err
		}
		files = append(files, f)
	}
	return files, nil
}

// FromFiles builds a Bind from already bound UDP sockets (inherited from a
// privileged parent). Options that need privileges (Mark, forced buffer
// sizes) must have been applied by the creator; DisablePMTUD is honoured.
func FromFiles(files []*os.File, opts Options) (*Bind, error) {
	b := &Bind{opts: opts}
	for _, f := range files {
		pc, err := net.FilePacketConn(f)
		f.Close()
		if err != nil {
			b.Close()
			return nil, err
		}
		conn, ok := pc.(*net.UDPConn)
		if !ok {
			pc.Close()
			b.Close()
			return nil, errors.New("udp: inherited file is not a UDP socket")
		}
		la, _ := conn.LocalAddr().(*net.UDPAddr)
		family := 4
		if la != nil && la.IP.To4() == nil {
			family = 6
		}
		if (family == 4 && b.v4 != nil) || (family == 6 && b.v6 != nil) {
			conn.Close()
			continue
		}
		s, err := newSock(conn, family, &b.opts)
		if err != nil {
			b.Close()
			return nil, err
		}
		b.socks = append(b.socks, s)
		if family == 4 {
			b.v4 = s
		} else {
			b.v6 = s
		}
	}
	if len(b.socks) == 0 {
		return nil, ErrNoSocket
	}
	return b, nil
}

func listen(network string, addr netip.AddrPort, opts *Options, extra func(fd uintptr) error) (*net.UDPConn, error) {
	lc := net.ListenConfig{Control: func(nw, address string, c syscall.RawConn) error {
		var serr error
		if err := c.Control(func(fd uintptr) { serr = extra(fd) }); err != nil {
			return err
		}
		if serr != nil {
			return serr
		}
		if opts.Control != nil {
			return opts.Control(nw, c)
		}
		return nil
	}}
	pc, err := lc.ListenPacket(context.Background(), network, addr.String())
	if err != nil {
		return nil, err
	}
	return pc.(*net.UDPConn), nil
}

// LocalPort returns the bound port of the first socket.
func (b *Bind) LocalPort() uint16 {
	if len(b.socks) == 0 {
		return 0
	}
	return uint16(b.socks[0].conn.LocalAddr().(*net.UDPAddr).Port)
}

// HasIPv6 reports whether an IPv6 socket is open.
func (b *Bind) HasIPv6() bool { return b.v6 != nil }

// ReceiveFuncs implements core.Bind.
func (b *Bind) ReceiveFuncs() []core.ReceiveFunc {
	fns := make([]core.ReceiveFunc, 0, len(b.socks))
	for _, s := range b.socks {
		fns = append(fns, s.receive)
	}
	return fns
}

// Send implements core.Bind.
func (b *Bind) Send(bufs [][]byte, ep netip.AddrPort) error {
	s := b.v4
	if a := ep.Addr(); a.Is6() && !a.Is4In6() {
		s = b.v6
	} else {
		ep = netip.AddrPortFrom(a.Unmap(), ep.Port())
	}
	if s == nil {
		return errors.New("udp: no socket for address family of " + ep.String())
	}
	return s.send(bufs, ep)
}

// SetDontFragment implements core.DontFragmentSetter.
func (b *Bind) SetDontFragment(on bool) error {
	var errs []error
	for _, s := range b.socks {
		if err := s.setDontFragment(on); err != nil {
			errs = append(errs, err)
		}
	}
	return errors.Join(errs...)
}

// Close implements core.Bind.
func (b *Bind) Close() error {
	var errs []error
	for _, s := range b.socks {
		if err := s.conn.Close(); err != nil && !errors.Is(err, net.ErrClosed) {
			errs = append(errs, err)
		}
	}
	return errors.Join(errs...)
}
