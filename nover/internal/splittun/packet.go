package splittun

import (
	"encoding/binary"
	"net/netip"

	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/checksum"
	"gvisor.dev/gvisor/pkg/tcpip/header"
)

// Proto is a transport protocol number.
type Proto uint8

// The protocols that can bypass the tunnel.
const (
	TCP Proto = 6
	UDP Proto = 17
)

func (p Proto) String() string {
	switch p {
	case TCP:
		return "tcp"
	case UDP:
		return "udp"
	}
	return "other"
}

// packet is what the split decision needs from an IP packet.
type packet struct {
	proto    Proto
	src, dst netip.AddrPort
	v6       bool
	syn, ack bool   // TCP flags
	payload  []byte // UDP payload
}

// parse reads an IPv4 or IPv6 packet carrying TCP or UDP. Fragments,
// IPv6 extension headers and other protocols are not parsed (ok is false):
// they go through the tunnel.
func parse(b []byte) (p packet, ok bool) {
	if len(b) < 1 {
		return p, false
	}
	var l4 []byte
	switch b[0] >> 4 {
	case 4:
		if len(b) < header.IPv4MinimumSize {
			return p, false
		}
		ihl := int(b[0]&0x0f) * 4
		total := int(binary.BigEndian.Uint16(b[2:4]))
		if ihl < header.IPv4MinimumSize || total < ihl || total > len(b) {
			return p, false
		}
		if binary.BigEndian.Uint16(b[6:8])&0x3fff != 0 { // MF or an offset
			return p, false
		}
		p.proto = Proto(b[9])
		src, dst := netip.AddrFrom4([4]byte(b[12:16])), netip.AddrFrom4([4]byte(b[16:20]))
		l4 = b[ihl:total]
		p.src, p.dst = netip.AddrPortFrom(src, 0), netip.AddrPortFrom(dst, 0)
	case 6:
		if len(b) < header.IPv6MinimumSize {
			return p, false
		}
		plen := int(binary.BigEndian.Uint16(b[4:6]))
		if header.IPv6MinimumSize+plen > len(b) {
			return p, false
		}
		p.v6 = true
		p.proto = Proto(b[6])
		src, dst := netip.AddrFrom16([16]byte(b[8:24])), netip.AddrFrom16([16]byte(b[24:40]))
		l4 = b[header.IPv6MinimumSize : header.IPv6MinimumSize+plen]
		p.src, p.dst = netip.AddrPortFrom(src, 0), netip.AddrPortFrom(dst, 0)
	default:
		return p, false
	}
	switch p.proto {
	case TCP:
		if len(l4) < header.TCPMinimumSize {
			return p, false
		}
		flags := l4[13]
		p.syn, p.ack = flags&0x02 != 0, flags&0x10 != 0
	case UDP:
		if len(l4) < header.UDPMinimumSize {
			return p, false
		}
		ulen := int(binary.BigEndian.Uint16(l4[4:6]))
		if ulen < header.UDPMinimumSize || ulen > len(l4) {
			return p, false
		}
		p.payload = l4[header.UDPMinimumSize:ulen]
	default:
		return p, false
	}
	p.src = netip.AddrPortFrom(p.src.Addr(), binary.BigEndian.Uint16(l4[0:2]))
	p.dst = netip.AddrPortFrom(p.dst.Addr(), binary.BigEndian.Uint16(l4[2:4]))
	return p, true
}

// buildUDP writes an IP packet carrying a UDP datagram from src to dst,
// after headroom bytes, and returns the whole buffer. src and dst must be
// of the same family.
func buildUDP(headroom int, src, dst netip.AddrPort, payload []byte, id uint16) []byte {
	ipLen := header.IPv4MinimumSize
	if src.Addr().Is6() {
		ipLen = header.IPv6MinimumSize
	}
	udpLen := header.UDPMinimumSize + len(payload)
	buf := make([]byte, headroom+ipLen+udpLen)
	pkt := buf[headroom:]
	srcA, dstA := tcpip.AddrFromSlice(src.Addr().AsSlice()), tcpip.AddrFromSlice(dst.Addr().AsSlice())
	if src.Addr().Is6() {
		header.IPv6(pkt).Encode(&header.IPv6Fields{
			PayloadLength: uint16(udpLen), TransportProtocol: header.UDPProtocolNumber,
			HopLimit: 64, SrcAddr: srcA, DstAddr: dstA,
		})
	} else {
		ip := header.IPv4(pkt)
		ip.Encode(&header.IPv4Fields{
			TotalLength: uint16(ipLen + udpLen), ID: id, TTL: 64,
			Protocol: uint8(header.UDPProtocolNumber), SrcAddr: srcA, DstAddr: dstA,
		})
		ip.SetChecksum(^ip.CalculateChecksum())
	}
	u := header.UDP(pkt[ipLen:])
	u.Encode(&header.UDPFields{SrcPort: src.Port(), DstPort: dst.Port(), Length: uint16(udpLen)})
	copy(u.Payload(), payload)
	xsum := header.PseudoHeaderChecksum(header.UDPProtocolNumber, srcA, dstA, uint16(udpLen))
	xsum = checksum.Checksum(payload, xsum)
	c := ^u.CalculateChecksum(xsum)
	if c == 0 {
		c = 0xffff // zero means "no checksum" (RFC 768)
	}
	u.SetChecksum(c)
	return buf
}
