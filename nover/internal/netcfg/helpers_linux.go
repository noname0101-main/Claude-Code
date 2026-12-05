package netcfg

import (
	"net/netip"
	"os/exec"
)

func has(name string) bool {
	_, err := exec.LookPath(name)
	return err == nil
}

func splitFamilies(pfx []netip.Prefix) (v4, v6 []netip.Prefix) {
	for _, p := range pfx {
		if p.Addr().Is4() {
			v4 = append(v4, p)
		} else {
			v6 = append(v6, p)
		}
	}
	return
}
