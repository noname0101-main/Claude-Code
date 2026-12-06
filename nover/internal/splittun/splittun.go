// Package splittun lets programs the user chooses bypass the tunnel on
// Windows, the way Android's VpnService excludes apps.
//
// Windows routes by destination, not by program, so the tunnel's routes
// catch every program's traffic and it all arrives at the TUN device.
// Device sits between the TUN device and the engine. For each new TCP
// connection and UDP socket it asks the operating system which program
// owns the local socket (Owner). Traffic of a chosen program is not
// encrypted: its TCP connections are terminated in a user-space TCP/IP
// stack (gVisor netstack) and opened again from noverd on the computer's
// ordinary network interface (Dialer), and its UDP datagrams are relayed
// through a socket on that interface. The program sees no difference. All
// other traffic is handed to the engine unchanged.
//
// Decisions are made once per connection: a TCP connection by its SYN, a
// UDP socket by its first datagram. Traffic that cannot be attributed to a
// chosen program (unknown owner, a failed lookup, IP fragments, ICMP)
// always goes through the tunnel. So does DNS (port 53), whoever sends it:
// names a chosen program looks up stay private, and the DNS leak
// protection, which blocks port 53 outside the tunnel, never has to make
// an exception.
package splittun

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/waiter"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
)

// Owner finds the program that owns a local socket.
type Owner interface {
	// Program returns the full path of the program whose socket has the
	// local address local (and, for TCP, is connected to remote). It
	// returns "" when no such socket is found.
	Program(p Proto, local, remote netip.AddrPort) (string, error)
}

// Dialer opens connections outside the tunnel.
type Dialer interface {
	DialTCP(ctx context.Context, dst netip.AddrPort) (net.Conn, error)
	// ListenUDP returns an unconnected UDP socket for the family.
	ListenUDP(v6 bool) (net.PacketConn, error)
}

// Options configure a Device.
type Options struct {
	TUN    core.TUN
	MTU    int
	Rules  Rules
	Owner  Owner
	Dialer Dialer
	// Headroom is the offset passed to TUN.Write for packets the Device
	// writes itself.
	Headroom int
	Log      *slog.Logger
}

// Timeouts.
const (
	dialTimeout   = 15 * time.Second
	recheckUDP    = 10 * time.Second // confirm a UDP socket's owner again after this
	tcpLinger     = time.Minute      // keep a closed flow's entry for its last segments
	udpIdle       = 2 * time.Minute  // close a relayed UDP socket after this
	rejectFor     = 10 * time.Second
	sweepEvery    = 15 * time.Second
	maxRejects    = 4096
	maxUDP        = 4096
	maxTCPInFlite = 512
)

// dnsPort's traffic always uses the tunnel.
const dnsPort = 53

type flowKey struct {
	proto    Proto
	src, dst netip.AddrPort
}

type tcpFlow struct {
	active bool
	last   time.Time
}

type udpSession struct {
	app     netip.AddrPort
	conn    net.PacketConn
	last    atomic.Int64 // unix nanoseconds
	checked time.Time    // owner last confirmed; guarded by Device.mu
}

// Device is a core.TUN that diverts the chosen programs' traffic.
type Device struct {
	inner  core.TUN
	o      Options
	log    *slog.Logger
	st     *stack.Stack
	ep     *channel.Endpoint
	ctx    context.Context
	cancel context.CancelFunc
	wg     sync.WaitGroup
	ipID   atomic.Uint32

	mu      sync.Mutex
	tcp     map[flowKey]*tcpFlow
	udp     map[netip.AddrPort]*udpSession
	rejects map[flowKey]time.Time

	closeOnce sync.Once
	stats     Stats
	now       func() time.Time
}

// Stats count what bypassed the tunnel.
type Stats struct {
	TCPConns   atomic.Uint64
	UDPSockets atomic.Uint64
	BytesOut   atomic.Uint64
	BytesIn    atomic.Uint64
}

const nicID = 1

