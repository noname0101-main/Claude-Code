package core

import (
	"encoding/binary"
	"math/rand/v2"
	"sync/atomic"
	"time"
)

const (
	timerTick = 100 * time.Millisecond
	// After this many consecutive failed attempts the retry interval grows.
	fastRetryAttempts = 18 // ~90 s of retries every 5 s
	slowRetryInterval = 15 * time.Second
	pmtuInterval      = 10 * time.Minute
	probeTimeout      = time.Second
	maxProbes         = 32 // probes per discovery round
)

// routineTimers drives all time-based behaviour from a single goroutine:
// handshake (re)initiation, keepalives, dead-peer detection and expiry.
func (d *Device) routineTimers() {
	defer d.wgBg.Done()
	t := time.NewTicker(timerTick)
	defer t.Stop()
	for {
		select {
		case <-d.stop:
			return
		case p := <-d.hsTrigger:
			d.initiateHandshake(p)
		case <-t.C:
			now := d.now()
			for _, p := range d.peers.Load().list {
				if p.active.Load() {
					d.tickPeer(p, now)
				}
			}
			d.reapGraveyard(false)
		}
	}
}

func (d *Device) tickPeer(p *Peer, now int64) {
	since := func(t int64) time.Duration { return time.Duration(now - t) }

	// Expire keypairs that may no longer be used, and wipe them.
	for _, slot := range []*atomic.Pointer[Keypair]{&p.current, &p.previous, &p.next} {
		if kp := slot.Load(); kp != nil && kp.age(now) >= RejectAfterTime {
			if slot.CompareAndSwap(kp, nil) {
				d.retire(kp)
			}
		}
	}
	cur := p.current.Load()
	lastRecv := p.lastRecv.Load()
	lastSent := p.lastSent.Load()

	if d.role == RoleClient {
		need := false
		switch {
		case cur == nil:
			need = true // not connected (yet)
		case cur.age(now) >= RekeyAfterTime || cur.sendCounter.Load() >= RekeyAfterMessages:
			need = true
		case p.lastDataSent.Load() > lastRecv && since(p.lastDataSent.Load()) >= KeepaliveTimeout+RekeyTimeout:
			need = true // sent data, heard nothing back
		case p.keepalive > 0 && since(lastRecv) >= p.deadAfter():
			need = true // idle and the server stopped answering keepalives
		}
		if need {
			interval := RekeyTimeout
			if p.hsAttempts.Load() >= fastRetryAttempts {
				interval = slowRetryInterval
			}
			interval += time.Duration(rand.Int64N(int64(RekeyTimeout / 15)))
			if since(p.lastHSAttempt.Load()) >= interval || p.lastHSAttempt.Load() == 0 {
				d.initiateHandshake(p)
			}
		}
		if cur != nil && p.keepalive > 0 && since(lastSent) >= p.keepalive {
			d.sendKeepalive(p)
			return
		}
	}
	// Passive keepalive: we received something but have not replied.
	if cur != nil && lastRecv > lastSent && since(lastRecv) >= KeepaliveTimeout {
		d.sendKeepalive(p)
	}
}

// routinePMTU (client) periodically probes the path MTU with DF-flagged,
// padded probes sent inside the tunnel, and adjusts the tunnel MTU.
func (d *Device) routinePMTU(p *Peer) {
	defer d.wgBg.Done()
	for {
		select {
		case <-d.stop:
			return
		case <-d.pmtuKick:
		case <-time.After(pmtuInterval):
		}
		if p.current.Load() == nil {
			continue
		}
		d.discoverMTU(p)
	}
}

// TriggerPMTU requests a new path MTU discovery round (e.g. after a
// network change).
func (d *Device) TriggerPMTU() {
	select {
	case d.pmtuKick <- struct{}{}:
	default:
	}
}

