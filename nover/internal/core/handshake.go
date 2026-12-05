package core

import (
	"bytes"
	"crypto/rand"
	"encoding/binary"
	"net/netip"
	"time"
)

// minInitInterval rejects initiation floods from one (authenticated) peer.
const minInitInterval = 20 * time.Millisecond

type hsJob struct {
	n   int
	src netip.AddrPort
	buf [maxHandshakeSize]byte
}

// queueHandshake copies a handshake datagram (header already unmasked) to
// the bounded handshake queue. Messages a role never expects are dropped
// here, before any cryptography.
func (d *Device) queueHandshake(pkt []byte, src netip.AddrPort) {
	switch pkt[0] {
	case msgInit:
		if d.role != RoleServer {
			return
		}
	case msgResponse, msgCookie:
		if d.role != RoleClient {
			return
		}
	default:
		return
	}
	if len(pkt) > maxHandshakeSize {
		return
	}
	j := d.hsJobs.Get().(*hsJob)
	j.n = copy(j.buf[:], pkt)
	j.src = src
	select {
	case d.hsQ <- j:
	default:
		d.hsJobs.Put(j)
	}
}

func (d *Device) routineHandshake() {
	defer d.wgBg.Done()
	for {
		select {
		case <-d.stop:
			return
		case j := <-d.hsQ:
			msg := j.buf[:j.n]
			switch msg[0] {
			case msgInit:
				d.handleInitiation(msg, j.src)
			case msgResponse:
				d.handleResponse(msg, j.src)
			case msgCookie:
				d.handleCookie(msg)
			}
			clear(j.buf[:j.n])
			d.hsJobs.Put(j)
		}
	}
}

func (d *Device) sendRaw(pkt []byte, ep netip.AddrPort) {
	if d.closed.Load() {
		return
	}
	bufs := [1][]byte{pkt}
	if err := d.bind.Send(bufs[:], ep); err != nil && !isClosedErr(err) {
		d.log.Debug("send handshake failed", "err", err)
	}
}

// handleInitiation runs on the server for a message-1 datagram.
func (d *Device) handleInitiation(msg []byte, src netip.AddrPort) {
	if len(msg) < initMinSize || len(msg) > maxHandshakeSize {
		return
	}
	now := d.now()
	if !checkMAC1(&d.mac1Own, msg, 2*macSize) {
		return
	}
	if d.underLoad() {
		if !d.cookies.checkMAC2(msg, src, time.Now()) {
			var out [maxHandshakeSize]byte
			if n := d.cookies.createReply(out[:], msg, src, &d.mask, time.Now()); n > 0 {
				d.sendRaw(out[:n], src)
			}
			return
		}
		if !d.rl.allow(src.Addr(), now) {
			return
		}
	}

	var st responderState
	defer st.wipe()
	noiseMsg := msg[headerSize : headerSize+noiseInitLen]
	rs, err := consumeInitiationStatic(&st, noiseMsg, &d.priv, &d.preHashOwn)
	if err != nil {
		return
	}
	p := d.peerByKey(rs)
	if p == nil {
		d.log.Debug("initiation from unknown key", "key", rs.Short(), "src", d.logAddr(src))
		return
	}
	ts, err := consumeInitiationFinish(&st, noiseMsg, &p.ss)
	if err != nil {
		return
	}
	p.hsMu.Lock()
	if bytes.Compare(ts[:], p.lastInitTS[:]) <= 0 {
		p.hsMu.Unlock()
		d.log.Debug("replayed initiation dropped", "peer", p.name)
		return
	}
	if p.lastInitAt != 0 && time.Duration(now-p.lastInitAt) < minInitInterval {
		p.hsMu.Unlock()
		return
	}
	p.lastInitTS = ts
	p.lastInitAt = now
	p.hsMu.Unlock()

	// Response size never exceeds the initiation (no amplification).
	maxPad := min(len(msg)-respMinSize, maxHandshakePad)
	total := respMinSize + randIntn(maxPad+1)
	var out [maxHandshakeSize]byte
	send, recv, err := createResponse(&st, out[headerSize:headerSize+noiseRespLen])
	if err != nil {
		return
	}
	kp := newKeypair(&send, &recv, false, p, now)
	kp.remoteIndex = headerIndex(msg)
	idx, err := d.indexes.insert(indexEntry{peer: p, keypair: kp})
	if err != nil {
		kp.wipe()
		return
	}
	kp.localIndex = idx
	putHeader(out[:], msgResponse, kp.remoteIndex)
	binary.LittleEndian.PutUint32(out[8:12], idx)
	_, _ = rand.Read(out[headerSize+noiseRespLen : total-macSize])
	var m [macSize]byte
	mac(&m, p.mac1Key[:], out[:total-macSize])
	copy(out[total-macSize:total], m[:])
	d.mask.mask(out[:total])

	p.hsMu.Lock()
	if p.removed.Load() || d.closed.Load() {
		p.hsMu.Unlock()
		d.indexes.remove(idx, kp, nil)
		kp.wipe()
		return
	}
	p.activateLocked()
	old := p.next.Swap(kp)
	p.hsMu.Unlock()
	if old != nil {
		d.retire(old)
	}
	d.sendRaw(out[:total], src)
	p.lastSent.Store(d.now())
	d.log.Debug("handshake response sent", "peer", p.name)
}