// New wraps o.TUN.
func New(o Options) (*Device, error) {
	if o.TUN == nil || o.Owner == nil || o.Dialer == nil || o.MTU <= 0 {
		return nil, errors.New("splittun: TUN, Owner, Dialer and MTU are required")
	}
	if o.Log == nil {
		o.Log = slog.New(slog.DiscardHandler)
	}
	st := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol},
	})
	sack := tcpip.TCPSACKEnabled(true)
	moderate := tcpip.TCPModerateReceiveBufferOption(true)
	st.SetTransportProtocolOption(tcp.ProtocolNumber, &sack)
	st.SetTransportProtocolOption(tcp.ProtocolNumber, &moderate)
	ep := channel.New(1024, uint32(o.MTU), "")
	if err := st.CreateNIC(nicID, ep); err != nil {
		st.Close()
		return nil, errors.New("splittun: create NIC: " + err.String())
	}
	// Accept packets for any address and answer from any address: the
	// stack stands in for every server the programs talk to.
	st.SetPromiscuousMode(nicID, true)
	st.SetSpoofing(nicID, true)
	st.SetRouteTable([]tcpip.Route{
		{Destination: header.IPv4EmptySubnet, NIC: nicID},
		{Destination: header.IPv6EmptySubnet, NIC: nicID},
	})
	ctx, cancel := context.WithCancel(context.Background())
	d := &Device{inner: o.TUN, o: o, log: o.Log, st: st, ep: ep, ctx: ctx, cancel: cancel,
		tcp: map[flowKey]*tcpFlow{}, udp: map[netip.AddrPort]*udpSession{}, rejects: map[flowKey]time.Time{},
		now: time.Now}
	fwd := tcp.NewForwarder(st, 0, maxTCPInFlite, d.handleTCP)
	st.SetTransportProtocolHandler(tcp.ProtocolNumber, fwd.HandlePacket)
	d.wg.Add(2)
	go d.writeOut()
	go d.sweep()
	return d, nil
}

// Stats returns the counters.
func (d *Device) Stats() *Stats { return &d.stats }

// BatchSize implements core.TUN.
func (d *Device) BatchSize() int { return d.inner.BatchSize() }

// Write implements core.TUN: packets from the tunnel go to the device.
func (d *Device) Write(bufs [][]byte, offset int) (int, error) { return d.inner.Write(bufs, offset) }

// Read implements core.TUN. It returns only packets for the tunnel.
func (d *Device) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	for {
		n, err := d.inner.Read(bufs, sizes, offset)
		k := 0
		for i := 0; i < n; i++ {
			pkt := bufs[i][offset : offset+sizes[i]]
			if d.divert(pkt) {
				continue
			}
			if k != i {
				copy(bufs[k][offset:], pkt)
				sizes[k] = sizes[i]
			}
			k++
		}
		if k > 0 || n == 0 || err != nil {
			return k, err
		}
	}
}

// Close implements core.TUN.
func (d *Device) Close() error {
	var err error
	d.closeOnce.Do(func() {
		err = d.inner.Close()
		d.cancel()
		d.mu.Lock()
		for _, s := range d.udp {
			s.conn.Close()
		}
		d.udp = map[netip.AddrPort]*udpSession{}
		d.mu.Unlock()
		d.st.Close()
		d.ep.Close()
		d.wg.Wait()
		d.st.Wait()
	})
	return err
}

// divert takes the packet if it belongs to a chosen program. The packet's
// memory is reused by the caller, so whatever is kept is copied.
func (d *Device) divert(b []byte) bool {
	p, ok := parse(b)
	if !ok || p.dst.Port() == dnsPort {
		return false
	}
	now := d.now()
	switch p.proto {
	case TCP:
		k := flowKey{TCP, p.src, p.dst}
		d.mu.Lock()
		f := d.tcp[k]
		if f != nil && p.syn && !p.ack && !f.active {
			// A new connection on the address pair of a finished one
			// (or a repeated SYN): decide again.
			delete(d.tcp, k)
			f = nil
		}
		if f != nil {
			f.last = now
		}
		d.mu.Unlock()
		if f == nil {
			if !p.syn || p.ack || !d.decide(k, now) {
				return false
			}
			d.mu.Lock()
			d.tcp[k] = &tcpFlow{last: now}
			d.mu.Unlock()
		}
		d.inject(b, p.v6)
		return true
	case UDP:
		d.mu.Lock()
		s := d.udp[p.src]
		recheck := s != nil && now.Sub(s.checked) > recheckUDP
		if recheck {
			s.checked = now
		}
		d.mu.Unlock()
		if recheck && !d.owned(UDP, p.src, netip.AddrPort{}) {
			// The program closed its socket and another one now has the
			// port: that one decides afresh.
			d.closeUDP(s)
			s = nil
		}
		if s == nil {
			k := flowKey{UDP, p.src, netip.AddrPort{}}
			if !d.decide(k, now) {
				return false
			}
			var err error
			if s, err = d.openUDP(p.src, p.v6, now); err != nil {
				d.log.Warn("split tunnel: UDP socket outside the tunnel", "err", err)
				d.reject(k, now)
				return false
			}
		}
		s.last.Store(now.UnixNano())
		if _, err := s.conn.WriteTo(p.payload, net.UDPAddrFromAddrPort(p.dst)); err != nil {
			d.log.Debug("split tunnel: UDP send", "err", err)
		} else {
			d.stats.BytesOut.Add(uint64(len(p.payload)))
		}
		return true
	}
	return false
}

