//go:build darwin || windows

package netcfg

import (
	"fmt"
	"net/netip"
)

// isDefault reports whether p is a default route.
func isDefault(p netip.Prefix) bool { return p.Bits() == 0 }

// splitDefault replaces a default route with two half-routes, which take
// precedence over the OS default route without replacing it.
func splitDefault(p netip.Prefix) []netip.Prefix {
	if !isDefault(p) {
		return []netip.Prefix{p}
	}
	if p.Addr().Is4() {
		return []netip.Prefix{netip.MustParsePrefix("0.0.0.0/1"), netip.MustParsePrefix("128.0.0.0/1")}
	}
	return []netip.Prefix{netip.MustParsePrefix("::/1"), netip.MustParsePrefix("8000::/1")}
}

// cidrMask4 returns the dotted-quad netmask for an IPv4 prefix length.
func cidrMask4(bits int) string {
	m := uint32(0xffffffff) << (32 - bits)
	if bits == 0 {
		m = 0
	}
	return fmt.Sprintf("%d.%d.%d.%d", byte(m>>24), byte(m>>16), byte(m>>8), byte(m))
}
