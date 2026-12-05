package core

import (
	"errors"
	"fmt"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"
)

// Peer is a remote endpoint (the server for a client; a client for the
// server).
type Peer struct {
	dev       *Device
	name      string
	pub       PublicKey
	ss        [KeySize]byte  // precomputed DH(s_local, s_remote)
	preHash   [hashSize]byte // client: pre-message hash of the server key
	mac1Key   [hashSize]byte // key for mac1 of messages we send to this peer
	cookieGen *cookieGenerator
	allowed   []netip.Prefix
	keepalive time.Duration

	endpoint atomic.Pointer[netip.AddrPort]

	current  atomic.Pointer[Keypair]
	previous atomic.Pointer[Keypair]
	next     atomic.Pointer[Keypair] // responder: awaiting key confirmation

	hsMu       sync.Mutex
	pending    *initiatorState // client: in-flight handshake
	pendingIdx uint32
	pendingAt  int64
	lastInitTS [timestampSize]byte // server: newest accepted initiation
	lastInitAt int64

	lastSent      atomic.Int64
	lastDataSent  atomic.Int64
	lastRecv      atomic.Int64
	lastHandshake atomic.Int64
	lastHSAttempt atomic.Int64
	hsAttempts    atomic.Int32

	rxBytes, txBytes     atomic.Uint64
	rxPackets, txPackets atomic.Uint64
	dropped              atomic.Uint64

	// Queues and sequential goroutines exist only once the peer is active:
	// server peers are activated on their first handshake, so registered
	// but idle peers cost little more than their keys.
	active  atomic.Bool
	removed atomic.Bool
	users   atomic.Int32 // goroutines currently enqueueing batches
	seqWG   sync.WaitGroup
	outQ    chan *batch
	inQ     chan *batch

	staged   chan *batch // client only
	flushing atomic.Bool // a goroutine is moving staged batches to the send queue
	probeAck chan uint32 // client only
}

func newPeer(d *Device, pc PeerConfig) (*Peer, error) {
	name := pc.Name
	if name == "" {
		name = pc.PublicKey.Short()
	}
	p := &Peer{
		dev:       d,
		name:      name,
		pub:       pc.PublicKey,
		mac1Key:   hashConcat(labelMAC1, pc.PublicKey[:]),
		keepalive: pc.PersistentKeepalive,
	}
	for _, a := range pc.AllowedIPs {
		if !a.IsValid() {
			return nil, fmt.Errorf("peer %s: invalid allowed IP", name)
		}
		p.allowed = append(p.allowed, a.Masked())
	}
	if err := dh(&p.ss, (*[KeySize]byte)(&d.priv), pc.PublicKey[:]); err != nil {
		return nil, fmt.Errorf("peer %s: %w", name, err)
	}
	if d.role == RoleClient {
		p.staged = make(chan *batch, stagedBatches)
		p.probeAck = make(chan uint32, maxProbes+1)
		p.preHash = preMessageHash(pc.PublicKey)
		p.cookieGen = newCookieGenerator(pc.PublicKey)
		ep := pc.Endpoint
		p.endpoint.Store(&ep)
	} else if len(p.allowed) == 0 {
		return nil, errors.New("peer " + name + ": allowed IPs required")
	}
	return p, nil
}

// Name returns the peer's configured name.
func (p *Peer) Name() string { return p.name }

// SetEndpoint changes the address packets to this peer are sent to.
func (p *Peer) SetEndpoint(ep netip.AddrPort) { p.setEndpoint(ep) }

func (p *Peer) start() {
	p.hsMu.Lock()
	p.activateLocked()
	p.hsMu.Unlock()
}

// activateLocked allocates the peer's queues and starts its sequential
// goroutines. The caller holds p.hsMu.
func (p *Peer) activateLocked() {
	if p.active.Load() || p.removed.Load() {
		return
	}
	d := p.dev
	p.outQ = make(chan *batch, peerQueueLen)
	p.inQ = make(chan *batch, peerQueueLen)
	d.wgSeq.Add(2)
	p.seqWG.Add(2)
	go p.routineSequentialSender()
	go p.routineSequentialReceiver()
	p.active.Store(true)
}

// enter must succeed before a batch is put on the peer's queues; leave is
// called afterwards. Once a peer is removed, enter fails, so the queues can
// be closed safely as soon as no goroutine is inside.
func (p *Peer) enter() bool {
	p.users.Add(1)
	if !p.active.Load() || p.removed.Load() {
		p.users.Add(-1)
		return false
	}
	return true
}

