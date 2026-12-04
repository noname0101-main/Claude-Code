package core

import (
	"encoding/binary"
	"errors"
	"net"
	"net/netip"
	"os"
	"runtime"
	"sync/atomic"
	"time"
)

// The packet pipeline.
//
//	outbound: TUN reader -> route -> reserve nonces -> [crypto workers] ->
//	          peer sequential sender (FIFO) -> Bind.Send (sendmmsg)
//	inbound:  Bind receive (recvmmsg) -> unmask, index lookup, group per peer
//	          -> [crypto workers] -> peer sequential receiver (FIFO) ->
//	          replay check, anti-spoofing -> TUN.Write (GRO)
//
// Batches are handed to the shared crypto queue and to the peer's FIFO
// queue at the same time; the sequential goroutine waits for each batch's
// completion signal in order, so parallel crypto never reorders a peer's
// packets. Nothing here takes a lock or allocates in steady state.

const (
	dirOut = iota
	dirIn
)

// elem is one packet slot of a batch. buf is a full-size buffer that stays
// attached to the slot (buffers are swapped between batches, never copied).
type elem struct {
	buf   []byte
	n     int // out: plaintext length, then datagram length; in: datagram, then plaintext length
	ctr   uint64
	kp    *Keypair
	ok    bool
	pad   bool // out: apply padding policy
	nonce [12]byte
}

type batch struct {
	dir   uint8
	ctrl  bool // out: contains only control messages
	n     int
	peer  *Peer
	kp    *Keypair // out: keypair used for the whole batch
	ep    netip.AddrPort
	acq   [4]*Keypair // in: keypairs acquired for this batch
	nacq  int
	elems [maxBatch]elem
	bufs  [maxBatch][]byte
	sizes [maxBatch]int
	eps   [maxBatch]netip.AddrPort
	done  chan struct{}
}

// batchPool is a bounded free list. Keeping batches alive (instead of a
// sync.Pool that the GC may drain) avoids re-zeroing large buffers.
type batchPool struct {
	free    chan *batch
	bufSize int
	max     int32
	count   atomic.Int32
}

func newBatchPool(bufSize, maxBatches int) *batchPool {
	return &batchPool{free: make(chan *batch, maxBatches), bufSize: bufSize, max: int32(maxBatches)}
}

func (p *batchPool) alloc() *batch {
	b := &batch{done: make(chan struct{}, 1)}
	for i := range b.elems {
		b.elems[i].buf = make([]byte, p.bufSize)
	}
	return b
}

// get returns a batch. With block set it waits for a free batch once the
// pool is exhausted (backpressure), returning nil if stop closes.
func (p *batchPool) get(block bool, stop <-chan struct{}) *batch {
	select {
	case b := <-p.free:
		return b
	default:
	}
	if !block || p.count.Load() < p.max {
		p.count.Add(1)
		return p.alloc()
	}
	select {
	case b := <-p.free:
		return b
	case <-stop:
		return nil
	}
}

func (p *batchPool) put(b *batch) {
	b.n = 0
	b.ctrl = false
	b.peer = nil
	b.kp = nil
	b.nacq = 0
	b.acq = [4]*Keypair{}
	for i := range b.elems {
		b.elems[i].kp = nil
	}
	select {
	case p.free <- b:
	default:
		p.count.Add(-1)
	}
}

func isClosedErr(err error) bool {
	return errors.Is(err, os.ErrClosed) || errors.Is(err, net.ErrClosed)
}

// errorThrottle avoids log floods and busy loops on persistent I/O errors.
func (d *Device) errorThrottle(what string, err error, consecutive *int) {
	*consecutive++
	if *consecutive <= 3 || *consecutive%1000 == 0 {
		d.log.Warn(what+" error", "err", err, "count", *consecutive)
	}
	if *consecutive > 10 {
		time.Sleep(10 * time.Millisecond)
	}
}

// ---------------------------------------------------------------- outbound