// decide reports whether the flow's program bypasses the tunnel.
func (d *Device) decide(k flowKey, now time.Time) bool {
	d.mu.Lock()
	until, rejected := d.rejects[k]
	d.mu.Unlock()
	if rejected && now.Before(until) {
		return false
	}
	if !d.owned(k.proto, k.src, k.dst) {
		d.reject(k, now)
		return false
	}
	return true
}

// owned reports whether a chosen program owns the socket.
func (d *Device) owned(p Proto, local, remote netip.AddrPort) bool {
	prog, err := d.o.Owner.Program(p, local, remote)
	if err != nil {
		d.log.Debug("split tunnel: owner lookup", "proto", p, "err", err)
		return false
	}
	return prog != "" && d.o.Rules.Match(prog)
}

func (d *Device) reject(k flowKey, now time.Time) {
	d.mu.Lock()
	if len(d.rejects) >= maxRejects {
		for key, t := range d.rejects {
			if now.After(t) {
				delete(d.rejects, key)
			}
		}
		if len(d.rejects) >= maxRejects {
			d.rejects = map[flowKey]time.Time{}
		}
	}
	d.rejects[k] = now.Add(rejectFor)
	d.mu.Unlock()
}

func (d *Device) inject(b []byte, v6 bool) {
	proto := ipv4.ProtocolNumber
	if v6 {
		proto = ipv6.ProtocolNumber
	}
	pb := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(append([]byte(nil), b...))})
	d.ep.InjectInbound(proto, pb)
	pb.DecRef()
}

// writeOut sends the stack's packets (the far ends' side of diverted TCP
// connections) to the programs.
func (d *Device) writeOut() {
	defer d.wg.Done()
	h := d.o.Headroom
	for {
		pkt := d.ep.ReadContext(d.ctx)
		if pkt == nil {
			return
		}
		v := pkt.ToView()
		buf := make([]byte, h+v.Size())
		copy(buf[h:], v.AsSlice())
		v.Release()
		pkt.DecRef()
		if _, err := d.inner.Write([][]byte{buf}, h); err != nil && d.ctx.Err() == nil {
			d.log.Debug("split tunnel: write", "err", err)
		}
	}
}

// handleTCP opens the diverted connection outside the tunnel and, once the
// far end has accepted it, completes the program's handshake and joins the
// two. If the far end refuses, the program gets a reset, as it would
// without a VPN.
func (d *Device) handleTCP(r *tcp.ForwarderRequest) {
	id := r.ID()
	app := netip.AddrPortFrom(addrOf(id.RemoteAddress), id.RemotePort)
	dst := netip.AddrPortFrom(addrOf(id.LocalAddress), id.LocalPort)
	k := flowKey{TCP, app, dst}
	d.setActive(k, true)
	defer d.setActive(k, false)

	ctx, cancel := context.WithTimeout(d.ctx, dialTimeout)
	out, err := d.o.Dialer.DialTCP(ctx, dst)
	cancel()
	if err != nil {
		d.log.Debug("split tunnel: TCP dial", "err", err)
		r.Complete(true)
		return
	}
	var wq waiter.Queue
	ep, terr := r.CreateEndpoint(&wq)
	if terr != nil {
		r.Complete(true)
		out.Close()
		return
	}
	r.Complete(false)
	in := gonet.NewTCPConn(&wq, ep)
	d.stats.TCPConns.Add(1)
	d.join(in, out)
}