func (p *Peer) leave() { p.users.Add(-1) }

// shutdown stops a peer that was taken out of the peer set: it refuses new
// batches, drains and stops its goroutines and wipes its keys.
func (p *Peer) shutdown() {
	p.hsMu.Lock()
	p.removed.Store(true)
	p.hsMu.Unlock()
	for p.users.Load() != 0 {
		time.Sleep(20 * time.Microsecond)
	}
	if p.active.Load() {
		close(p.outQ)
		close(p.inQ)
		p.seqWG.Wait()
	}
	p.wipe()
}

// setEndpoint records the peer's latest authenticated source address
// (roaming). Allocates only when the address actually changes.
func (p *Peer) setEndpoint(ep netip.AddrPort) {
	ep = netip.AddrPortFrom(ep.Addr().Unmap(), ep.Port())
	if cur := p.endpoint.Load(); cur != nil && *cur == ep {
		return
	}
	old := p.endpoint.Swap(&ep)
	if old != nil {
		p.dev.log.Info("peer endpoint changed", "peer", p.name, "endpoint", p.dev.logAddr(ep))
	}
}

// allowedSource reports whether an inner packet source address may come
// from this peer (server anti-spoofing).
func (p *Peer) allowedSource(a netip.Addr) bool {
	for _, pfx := range p.allowed {
		if pfx.Contains(a) {
			return true
		}
	}
	return false
}

// stage keeps packets that arrive while no session exists (client), so the
// first packets after (re)connecting are not lost. Oldest batches are dropped.
func (p *Peer) stage(b *batch) {
	for range stagedBatches + 1 {
		select {
		case p.staged <- b:
			return
		default:
		}
		select {
		case old := <-p.staged:
			p.dropped.Add(uint64(old.n))
			p.dev.outPool.put(old)
		default:
		}
	}
	p.dev.outPool.put(b)
}

// flushStaged sends staged batches after a handshake. If another goroutine
// is already flushing, that one drains the queue.
func (p *Peer) flushStaged() { p.tryFlush() }

// tryFlush moves staged batches, oldest first, to the send queue while a
// session is usable. Only one goroutine flushes at a time; it reports false
// if another flush is in progress. Together with orderedStage this keeps
// packet order across (re)connects without a lock on the packet path.
func (p *Peer) tryFlush() bool {
	if !p.flushing.CompareAndSwap(false, true) {
		return false
	}
	for p.sessionUsable() {
		var b *batch
		select {
		case b = <-p.staged:
		default:
		}
		if b == nil {
			break
		}
		p.dev.sendBatch(p, b, false)
	}
	p.flushing.Store(false)
	return true
}

// sessionUsable reports whether the current keypair can send.
func (p *Peer) sessionUsable() bool {
	kp := p.current.Load()
	return kp != nil && kp.age(p.dev.now()) < RejectAfterTime
}

// promoteNext makes a confirmed responder keypair current.
func (p *Peer) promoteNext(kp *Keypair) {
	if !p.next.CompareAndSwap(kp, nil) {
		return
	}
	prev := p.current.Swap(kp)
	if old := p.previous.Swap(prev); old != nil {
		p.dev.retire(old)
	}
	if p.lastHandshake.Swap(p.dev.now()) == 0 || prev == nil {
		ep := ""
		if e := p.endpoint.Load(); e != nil {
			ep = p.dev.logAddr(*e)
		}
		p.dev.log.Info("peer connected", "peer", p.name, "endpoint", ep)
	}
}

// deadAfter is how long without inbound traffic before the session is
// considered dead.
func (p *Peer) deadAfter() time.Duration {
	if p.keepalive > 0 {
		return p.keepalive + KeepaliveTimeout + RekeyTimeout
	}
	return RejectAfterTime
}

func (p *Peer) wipe() {
	d := p.dev
	for _, slot := range []*atomic.Pointer[Keypair]{&p.current, &p.previous, &p.next} {
		if kp := slot.Swap(nil); kp != nil {
			d.retire(kp)
		}
	}
	p.hsMu.Lock()
	if p.pending != nil {
		d.indexes.remove(p.pendingIdx, nil, p.pending)
		p.pending.wipe()
		p.pending = nil
	}
	p.hsMu.Unlock()
	clear(p.ss[:])
	if p.cookieGen != nil {
		p.cookieGen.wipe()
	}
}