func (d *Device) routineReadTUN() {
	defer d.wgReaders.Done()
	bs := min(max(d.tun.BatchSize(), 1), maxBatch)
	trail := tagSize + 64 // room for padding + tag after the plaintext
	errs := 0
	for {
		b := d.outPool.get(true, d.stop)
		if b == nil {
			return
		}
		for i := 0; i < bs; i++ {
			b.bufs[i] = b.elems[i].buf[:len(b.elems[i].buf)-trail]
		}
		n, err := d.tun.Read(b.bufs[:bs], b.sizes[:bs], headerSize)
		for i := 0; i < n; i++ {
			b.elems[i].n = b.sizes[i]
			b.elems[i].pad = true
		}
		b.n = n
		if n > 0 {
			errs = 0
			if d.role == RoleClient {
				d.sendBatch(d.clientPeer.Load(), b, true)
			} else {
				d.routeOutbound(b)
			}
		} else {
			d.outPool.put(b)
		}
		if err != nil {
			if d.closed.Load() || isClosedErr(err) {
				return
			}
			d.errorThrottle("tun read", err, &errs)
		}
	}
}

// routeOutbound (server) splits a batch read from the TUN by destination
// peer. The common single-peer case is handed on without copying.
func (d *Device) routeOutbound(b *batch) {
	rt := &d.peers.Load().routes
	var peers [maxBatch]*Peer
	first := (*Peer)(nil)
	single := true
	for i := 0; i < b.n; i++ {
		e := &b.elems[i]
		dst, ok := ipDestination(e.buf[headerSize : headerSize+e.n])
		if ok {
			peers[i] = rt.lookup(dst)
		}
		if peers[i] == nil {
			single = false
			continue
		}
		if first == nil {
			first = peers[i]
		} else if peers[i] != first {
			single = false
		}
	}
	if single && first != nil {
		d.sendBatch(first, b, true)
		return
	}
	type group struct {
		p *Peer
		b *batch
	}
	var groups [8]group
	ng := 0
	flush := func() {
		for i := 0; i < ng; i++ {
			d.sendBatch(groups[i].p, groups[i].b, true)
		}
		ng = 0
	}
	for i := 0; i < b.n; i++ {
		p := peers[i]
		if p == nil {
			continue
		}
		g := -1
		for j := 0; j < ng; j++ {
			if groups[j].p == p {
				g = j
				break
			}
		}
		if g < 0 {
			if ng == len(groups) {
				flush()
			}
			groups[ng] = group{p, d.outPool.get(false, nil)}
			g = ng
			ng++
		}
		nb := groups[g].b
		j := nb.n
		nb.elems[j].buf, b.elems[i].buf = b.elems[i].buf, nb.elems[j].buf
		nb.elems[j].n = b.elems[i].n
		nb.elems[j].pad = true
		nb.n++
	}
	d.outPool.put(b)
	flush()
}

// sendBatch assigns nonces from the peer's current keypair and queues the
// batch for encryption and in-order transmission. With stage set, packets
// that cannot be sent yet are kept until the next handshake (client).
func (d *Device) sendBatch(p *Peer, b *batch, stage bool) {
	b.peer = p
	b.dir = dirOut
	now := d.now()
	kp := p.current.Load()
	if stage && d.role == RoleClient &&
		(kp == nil || kp.age(now) >= RejectAfterTime || len(p.staged) > 0 || p.flushing.Load()) {
		if !d.orderedStage(p, b) {
			return
		}
		kp = p.current.Load()
	}
	if kp == nil || kp.age(now) >= RejectAfterTime || !kp.acquire() {
		if stage && d.role == RoleClient {
			p.stage(b)
		} else {
			p.dropped.Add(uint64(b.n))
			d.outPool.put(b)
		}
		d.wantHandshake(p)
		return
	}
	n := uint64(b.n)
	base := kp.sendCounter.Add(n) - n
	if base+n >= RejectAfterMessages {
		kp.release()
		p.dropped.Add(n)
		d.outPool.put(b)
		d.wantHandshake(p)
		return
	}
	if kp.initiator && (base+n >= RekeyAfterMessages || kp.age(now) >= RekeyAfterTime) {
		d.wantHandshake(p)
	}
	ep := p.endpoint.Load()
	if ep == nil {
		kp.release()
		p.dropped.Add(n)
		d.outPool.put(b)
		return
	}
	b.kp = kp
	b.ep = *ep
	for i := 0; i < b.n; i++ {
		b.elems[i].ctr = base + uint64(i)
	}
	if !p.enter() {
		kp.release()
		p.dropped.Add(n)
		d.outPool.put(b)
		return
	}
	select {
	case p.outQ <- b:
		p.leave()
	default:
		p.leave()
		kp.release()
		p.dropped.Add(n)
		d.outPool.put(b)
		return
	}
	d.cryptoQ <- b
}

