package netcfg

import (
	"net/netip"
	"slices"
	"testing"
)

func pfx(s ...string) []netip.Prefix {
	var out []netip.Prefix
	for _, x := range s {
		out = append(out, netip.MustParsePrefix(x))
	}
	return out
}

func TestComplement(t *testing.T) {
	cases := []struct {
		excl []netip.Prefix
		v6   bool
		want []string
	}{
		{nil, false, []string{"0.0.0.0-255.255.255.255"}},
		{pfx("0.0.0.0/0"), false, nil},
		{pfx("1.2.3.4/32"), false, []string{"0.0.0.0-1.2.3.3", "1.2.3.5-255.255.255.255"}},
		{pfx("0.0.0.0/8", "255.255.255.255/32"), false, []string{"1.0.0.0-255.255.255.254"}},
		{pfx("10.0.0.0/8", "10.1.0.0/16", "11.0.0.0/8"), false, []string{"0.0.0.0-9.255.255.255", "12.0.0.0-255.255.255.255"}},
		{pfx("10.0.0.5/8"), false, []string{"0.0.0.0-9.255.255.255", "11.0.0.0-255.255.255.255"}},
		{pfx("2001:db8::1/128", "1.2.3.4/32"), true, []string{"::-2001:db8::", "2001:db8::2-ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"}},
		{pfx("::/0"), true, nil},
	}
	for i, c := range cases {
		got := rangeList(complement(c.excl, c.v6))
		if !slices.Equal(got, c.want) && !(len(got) == 0 && len(c.want) == 0) {
			t.Errorf("case %d: got %v want %v", i, got, c.want)
		}
	}
}

func TestComplementCovers(t *testing.T) {
	excl := pfx("10.0.0.0/8", "192.168.1.0/24", "8.8.8.8/32", "200.0.0.0/7")
	rs := complement(excl, false)
	in := func(a netip.Addr) bool {
		for _, r := range rs {
			if a.Compare(r.from) >= 0 && a.Compare(r.to) <= 0 {
				return true
			}
		}
		return false
	}
	for _, s := range []string{"0.0.0.0", "9.255.255.255", "11.0.0.0", "8.8.8.7", "8.8.8.9", "192.168.0.255", "192.168.2.0", "199.255.255.255", "202.0.0.0", "255.255.255.255"} {
		if !in(netip.MustParseAddr(s)) {
			t.Errorf("%s should be in complement", s)
		}
	}
	for _, s := range []string{"10.0.0.0", "10.255.255.255", "8.8.8.8", "192.168.1.77", "200.0.0.1", "201.255.255.255"} {
		if in(netip.MustParseAddr(s)) {
			t.Errorf("%s should not be in complement", s)
		}
	}
}