// initiateHandshake (client) sends a new message 1 unless one is in flight.
func (d *Device) initiateHandshake(p *Peer) {
	now := d.now()
	p.hsMu.Lock()
	defer p.hsMu.Unlock()
	if p.pending != nil && time.Duration(now-p.pendingAt) < RekeyTimeout {
		return
	}
	ep := p.endpoint.Load()
	if ep == nil {
		return
	}
	if p.pending != nil {
		d.indexes.remove(p.pendingIdx, nil, p.pending)
		p.pending.wipe()
		p.pending = nil
	}
	st := new(initiatorState)
	total := initMinSize + randIntn(maxHandshakePad+1)
	var out [maxHandshakeSize]byte
	ts := timestamp(time.Now())
	if err := createInitiation(st, out[headerSize:headerSize+noiseInitLen], d.pub, p.pub, &p.ss, &p.preHash, &ts); err != nil {
		st.wipe()
		d.log.Warn("create initiation failed", "err", err)
		return
	}
	idx, err := d.indexes.insert(indexEntry{peer: p, pending: st})
	if err != nil {
		st.wipe()
		return
	}
	putHeader(out[:], msgInit, idx)
	_, _ = rand.Read(out[headerSize+noiseInitLen : total-2*macSize])
	p.cookieGen.addMACs(out[:total], time.Now())
	d.mask.mask(out[:total])
	p.pending, p.pendingIdx, p.pendingAt = st, idx, now
	p.lastHSAttempt.Store(now)
	attempts := p.hsAttempts.Add(1)
	d.sendRaw(out[:total], *ep)
	p.lastSent.Store(now)
	if attempts == 1 || attempts%6 == 0 {
		d.log.Debug("handshake initiated", "peer", p.name, "endpoint", d.logAddr(*ep), "attempt", attempts)
	}
}

// handleResponse runs on the client for a message-2 datagram.
func (d *Device) handleResponse(msg []byte, src netip.AddrPort) {
	if len(msg) < respMinSize {
		return
	}
	if !checkMAC1(&d.mac1Own, msg, macSize) {
		return
	}
	idx := headerIndex(msg)
	e, ok := d.indexes.lookup(idx)
	if !ok || e.pending == nil {
		return
	}
	p := e.peer
	now := d.now()
	p.hsMu.Lock()
	if p.pending != e.pending {
		p.hsMu.Unlock()
		return
	}
	send, recv, err := consumeResponse(p.pending, msg[headerSize:headerSize+noiseRespLen], &d.priv)
	if err != nil {
		p.hsMu.Unlock()
		return
	}
	kp := newKeypair(&send, &recv, true, p, now)
	kp.localIndex = idx
	kp.remoteIndex = binary.LittleEndian.Uint32(msg[8:12])
	d.indexes.replace(idx, indexEntry{peer: p, keypair: kp})
	p.pending = nil
	prev := p.current.Swap(kp)
	if old := p.previous.Swap(prev); old != nil {
		d.retire(old)
	}
	p.hsMu.Unlock()

	first := p.lastHandshake.Swap(now) == 0
	attempts := p.hsAttempts.Swap(0)
	p.lastRecv.Store(now)
	// Key confirmation for the responder, then release staged packets.
	d.sendKeepalive(p)
	p.flushStaged()
	if first || attempts > 1 || prev == nil {
		d.log.Info("tunnel established", "peer", p.name, "endpoint", d.logAddr(src))
	} else {
		d.log.Debug("rekeyed", "peer", p.name)
	}
	if d.cfg.OnHandshake != nil {
		d.cfg.OnHandshake()
	}
	if first {
		select {
		case d.pmtuKick <- struct{}{}:
		default:
		}
	}
}

// handleCookie runs on the client for a cookie reply.
func (d *Device) handleCookie(msg []byte) {
	if len(msg) < cookieMinSize {
		return
	}
	e, ok := d.indexes.lookup(headerIndex(msg))
	if !ok || e.pending == nil {
		return
	}
	if e.peer.cookieGen.consumeReply(msg, time.Now()) {
		d.log.Debug("cookie received; server under load", "peer", e.peer.name)
	}
}
