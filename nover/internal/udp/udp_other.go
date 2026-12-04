//go:build !linux

package udp

import (
	"net"
	"net/netip"
	"syscall"
)

// BatchSize is 1 on platforms without recvmmsg/sendmmsg.
const BatchSize = 1

type sock struct {
	conn   *net.UDPConn
	rc     syscall.RawConn
	family int
}

func openSock(network string, addr netip.AddrPort, opts *Options) (*sock, error) {
	s := &sock{family: 4}
	if network == "udp6" {
		s.family = 6
	}
	conn, err := listen(network, addr, opts, func(fd uintptr) error { return nil })
	if err != nil {
		return nil, err
	}
	_ = conn.SetReadBuffer(opts.SocketBuffer)
	_ = conn.SetWriteBuffer(opts.SocketBuffer)
	return newSock(conn, s.family, opts)
}

func newSock(conn *net.UDPConn, family int, _ *Options) (*sock, error) {
	s := &sock{conn: conn, family: 4}
	if family == 6 {
		s.family = 6
	}
	var err error
	if s.rc, err = conn.SyscallConn(); err != nil {
		conn.Close()
		return nil, err
	}
	return s, nil
}

func (s *sock) receive(bufs [][]byte, sizes []int, eps []netip.AddrPort) (int, error) {
	n, ap, err := s.conn.ReadFromUDPAddrPort(bufs[0])
	if err != nil {
		return 0, err
	}
	sizes[0] = n
	eps[0] = netip.AddrPortFrom(ap.Addr().Unmap(), ap.Port())
	return 1, nil
}

func (s *sock) send(bufs [][]byte, ep netip.AddrPort) error {
	if s.family == 6 && ep.Addr().Is4() {
		ep = netip.AddrPortFrom(netip.AddrFrom16(ep.Addr().As16()), ep.Port())
	}
	for _, b := range bufs {
		if _, err := s.conn.WriteToUDPAddrPort(b, ep); err != nil {
			return err
		}
	}
	return nil
}

func (s *sock) setDontFragment(on bool) error {
	var serr error
	err := s.rc.Control(func(fd uintptr) { serr = setDF(fd, s.family, on) })
	if err != nil {
		return err
	}
	return serr
}

// BatchSize implements core.Bind.
func (b *Bind) BatchSize() int { return BatchSize }