// discoverMTU finds the largest inner packet size the path carries with DF
// set. All candidate sizes are probed in parallel (a coarse grid, then a
// fine one around the result), so discovery takes a few round trips rather
// than a timeout per failed size.
func (d *Device) discoverMTU(p *Peer) {
	df, ok := d.bind.(DontFragmentSetter)
	if !ok {
		return
	}
	if err := df.SetDontFragment(true); err != nil {
		d.log.Debug("pmtu: cannot set DF", "err", err)
		return
	}
	defer func() { _ = df.SetDontFragment(false) }()

	lo, hi := d.cfg.MinMTU, d.cfg.MaxMTU
	step := max(4, ((hi-lo)/(maxProbes-1)+3)/4*4)
	var sizes []int
	for s := hi; s > lo; s -= step {
		sizes = append(sizes, s)
	}
	sizes = append(sizes, lo)
	best := d.probeSizes(p, sizes, 0)
	if best == 0 {
		d.log.Debug("pmtu: no probe acknowledged; MTU unchanged")
		return
	}
	if best < hi && step > 4 {
		var fine []int
		for s := best + 4; s < min(best+step, hi); s += 4 {
			fine = append(fine, s)
		}
		best = max(best, d.probeSizes(p, fine, best))
	}
	if d.closed.Load() {
		return
	}
	if best != d.MTU() {
		old := d.MTU()
		if d.cfg.SetMTU != nil {
			if err := d.cfg.SetMTU(best); err != nil {
				d.log.Warn("pmtu: cannot set MTU", "mtu", best, "err", err)
				return
			}
		}
		d.mtu.Store(int32(best))
		d.log.Info("tunnel MTU adjusted", "from", old, "to", best)
	} else {
		d.log.Debug("pmtu: unchanged", "mtu", best)
	}
}

// probeSizes sends one probe per size (plaintext size = inner packet size)
// at once and returns the largest size acknowledged, or 0. known, if
// non-zero, is a size already known to pass: it is probed too, so its
// acknowledgement measures the round trip. Once a first acknowledgement
// arrives, the remaining ones are awaited for a few more round trips only.
// Sizes above the result are retried once to tolerate loss.
func (d *Device) probeSizes(p *Peer, sizes []int, known int) int {
	best := 0
	for attempt := 0; attempt < 2 && len(sizes) > 0; attempt++ {
		for drained := false; !drained; { // discard stale acknowledgements
			select {
			case <-p.probeAck:
			default:
				drained = true
			}
		}
		ids := make(map[uint32]int, len(sizes)+1)
		send := func(size int) {
			id := rand.Uint32()
			ids[id] = size
			var msg [ctrlProbeLen]byte
			msg[0] = ctrlProbe
			binary.BigEndian.PutUint32(msg[1:5], id)
			d.sendControl(p, msg[:], size)
		}
		if known > 0 {
			send(known)
		}
		for _, s := range sizes {
			send(s)
		}
		start := time.Now()
		deadline := time.NewTimer(probeTimeout)
		first := true
	wait:
		for len(ids) > 0 {
			select {
			case <-d.stop:
				deadline.Stop()
				return 0
			case id := <-p.probeAck:
				s, ok := ids[id]
				if !ok {
					continue
				}
				delete(ids, id)
				best = max(best, s)
				if first {
					first = false
					grace := max(4*time.Since(start), 50*time.Millisecond)
					if rest := probeTimeout - time.Since(start); grace < rest {
						deadline.Reset(grace)
					}
				}
			case <-deadline.C:
				break wait
			}
		}
		deadline.Stop()
		var again []int
		for _, s := range sizes {
			if s > best {
				again = append(again, s)
			}
		}
		sizes = again
		if best > known {
			known = best
		}
	}
	return best
}

// NetworkChanged tells a client device that its underlay network changed
// (new local address, interface or gateway). It sends a keepalive right
// away, so the server learns the new endpoint without waiting for the
// keepalive timer, and re-runs path MTU discovery.
func (d *Device) NetworkChanged() {
	if d.role != RoleClient || !d.started.Load() || d.closed.Load() {
		return
	}
	p := d.clientPeer.Load()
	if p == nil {
		return
	}
	if p.current.Load() != nil {
		d.sendKeepalive(p)
	} else {
		d.wantHandshake(p)
	}
	d.TriggerPMTU()
}

// Peers returns the configured peers.
func (d *Device) Peers() []*Peer {
	return append([]*Peer(nil), d.peers.Load().list...)
}
