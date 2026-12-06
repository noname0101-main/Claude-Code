package udp

import (
	"encoding/binary"
	"errors"
	"net"
	"net/netip"
	"sync"
	"syscall"
	"unsafe"

	"golang.org/x/sys/unix"
)

// BatchSize is the number of datagrams per recvmmsg/sendmmsg call.
const BatchSize = 128

type sock struct {
	conn   *net.UDPConn
	rc     syscall.RawConn
	family int
	dfOff  int // IP(V6)_MTU_DISCOVER value used when DF probing is off

	// Receive state; only the socket's single receive goroutine uses it.
	rmsgs  [BatchSize]unix.Mmsghdr
	riov   [BatchSize]unix.Iovec
	rnames [BatchSize]unix.RawSockaddrInet6
	rcount int
	rn     int
	rerr   error
	rfn    func(fd uintptr) bool

	sendPool sync.Pool // *sendScratch
}

type sendScratch struct {
	msgs [BatchSize]unix.Mmsghdr
	iov  [BatchSize]unix.Iovec
	sa4  unix.RawSockaddrInet4
	sa6  unix.RawSockaddrInet6
	s    *sock
	n    int // messages to send
	off  int // messages sent so far
	err  error
	fn   func(fd uintptr) bool
}

func openSock(network string, addr netip.AddrPort, opts *Options) (*sock, error) {
	s := &sock{family: unix.AF_INET}
	if network == "udp6" {
		s.family = unix.AF_INET6
	}
	conn, err := listen(network, addr, opts, func(fd uintptr) error {
		ifd := int(fd)
		if opts.Mark != 0 {
			if err := unix.SetsockoptInt(ifd, unix.SOL_SOCKET, unix.SO_MARK, int(opts.Mark)); err != nil {
				return err
			}
		}
		// Large buffers absorb bursts; FORCE variants need CAP_NET_ADMIN.
		if unix.SetsockoptInt(ifd, unix.SOL_SOCKET, unix.SO_RCVBUFFORCE, opts.SocketBuffer) != nil {
			_ = unix.SetsockoptInt(ifd, unix.SOL_SOCKET, unix.SO_RCVBUF, opts.SocketBuffer)
		}
		if unix.SetsockoptInt(ifd, unix.SOL_SOCKET, unix.SO_SNDBUFFORCE, opts.SocketBuffer) != nil {
			_ = unix.SetsockoptInt(ifd, unix.SOL_SOCKET, unix.SO_SNDBUF, opts.SocketBuffer)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	return newSock(conn, s.family, opts)
}

// newSock prepares an open UDP socket for batch I/O.
func newSock(conn *net.UDPConn, family int, opts *Options) (*sock, error) {
	s := &sock{conn: conn, family: unix.AF_INET}
	if family == 6 || family == unix.AF_INET6 {
		s.family = unix.AF_INET6
	}
	var err error
	if s.rc, err = conn.SyscallConn(); err != nil {
		conn.Close()
		return nil, err
	}
	s.dfOff = -1
	if opts.DisablePMTUD {
		s.dfOff = unix.IP_PMTUDISC_DONT
		if err := s.setDontFragment(false); err != nil {
			conn.Close()
			return nil, err
		}
	}
	s.rfn = s.recvmmsg
	for i := range s.rmsgs {
		s.rmsgs[i].Hdr.Iov = &s.riov[i]
		s.rmsgs[i].Hdr.SetIovlen(1)
		s.rmsgs[i].Hdr.Name = (*byte)(unsafe.Pointer(&s.rnames[i]))
	}
	s.sendPool.New = func() any {
		sc := &sendScratch{s: s}
		sc.fn = sc.sendmmsg
		for i := range sc.msgs {
			sc.msgs[i].Hdr.Iov = &sc.iov[i]
			sc.msgs[i].Hdr.SetIovlen(1)
		}
		return sc
	}
	return s, nil
}

func (s *sock) recvmmsg(fd uintptr) bool {
	r, _, errno := unix.Syscall6(unix.SYS_RECVMMSG, fd, uintptr(unsafe.Pointer(&s.rmsgs[0])),
		uintptr(s.rcount), unix.MSG_DONTWAIT, 0, 0)
	if errno == unix.EAGAIN || errno == unix.EINTR {
		return false
	}
	if errno != 0 {
		s.rn, s.rerr = 0, errno
		return true
	}
	s.rn, s.rerr = int(r), nil
	return true
}

func (s *sock) receive(bufs [][]byte, sizes []int, eps []netip.AddrPort) (int, error) {
	n := min(len(bufs), BatchSize)
	for i := 0; i < n; i++ {
		s.riov[i].Base = &bufs[i][0]
		s.riov[i].SetLen(len(bufs[i]))
		s.rmsgs[i].Hdr.Namelen = unix.SizeofSockaddrInet6
		s.rmsgs[i].Hdr.Flags = 0
		s.rmsgs[i].Len = 0
	}
	s.rcount = n
	if err := s.rc.Read(s.rfn); err != nil {
		return 0, err
	}
	if s.rerr != nil {
		return 0, s.rerr
	}
	for i := 0; i < s.rn; i++ {
		sizes[i] = int(s.rmsgs[i].Len)
		if s.rmsgs[i].Hdr.Flags&unix.MSG_TRUNC != 0 {
			sizes[i] = 0 // oversized datagram: dropped by the caller
		}
		eps[i] = sockaddrToAddrPort(&s.rnames[i])
		s.riov[i].Base = nil // do not retain the caller's buffer
	}
	return s.rn, nil
}

func sockaddrToAddrPort(rsa *unix.RawSockaddrInet6) netip.AddrPort {
	switch rsa.Family {
	case unix.AF_INET:
		sa4 := (*unix.RawSockaddrInet4)(unsafe.Pointer(rsa))
		port := binary.BigEndian.Uint16((*[2]byte)(unsafe.Pointer(&sa4.Port))[:])
		return netip.AddrPortFrom(netip.AddrFrom4(sa4.Addr), port)
	case unix.AF_INET6:
		port := binary.BigEndian.Uint16((*[2]byte)(unsafe.Pointer(&rsa.Port))[:])
		return netip.AddrPortFrom(netip.AddrFrom16(rsa.Addr).Unmap(), port)
	}
	return netip.AddrPort{}
}

func (sc *sendScratch) sendmmsg(fd uintptr) bool {
	for sc.off < sc.n {
		r, _, errno := unix.Syscall6(unix.SYS_SENDMMSG, fd, uintptr(unsafe.Pointer(&sc.msgs[sc.off])),
			uintptr(sc.n-sc.off), unix.MSG_DONTWAIT, 0, 0)
		if errno == unix.EAGAIN || errno == unix.EINTR {
			return false
		}
		if errno != 0 {
			sc.err = errno
			return true
		}
		sc.off += int(r)
	}
	return true
}

func (s *sock) send(bufs [][]byte, ep netip.AddrPort) error {
	sc := s.sendPool.Get().(*sendScratch)
	defer s.sendPool.Put(sc)
	var name *byte
	var namelen uint32
	if s.family == unix.AF_INET {
		sc.sa4.Family = unix.AF_INET
		sc.sa4.Addr = ep.Addr().As4()
		binary.BigEndian.PutUint16((*[2]byte)(unsafe.Pointer(&sc.sa4.Port))[:], ep.Port())
		name, namelen = (*byte)(unsafe.Pointer(&sc.sa4)), unix.SizeofSockaddrInet4
	} else {
		sc.sa6.Family = unix.AF_INET6
		sc.sa6.Addr = ep.Addr().As16()
		binary.BigEndian.PutUint16((*[2]byte)(unsafe.Pointer(&sc.sa6.Port))[:], ep.Port())
		name, namelen = (*byte)(unsafe.Pointer(&sc.sa6)), unix.SizeofSockaddrInet6
	}
	for start := 0; start < len(bufs); start += BatchSize {
		chunk := bufs[start:min(len(bufs), start+BatchSize)]
		for i, b := range chunk {
			sc.iov[i].Base = &b[0]
			sc.iov[i].SetLen(len(b))
			sc.msgs[i].Hdr.Name = name
			sc.msgs[i].Hdr.Namelen = namelen
			sc.msgs[i].Len = 0
		}
		sc.n, sc.off, sc.err = len(chunk), 0, nil
		err := s.rc.Write(sc.fn)
		for i := range chunk {
			sc.iov[i].Base = nil
		}
		if err != nil {
			return err
		}
		if sc.err != nil {
			return sc.err
		}
	}
	return nil
}

func (s *sock) setDontFragment(on bool) error {
	val := s.dfOff
	if on {
		val = unix.IP_PMTUDISC_PROBE
	} else if val < 0 {
		return nil // leave the kernel default
	}
	var serr error
	err := s.rc.Control(func(fd uintptr) {
		if s.family == unix.AF_INET {
			serr = unix.SetsockoptInt(int(fd), unix.IPPROTO_IP, unix.IP_MTU_DISCOVER, val)
		} else {
			serr = unix.SetsockoptInt(int(fd), unix.IPPROTO_IPV6, unix.IPV6_MTU_DISCOVER, val)
		}
	})
	return errors.Join(err, serr)
}

// BatchSize implements core.Bind.
func (b *Bind) BatchSize() int { return BatchSize }
