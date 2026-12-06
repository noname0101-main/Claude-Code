//go:build windows

package splittun

import (
	"context"
	"math/bits"
	"net"
	"net/netip"
	"syscall"

	"golang.org/x/sys/windows"
)

// IP_UNICAST_IF and IPV6_UNICAST_IF (ws2ipdef.h): send through this
// interface, whatever the routing table says.
const (
	ipUnicastIF   = 31
	ipv6UnicastIF = 31
)

// InterfaceFunc returns the index of the network interface that leads to
// the internet outside the tunnel (the physical default route).
type InterfaceFunc func(v6 bool) (uint32, error)

type windowsDialer struct{ iface InterfaceFunc }

// NewDialer returns a Dialer whose sockets are bound to the interface
// iface names, so their traffic leaves the computer outside the tunnel.
// The interface is looked up for every new socket, so a change of network
// is followed.
func NewDialer(iface InterfaceFunc) Dialer { return windowsDialer{iface: iface} }

func (d windowsDialer) control(v6 bool) func(network, address string, c syscall.RawConn) error {
	return func(_, _ string, c syscall.RawConn) error {
		idx, err := d.iface(v6)
		if err != nil {
			return err
		}
		var serr error
		if err := c.Control(func(fd uintptr) {
			if v6 {
				serr = windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IPV6, ipv6UnicastIF, int(idx))
			} else {
				// The IPv4 option takes the index in network byte order.
				serr = windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IP, ipUnicastIF, int(int32(bits.ReverseBytes32(idx))))
			}
		}); err != nil {
			return err
		}
		return serr
	}
}

func (d windowsDialer) DialTCP(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
	network := "tcp4"
	if dst.Addr().Is6() {
		network = "tcp6"
	}
	nd := net.Dialer{Control: d.control(dst.Addr().Is6())}
	return nd.DialContext(ctx, network, dst.String())
}

func (d windowsDialer) ListenUDP(v6 bool) (net.PacketConn, error) {
	network, addr := "udp4", "0.0.0.0:0"
	if v6 {
		network, addr = "udp6", "[::]:0"
	}
	lc := net.ListenConfig{Control: d.control(v6)}
	return lc.ListenPacket(context.Background(), network, addr)
}
