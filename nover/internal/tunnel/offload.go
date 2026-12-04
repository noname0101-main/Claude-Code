//go:build linux

package tunnel

import (
	"encoding/binary"
	"errors"
)

// Linux virtio-net header, prepended to every packet on a TUN with
// IFF_VNET_HDR. It is in host byte order; all supported Linux targets are
// little-endian.
const (
	vnetHdrLen = 10

	vnetFlagNeedsCsum = 1

	gsoNone  = 0
	gsoTCPv4 = 1
	gsoTCPv6 = 4
	gsoECN   = 0x80

	tcpFlagFIN = 0x01
	tcpFlagPSH = 0x08
	tcpFlagCWR = 0x80
)

type vnetHdr struct {
	flags      uint8
	gsoType    uint8
	hdrLen     uint16
	gsoSize    uint16
	csumStart  uint16
	csumOffset uint16
}

func parseVnetHdr(b []byte) vnetHdr {
	return vnetHdr{
		flags:      b[0],
		gsoType:    b[1],
		hdrLen:     binary.LittleEndian.Uint16(b[2:]),
		gsoSize:    binary.LittleEndian.Uint16(b[4:]),
		csumStart:  binary.LittleEndian.Uint16(b[6:]),
		csumOffset: binary.LittleEndian.Uint16(b[8:]),
	}
}

var (
	errBadGSO      = errors.New("tunnel: malformed offload packet")
	errGSOType     = errors.New("tunnel: unsupported offload type")
	errGSOTooLarge = errors.New("tunnel: offload packet has too many segments")
	errShortBuffer = errors.New("tunnel: buffer too small for packet")
)

// checksumAdd adds b to a ones'-complement running sum.
func checksumAdd(sum uint64, b []byte) uint64 {
	for len(b) >= 8 {
		v := binary.BigEndian.Uint64(b)
		sum += v >> 32
		sum += v & 0xffffffff
		b = b[8:]
	}
	if len(b) >= 4 {
		sum += uint64(binary.BigEndian.Uint32(b))
		b = b[4:]
	}
	if len(b) >= 2 {
		sum += uint64(binary.BigEndian.Uint16(b))
		b = b[2:]
	}
	if len(b) == 1 {
		sum += uint64(b[0]) << 8
	}
	return sum
}

// checksumFold folds a running sum into 16 bits (not complemented).
func checksumFold(sum uint64) uint16 {
	for sum>>16 != 0 {
		sum = (sum & 0xffff) + (sum >> 16)
	}
	return uint16(sum)
}

// pseudoHeaderSum is the TCP/UDP pseudo-header sum for an IP packet whose
// transport header starts at l4 and is l4len bytes long.
func pseudoHeaderSum(pkt []byte, proto uint8, l4len int) uint64 {
	var sum uint64
	if pkt[0]>>4 == 4 {
		sum = checksumAdd(0, pkt[12:20])
	} else {
		sum = checksumAdd(0, pkt[8:40])
	}
	return sum + uint64(proto) + uint64(l4len)
}

// finishChecksum completes a partial checksum (VIRTIO_NET_HDR_F_NEEDS_CSUM):
// the field at start+off holds the pseudo-header sum, and the ones'
// complement of the sum over pkt[start:] is stored there.
func finishChecksum(pkt []byte, start, off int) error {
	if start < 0 || off < 0 || start+off+2 > len(pkt) {
		return errBadGSO
	}
	sum := checksumAdd(0, pkt[start:])
	binary.BigEndian.PutUint16(pkt[start+off:], ^checksumFold(sum))
	return nil
}

// splitGSO turns one packet read from a TUN with offloads into ordinary
// packets, written at bufs[i][offset:] with sizes[i] set. It returns the
// number of packets.
func splitGSO(pkt []byte, h vnetHdr, bufs [][]byte, sizes []int, offset int) (int, error) {
	if len(pkt) == 0 || len(bufs) == 0 {
		return 0, errBadGSO
	}
	switch h.gsoType &^ gsoECN {
	case gsoNone:
		if h.flags&vnetFlagNeedsCsum != 0 {
			if err := finishChecksum(pkt, int(h.csumStart), int(h.csumOffset)); err != nil {
				return 0, err
			}
		}
		if len(bufs[0])-offset < len(pkt) {
			return 0, errShortBuffer
		}
		sizes[0] = copy(bufs[0][offset:], pkt)
		return 1, nil
	case gsoTCPv4, gsoTCPv6:
	default:
		return 0, errGSOType
	}

	v4 := h.gsoType&^gsoECN == gsoTCPv4
	if v4 && (len(pkt) < 20 || pkt[0]>>4 != 4) || !v4 && (len(pkt) < 40 || pkt[0]>>4 != 6) {
		return 0, errBadGSO
	}
	l4 := int(h.csumStart)
	if v4 && l4 < int(pkt[0]&0x0f)*4 || !v4 && l4 < 40 || l4+20 > len(pkt) {
		return 0, errBadGSO
	}
	tcpHL := int(pkt[l4+12]>>4) * 4
	hdrLen := l4 + tcpHL
	if tcpHL < 20 || hdrLen > len(pkt) {
		return 0, errBadGSO
	}
	mss := int(h.gsoSize)
	payload := pkt[hdrLen:]
	if mss == 0 {
		return 0, errBadGSO
	}
	nseg := (len(payload) + mss - 1) / mss
	if nseg == 0 {
		nseg = 1
	}
	if nseg > len(bufs) {
		return 0, errGSOTooLarge
	}
	seq := binary.BigEndian.Uint32(pkt[l4+4:])
	flags := pkt[l4+13]
	var id uint16
	if v4 {
		id = binary.BigEndian.Uint16(pkt[4:])
	}
	for i := range nseg {
		start := i * mss
		end := min(start+mss, len(payload))
		segLen := hdrLen + end - start
		if len(bufs[i])-offset < segLen {
			return 0, errShortBuffer
		}
		out := bufs[i][offset : offset+segLen]
		copy(out, pkt[:hdrLen])
		copy(out[hdrLen:], payload[start:end])

		if v4 {
			binary.BigEndian.PutUint16(out[2:], uint16(segLen))
			binary.BigEndian.PutUint16(out[4:], id+uint16(i))
			out[10], out[11] = 0, 0
			ihl := int(out[0]&0x0f) * 4
			binary.BigEndian.PutUint16(out[10:], ^checksumFold(checksumAdd(0, out[:ihl])))
		} else {
			binary.BigEndian.PutUint16(out[4:], uint16(segLen-40))
		}
		tcp := out[l4:]
		binary.BigEndian.PutUint32(tcp[4:], seq+uint32(start))
		f := flags
		if i != nseg-1 {
			f &^= tcpFlagFIN | tcpFlagPSH
		}
		if i != 0 {
			f &^= tcpFlagCWR
		}
		tcp[13] = f
		tcp[16], tcp[17] = 0, 0
		sum := checksumAdd(pseudoHeaderSum(out, 6, len(tcp)), tcp)
		binary.BigEndian.PutUint16(tcp[16:], ^checksumFold(sum))
		sizes[i] = segLen
	}
	return nseg, nil
}