// orderedStage handles a client batch from the TUN reader while there is
// no session or older batches are still staged: without a session the batch
// is staged; with one, older batches are flushed first (waiting for a
// concurrent flusher). It reports whether b should now be sent directly.
func (d *Device) orderedStage(p *Peer, b *batch) bool {
	if !p.sessionUsable() {
		p.stage(b)
		d.wantHandshake(p)
		if !p.sessionUsable() {
			return false
		}
		b = nil // a handshake completed meanwhile: flush b with the rest
	}
	for !p.tryFlush() {
		if d.closed.Load() {
			if b != nil {
				d.outPool.put(b)
			}
			return false
		}
		runtime.Gosched()
	}
	if b == nil {
		return false
	}
	if len(p.staged) > 0 { // the session expired during the flush
		p.stage(b)
		return false
	}
	return true
}

func (d *Device) routineCrypto() {
	defer d.wgCrypto.Done()
	for b := range d.cryptoQ {
		if b.dir == dirOut {
			d.encryptBatch(b)
		} else {
			d.decryptBatch(b)
		}
		b.done <- struct{}{}
	}
}

func (d *Device) encryptBatch(b *batch) {
	mtu := int(d.mtu.Load())
	aead := b.kp.send.AEAD
	idx := b.kp.remoteIndex
	for i := 0; i < b.n; i++ {
		e := &b.elems[i]
		buf := e.buf
		n := e.n
		p := n
		if e.pad {
			extra := 0
			if d.randomPad > 0 {
				extra = randIntn(d.randomPad + 1)
			}
			p = paddedLen(n, d.padMultiple, extra, max(mtu, n))
		}
		if headerSize+p+tagSize > len(buf) {
			e.n = 0
			continue
		}
		clear(buf[headerSize+n : headerSize+p])
		putHeader(buf, msgData, idx)
		binary.LittleEndian.PutUint64(buf[8:16], e.ctr)
		noiseNonce(&e.nonce, e.ctr)
		aead.Seal(buf[headerSize:headerSize], e.nonce[:], buf[headerSize:headerSize+p], buf[:headerSize])
		total := headerSize + p + tagSize
		d.mask.mask(buf[:total])
		e.n = total
	}
}

func (p *Peer) routineSequentialSender() {
	d := p.dev
	defer d.wgSeq.Done()
	defer p.seqWG.Done()
	for b := range p.outQ {
		<-b.done
		k := 0
		var bytes uint64
		for i := 0; i < b.n; i++ {
			if n := b.elems[i].n; n > 0 {
				b.bufs[k] = b.elems[i].buf[:n]
				bytes += uint64(n)
				k++
			}
		}
		b.kp.release()
		if k > 0 && !d.closed.Load() {
			if err := d.bind.Send(b.bufs[:k], b.ep); err != nil {
				p.dropped.Add(uint64(k))
				if !isClosedErr(err) {
					d.log.Debug("send failed", "peer", p.name, "err", err)
				}
			} else {
				now := d.now()
				p.lastSent.Store(now)
				if !b.ctrl {
					p.lastDataSent.Store(now)
				}
				p.txBytes.Add(bytes)
				p.txPackets.Add(uint64(k))
			}
		}
		d.outPool.put(b)
	}
}

// ----------------------------------------------------------------- inbound

func (d *Device) routineReceive(recv ReceiveFunc) {
	defer d.wgReaders.Done()
	bs := min(max(d.bind.BatchSize(), 1), maxBatch)
	errs := 0
	for {
		b := d.inPool.get(true, d.stop)
		if b == nil {
			return
		}
		for i := 0; i < bs; i++ {
			b.bufs[i] = b.elems[i].buf
		}
		n, err := recv(b.bufs[:bs], b.sizes[:bs], b.eps[:bs])
		if n > 0 {
			errs = 0
			d.demuxInbound(b, n)
		} else {
			d.inPool.put(b)
		}
		if err != nil {
			if d.closed.Load() || isClosedErr(err) {
				return
			}
			d.errorThrottle("udp receive", err, &errs)
		}
	}
}

