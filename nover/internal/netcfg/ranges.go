package netcfg

import (
	"net/netip"
	"slices"
)

// addrRange is an inclusive address range of one family.
type addrRange struct{ from, to netip.Addr }

func (r addrRange) String() string {
	if r.from == r.to {
		return r.from.String()
	}
	return r.from.String() + "-" + r.to.String()
}

// lastAddr returns the highest address in p.
func lastAddr(p netip.Prefix) netip.Addr {
	p = p.Masked()
	b := p.Addr().AsSlice()
	for i := p.Bits(); i < len(b)*8; i++ {
		b[i/8] |= 0x80 >> (i % 8)
	}
	a, _ := netip.AddrFromSlice(b)
	return a
}

// complement returns the address ranges of the given family (v6 = IPv6)
// that are not covered by any of excl. Prefixes of the other family are
// ignored. Used to build "everything except" firewall rules on platforms
// whose rule language has no negation.
func complement(excl []netip.Prefix, v6 bool) []addrRange {
	var rs []addrRange
	for _, p := range excl {
		if p.Addr().Is6() != v6 || !p.IsValid() {
			continue
		}
		p = p.Masked()
		rs = append(rs, addrRange{p.Addr(), lastAddr(p)})
	}
	slices.SortFunc(rs, func(a, b addrRange) int { return a.from.Compare(b.from) })
	min, max := netip.IPv4Unspecified(), netip.AddrFrom4([4]byte{255, 255, 255, 255})
	if v6 {
		min, max = netip.IPv6Unspecified(), netip.AddrFrom16([16]byte{
			0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff,
			0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff})
	}
	var out []addrRange
	next := min // lowest address not yet covered or emitted
	done := false
	for _, r := range rs {
		if done {
			break
		}
		if r.from.Compare(next) > 0 {
			out = append(out, addrRange{next, r.from.Prev()})
		}
		if r.to.Compare(next) >= 0 {
			if r.to == max {
				done = true
			} else {
				next = r.to.Next()
			}
		}
	}
	if !done {
		out = append(out, addrRange{next, max})
	}
	return out
}

// rangeList formats ranges for a firewall rule.
func rangeList(rs []addrRange) []string {
	s := make([]string, len(rs))
	for i, r := range rs {
		s[i] = r.String()
	}
	return s
}
