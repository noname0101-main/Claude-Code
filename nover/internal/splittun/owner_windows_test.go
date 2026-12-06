//go:build windows

package splittun

import (
	"net"
	"net/netip"
	"os"
	"strings"
	"testing"
	"time"
)

func self(t *testing.T) string {
	t.Helper()
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	return exe
}

// The owner of a socket in this test process is this test program. (The
// lookup leaves out NOVER's own process; the test checks the table
// reading underneath it.)
func ownPID(t *testing.T, o *windowsOwner, p Proto, local, remote netip.AddrPort) string {
	t.Helper()
	o.mu.Lock()
	pid, found, err := o.find(p, local, remote, time.Now())
	o.mu.Unlock()
	if err != nil || !found {
		t.Fatalf("%v %v -> %v not found: %v", p, local, remote, err)
	}
	if pid != o.self {
		t.Fatalf("owner pid %d, want %d", pid, o.self)
	}
	o.mu.Lock()
	defer o.mu.Unlock()
	path, err := o.path(pid)
	if err != nil {
		t.Fatal(err)
	}
	return path
}

func TestWindowsOwnerTCP(t *testing.T) {
	for _, network := range []string{"tcp4", "tcp6"} {
		t.Run(network, func(t *testing.T) {
			addr := "127.0.0.1:0"
			if network == "tcp6" {
				addr = "[::1]:0"
			}
			l, err := net.Listen(network, addr)
			if err != nil {
				t.Skip(err)
			}
			defer l.Close()
			c, err := net.Dial(network, l.Addr().String())
			if err != nil {
				t.Fatal(err)
			}
			defer c.Close()
			local := c.LocalAddr().(*net.TCPAddr).AddrPort()
			remote := c.RemoteAddr().(*net.TCPAddr).AddrPort()
			o := NewOwner().(*windowsOwner)
			if got := ownPID(t, o, TCP, local, remote); !strings.EqualFold(got, self(t)) {
				t.Fatalf("program %q, want %q", got, self(t))
			}
			// The lookup itself leaves NOVER's own sockets in the tunnel.
			if got, err := o.Program(TCP, local, remote); got != "" || err != nil {
				t.Fatalf("Program for our own socket = %q, %v", got, err)
			}
			// Another remote port is another connection.
			other := netip.AddrPortFrom(remote.Addr(), remote.Port()+1)
			o.mu.Lock()
			_, found, _ := o.find(TCP, local, other, time.Now())
			o.mu.Unlock()
			if found {
				t.Fatal("found a connection that does not exist")
			}
		})
	}
}

func TestWindowsOwnerUDP(t *testing.T) {
	for _, tc := range []struct{ network, bind, probe string }{
		{"udp4", "127.0.0.1:0", "127.0.0.1"},
		{"udp4", "0.0.0.0:0", "10.64.0.2"}, // bound to all addresses
		{"udp6", "[::1]:0", "::1"},
		{"udp", "[::]:0", "10.64.0.2"}, // dual-stack socket, IPv4 traffic
	} {
		t.Run(tc.network+" "+tc.bind, func(t *testing.T) {
			c, err := net.ListenPacket(tc.network, tc.bind)
			if err != nil {
				t.Skip(err)
			}
			defer c.Close()
			p := c.LocalAddr().(*net.UDPAddr).AddrPort().Port()
			local := netip.AddrPortFrom(netip.MustParseAddr(tc.probe), p)
			o := NewOwner().(*windowsOwner)
			if got := ownPID(t, o, UDP, local, netip.MustParseAddrPort("198.51.100.1:53")); !strings.EqualFold(got, self(t)) {
				t.Fatalf("program %q, want %q", got, self(t))
			}
		})
	}
}