// demuxInbound classifies received datagrams: handshakes are copied to the
// handshake queue, data packets are grouped per peer for decryption.
func (d *Device) demuxInbound(b *batch, n int) {
	var (
		peers   [maxBatch]*Peer
		lastIdx uint32
		lastKP  *Keypair
		first   *Peer
		single  = true
		now     = d.now()
	)
	for i := 0; i < n; i++ {
		if b.sizes[i] < 0 || b.sizes[i] > len(b.elems[i].buf) {
			single = false // never trust the transport's lengths
			continue
		}
		pkt := b.elems[i].buf[:b.sizes[i]]
		switch d.mask.unmask(pkt) {
		case msgData:
			idx := headerIndex(pkt)
			kp := lastKP
			if kp == nil || idx != lastIdx {
				e, ok := d.indexes.lookup(idx)
				if !ok || e.keypair == nil {
					single = false
					continue
				}
				kp, lastKP, lastIdx = e.keypair, e.keypair, idx
			}
			ctr := headerCounter(pkt)
			if ctr >= RejectAfterMessages || ctr+ReplayWindowSize < kp.recvMax.Load() || kp.age(now) >= RejectAfterTime {
				single = false
				continue
			}
			e := &b.elems[i]
			e.kp, e.ctr, e.n = kp, ctr, len(pkt)
			peers[i] = kp.peer
			if first == nil {
				first = kp.peer
			} else if first != kp.peer {
				single = false
			}
		case msgInit, msgResponse, msgCookie:
			d.queueHandshake(pkt, b.eps[i])
			single = false
		default:
			single = false
		}
	}
	if first == nil {
		d.inPool.put(b)
		return
	}
	if single && n > 0 {
		b.n = n
		d.enqueueInbound(first, b)
		return
	}
	type group struct {
		p *Peer
		b *batch
	}
	var groups [8]group
	ng := 0
	flush := func() {
		for i := 0; i < ng; i++ {
			d.enqueueInbound(groups[i].p, groups[i].b)
		}
		ng = 0
	}
	for i := 0; i < n; i++ {
		p := peers[i]
		if p == nil {
			continue
		}
		g := -1
		for j := 0; j < ng; j++ {
			if groups[j].p == p {
				g = j
				break
			}
		}
		if g < 0 {
			if ng == len(groups) {
				flush()
			}
			groups[ng] = group{p, d.inPool.get(false, nil)}
			g = ng
			ng++
		}
		nb := groups[g].b
		j := nb.n
		src := &b.elems[i]
		dst := &nb.elems[j]
		dst.buf, src.buf = src.buf, dst.buf
		dst.n, dst.kp, dst.ctr = src.n, src.kp, src.ctr
		nb.eps[j] = b.eps[i]
		nb.n++
	}
	d.inPool.put(b)
	flush()
}

// enqueueInbound acquires the batch's keypairs and queues it for
// decryption and in-order delivery.
func (d *Device) enqueueInbound(p *Peer, b *batch) {
	b.peer = p
	b.dir = dirIn
	for i := 0; i < b.n; i++ {
		e := &b.elems[i]
		e.ok = false
		kp := e.kp
		if kp == nil {
			continue
		}
		held := false
		for j := 0; j < b.nacq; j++ {
			if b.acq[j] == kp {
				held = true
				break
			}
		}
		if !held {
			if b.nacq == len(b.acq) || !kp.acquire() {
				e.kp = nil
				continue
			}
			b.acq[b.nacq] = kp
			b.nacq++
		}
	}
	if !p.enter() {
		d.releaseAcquired(b)
		d.inPool.put(b)
		return
	}
	select {
	case p.inQ <- b:
		p.leave()
	default:
		p.leave()
		d.releaseAcquired(b)
		p.dropped.Add(uint64(b.n))
		d.inPool.put(b)
		return
	}
	d.cryptoQ <- b
}

func (d *Device) releaseAcquired(b *batch) {
	for j := 0; j < b.nacq; j++ {
		b.acq[j].release()
		b.acq[j] = nil
	}
	b.nacq = 0
}