// join copies both ways until both directions are done, passing on
// half-closes. An error in either direction closes both.
func (d *Device) join(in *gonet.TCPConn, out net.Conn) {
	stop := context.AfterFunc(d.ctx, func() { in.Close(); out.Close() })
	defer stop()
	var wg sync.WaitGroup
	wg.Add(2)
	cp := func(dst, src net.Conn, n *atomic.Uint64) {
		defer wg.Done()
		c, err := io.Copy(dst, src)
		n.Add(uint64(c))
		if err != nil {
			in.Close()
			out.Close()
			return
		}
		if cw, ok := dst.(interface{ CloseWrite() error }); ok {
			cw.CloseWrite()
		}
	}
	go cp(out, in, &d.stats.BytesOut)
	go cp(in, out, &d.stats.BytesIn)
	wg.Wait()
	in.Close()
	out.Close()
}

func (d *Device) setActive(k flowKey, active bool) {
	d.mu.Lock()
	f := d.tcp[k]
	if f == nil {
		f = &tcpFlow{}
		d.tcp[k] = f
	}
	f.active, f.last = active, time.Now()
	d.mu.Unlock()
}

// openUDP opens the relay socket for a program's UDP socket. One socket
// outside the tunnel stands for the program's socket towards every
// destination, so its address looks the same to all of them, as games and
// voice chat expect.
func (d *Device) openUDP(app netip.AddrPort, v6 bool, now time.Time) (*udpSession, error) {
	d.mu.Lock()
	if len(d.udp) >= maxUDP {
		d.mu.Unlock()
		return nil, errors.New("too many UDP sockets")
	}
	d.mu.Unlock()
	conn, err := d.o.Dialer.ListenUDP(v6)
	if err != nil {
		return nil, err
	}
	s := &udpSession{app: app, conn: conn, checked: now}
	s.last.Store(now.UnixNano())
	d.mu.Lock()
	if old := d.udp[app]; old != nil {
		d.mu.Unlock()
		conn.Close()
		return old, nil
	}
	d.udp[app] = s
	d.mu.Unlock()
	d.stats.UDPSockets.Add(1)
	d.wg.Add(1)
	go d.relayUDP(s)
	return s, nil
}

// relayUDP passes datagrams from the far ends back to the program.
func (d *Device) relayUDP(s *udpSession) {
	defer d.wg.Done()
	defer d.closeUDP(s)
	buf := make([]byte, 65535)
	for {
		n, from, err := s.conn.ReadFrom(buf)
		if err != nil {
			return
		}
		ua, ok := from.(*net.UDPAddr)
		if !ok {
			continue
		}
		src := ua.AddrPort()
		src = netip.AddrPortFrom(src.Addr().Unmap(), src.Port())
		if src.Addr().Is4() != s.app.Addr().Is4() {
			continue
		}
		s.last.Store(time.Now().UnixNano())
		d.stats.BytesIn.Add(uint64(n))
		pkt := buildUDP(d.o.Headroom, src, s.app, buf[:n], uint16(d.ipID.Add(1)))
		if _, err := d.inner.Write([][]byte{pkt}, d.o.Headroom); err != nil && d.ctx.Err() == nil {
			d.log.Debug("split tunnel: write", "err", err)
		}
	}
}

func (d *Device) closeUDP(s *udpSession) {
	s.conn.Close()
	d.mu.Lock()
	if d.udp[s.app] == s {
		delete(d.udp, s.app)
	}
	d.mu.Unlock()
}

// sweep forgets finished TCP flows, idle UDP sockets and old decisions.
func (d *Device) sweep() {
	defer d.wg.Done()
	t := time.NewTicker(sweepEvery)
	defer t.Stop()
	for {
		select {
		case <-d.ctx.Done():
			return
		case now := <-t.C:
			d.sweepAt(now)
		}
	}
}

func (d *Device) sweepAt(now time.Time) {
	d.mu.Lock()
	defer d.mu.Unlock()
	for k, f := range d.tcp {
		if !f.active && now.Sub(f.last) > tcpLinger {
			delete(d.tcp, k)
		}
	}
	for _, s := range d.udp {
		if now.Sub(time.Unix(0, s.last.Load())) > udpIdle {
			s.conn.Close() // relayUDP removes it
		}
	}
	for k, t := range d.rejects {
		if now.After(t) {
			delete(d.rejects, k)
		}
	}
}

func addrOf(a tcpip.Address) netip.Addr {
	ip, _ := netip.AddrFromSlice(a.AsSlice())
	return ip.Unmap()
}
