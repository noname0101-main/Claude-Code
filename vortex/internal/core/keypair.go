package core

import (
	"crypto/rand"
	"encoding/binary"
	"errors"
	"sync"
	"sync/atomic"
	"time"
)

// Session timing (WireGuard-compatible values).
const (
	RekeyAfterTime   = 120 * time.Second
	RejectAfterTime  = 180 * time.Second
	RekeyTimeout     = 5 * time.Second
	KeepaliveTimeout = 10 * time.Second
)

// Keypair holds the transport state of one completed handshake.
type Keypair struct {
	sendCounter atomic.Uint64
	recvMax     atomic.Uint64 // highest accepted counter, for early drops
	inflight    atomic.Int32  // batches currently using the AEADs
	retired     atomic.Bool

	send, recv  wipeableAEAD
	replay      replayWindow // owned by the peer's sequential receiver
	localIndex  uint32
	remoteIndex uint32
	created     atomic.Int64 // device-monotonic nanoseconds
	initiator   bool
	peer        *Peer
}

// newKeypair creates a keypair from raw keys and wipes the raw keys.
func newKeypair(send, recv *[KeySize]byte, initiator bool, p *Peer, now int64) *Keypair {
	kp := &Keypair{
		send:      newChaPoly(send),
		recv:      newChaPoly(recv),
		initiator: initiator,
		peer:      p,
	}
	kp.created.Store(now)
	clear(send[:])
	clear(recv[:])
	return kp
}

// acquire marks the keypair in use; it fails once the keypair is retired.
// Paired with retire/reap this guarantees keys are never wiped mid-use.
func (kp *Keypair) acquire() bool {
	kp.inflight.Add(1)
	if kp.retired.Load() {
		kp.inflight.Add(-1)
		return false
	}
	return true
}

func (kp *Keypair) release() { kp.inflight.Add(-1) }

func (kp *Keypair) age(now int64) time.Duration { return time.Duration(now - kp.created.Load()) }

func (kp *Keypair) wipe() {
	kp.send.wipe()
	kp.recv.wipe()
	kp.replay.reset()
}

// indexEntry is what a 32-bit session index refers to: either a pending
// initiator handshake or an established keypair.
type indexEntry struct {
	peer    *Peer
	keypair *Keypair
	pending *initiatorState
}

const indexShards = 64

// indexTable maps local session indices to entries. Reads are lock-free
// (atomic load of an immutable map); writers copy the shard's map under a
// shard mutex. Writes only happen on handshakes, never per packet.
type indexTable struct {
	shards [indexShards]indexShard
}

type indexShard struct {
	mu sync.Mutex
	m  atomic.Pointer[map[uint32]indexEntry]
	_  [64]byte // keep shards on separate cache lines
}

func (t *indexTable) shard(idx uint32) *indexShard { return &t.shards[idx%indexShards] }

func (t *indexTable) lookup(idx uint32) (indexEntry, bool) {
	m := t.shard(idx).m.Load()
	if m == nil {
		return indexEntry{}, false
	}
	e, ok := (*m)[idx]
	return e, ok
}

// insert stores e under a fresh random index and returns it.
func (t *indexTable) insert(e indexEntry) (uint32, error) {
	var b [4]byte
	for range 64 {
		if _, err := rand.Read(b[:]); err != nil {
			return 0, err
		}
		idx := binary.LittleEndian.Uint32(b[:])
		s := t.shard(idx)
		s.mu.Lock()
		old := s.m.Load()
		if old != nil {
			if _, exists := (*old)[idx]; exists {
				s.mu.Unlock()
				continue
			}
		}
		s.m.Store(cowWith(old, idx, e))
		s.mu.Unlock()
		return idx, nil
	}
	return 0, errors.New("index table: no free index")
}

// replace overwrites the entry at idx if it exists.
func (t *indexTable) replace(idx uint32, e indexEntry) {
	s := t.shard(idx)
	s.mu.Lock()
	defer s.mu.Unlock()
	old := s.m.Load()
	if old == nil {
		return
	}
	if _, ok := (*old)[idx]; !ok {
		return
	}
	s.m.Store(cowWith(old, idx, e))
}

// remove deletes idx if it currently refers to kp (or to pending, when kp
// is nil).
func (t *indexTable) remove(idx uint32, kp *Keypair, pending *initiatorState) {
	s := t.shard(idx)
	s.mu.Lock()
	defer s.mu.Unlock()
	old := s.m.Load()
	if old == nil {
		return
	}
	e, ok := (*old)[idx]
	if !ok || e.keypair != kp || e.pending != pending {
		return
	}
	m := make(map[uint32]indexEntry, len(*old))
	for k, v := range *old {
		if k != idx {
			m[k] = v
		}
	}
	s.m.Store(&m)
}

func cowWith(old *map[uint32]indexEntry, idx uint32, e indexEntry) *map[uint32]indexEntry {
	n := 1
	if old != nil {
		n += len(*old)
	}
	m := make(map[uint32]indexEntry, n)
	if old != nil {
		for k, v := range *old {
			m[k] = v
		}
	}
	m[idx] = e
	return &m
}