func (d *Device) decryptBatch(b *batch) {
	for i := 0; i < b.n; i++ {
		e := &b.elems[i]
		if e.kp == nil {
			continue
		}
		buf := e.buf[:e.n]
		noiseNonce(&e.nonce, e.ctr)
		pt, err := e.kp.recv.Open(buf[headerSize:headerSize], e.nonce[:], buf[headerSize:], buf[:headerSize])
		if err != nil {
			continue
		}
		e.n = len(pt)
		e.ok = true
	}
}

func (p *Peer) routineSequentialReceiver() {
	d := p.dev
	defer d.wgSeq.Done()
	defer p.seqWG.Done()
	isServer := d.role == RoleServer
	for b := range p.inQ {
		<-b.done
		k := 0
		var (
			got     bool
			lastEP  netip.AddrPort
			rxBytes uint64
		)
		for i := 0; i < b.n; i++ {
			e := &b.elems[i]
			if !e.ok {
				continue
			}
			kp := e.kp
			if !kp.replay.check(e.ctr) {
				continue
			}
			kp.recvMax.Store(kp.replay.last)
			got = true
			lastEP = b.eps[i]
			rxBytes += uint64(e.n + MessageOverhead)
			if isServer && p.next.Load() == kp {
				// The endpoint moves only with authenticated data, never
				// with a bare initiation (which anyone could replay from
				// another address).
				p.setEndpoint(b.eps[i])
				p.promoteNext(kp)
			}
			pt := e.buf[headerSize : headerSize+e.n]
			if len(pt) == 0 {
				continue
			}
			switch pt[0] >> 4 {
			case 4, 6:
				l, ok := ipPacketLength(pt)
				if !ok {
					continue
				}
				if isServer && !p.allowedSource(ipSource(pt)) {
					p.dropped.Add(1)
					continue
				}
				b.bufs[k] = e.buf[:headerSize+l]
				k++
			case 0:
				d.handleControl(p, pt)
			}
		}
		d.releaseAcquired(b)
		if got {
			p.lastRecv.Store(d.now())
			p.rxBytes.Add(rxBytes)
			if isServer {
				p.setEndpoint(lastEP)
			}
		}
		if k > 0 && !d.closed.Load() {
			p.rxPackets.Add(uint64(k))
			if _, err := d.tun.Write(b.bufs[:k], headerSize); err != nil && !isClosedErr(err) {
				d.log.Debug("tun write failed", "err", err)
			}
		}
		d.inPool.put(b)
	}
}

// ---------------------------------------------------------- control messages

func (d *Device) handleControl(p *Peer, pt []byte) {
	switch pt[0] {
	case ctrlKeepalive:
	case ctrlProbe:
		if len(pt) < ctrlProbeLen || d.role != RoleServer {
			return
		}
		var ack [ctrlProbeAckLn]byte
		ack[0] = ctrlProbeAck
		copy(ack[1:5], pt[1:5])
		binary.BigEndian.PutUint16(ack[5:7], uint16(min(len(pt), 0xffff)))
		d.sendControl(p, ack[:], ctrlProbeAckLn+randIntn(32))
	case ctrlProbeAck:
		if len(pt) < ctrlProbeAckLn || d.role != RoleClient {
			return
		}
		select {
		case p.probeAck <- binary.BigEndian.Uint32(pt[1:5]):
		default:
		}
	}
}

// sendControl sends a control message padded to size bytes of plaintext.
func (d *Device) sendControl(p *Peer, payload []byte, size int) {
	if d.closed.Load() {
		return
	}
	b := d.outPool.get(false, nil)
	e := &b.elems[0]
	if size < len(payload) {
		size = len(payload)
	}
	if headerSize+size+tagSize > len(e.buf) {
		d.outPool.put(b)
		return
	}
	copy(e.buf[headerSize:], payload)
	clear(e.buf[headerSize+len(payload) : headerSize+size])
	e.n = size
	e.pad = false
	b.n = 1
	b.ctrl = true
	d.sendBatch(p, b, false)
}

func (d *Device) sendKeepalive(p *Peer) {
	var ka [1]byte
	d.sendControl(p, ka[:], 1+randIntn(48))
}
