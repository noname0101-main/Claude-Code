package core

// Sliding replay window after RFC 6479: a ring of 64-bit blocks. Accepting a
// counter far ahead only clears the blocks that were skipped, so the cost is
// O(1) amortised. The effective window is (ringBlocks-1)*64 = 8128 packets,
// comfortably above the required 2048, and large enough to absorb the
// reordering a multi-core sender can introduce.

const (
	replayBlockBits  = 64
	replayRingBlocks = 128
	replayBlockMask  = replayRingBlocks - 1
	// ReplayWindowSize is the number of packets behind the highest seen
	// counter that are still accepted (once each).
	ReplayWindowSize = (replayRingBlocks - 1) * replayBlockBits
)

// Counter limits (WireGuard-compatible values).
const (
	RekeyAfterMessages  = uint64(1) << 60
	RejectAfterMessages = ^uint64(0) - (uint64(1) << 13)
)

type replayWindow struct {
	last uint64
	ring [replayRingBlocks]uint64
}

func (w *replayWindow) reset() {
	w.last = 0
	clear(w.ring[:])
}

// check reports whether counter is acceptable and, if so, records it. It must
// only be called after the packet authenticated.
func (w *replayWindow) check(counter uint64) bool {
	if counter >= RejectAfterMessages {
		return false
	}
	idx := counter / replayBlockBits
	if counter > w.last {
		cur := w.last / replayBlockBits
		diff := idx - cur
		if diff > replayRingBlocks {
			diff = replayRingBlocks
		}
		for i := uint64(1); i <= diff; i++ {
			w.ring[(cur+i)&replayBlockMask] = 0
		}
		w.last = counter
	} else if w.last-counter > ReplayWindowSize {
		return false
	}
	bit := uint64(1) << (counter % replayBlockBits)
	blk := &w.ring[idx&replayBlockMask]
	if *blk&bit != 0 {
		return false
	}
	*blk |= bit
	return true
}
